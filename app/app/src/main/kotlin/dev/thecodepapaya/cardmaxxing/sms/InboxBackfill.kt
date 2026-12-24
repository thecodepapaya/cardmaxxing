package dev.thecodepapaya.cardmaxxing.sms

import android.util.Log
import dev.thecodepapaya.cardmaxxing.core.parsing.pipeline.RawSmsIds
import dev.thecodepapaya.cardmaxxing.core.ports.ParseMode
import dev.thecodepapaya.cardmaxxing.core.ports.ParseOutcome
import dev.thecodepapaya.cardmaxxing.core.ports.SenderFilter
import java.time.Clock
import java.time.Duration
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Imports historical SMS from the inbox, a batch at a time, from where the last run stopped.
 *
 * Messages from unregistered or promotional senders are skipped before the pipeline sees them and are never
 * stored. The rest run in BACKFILL mode with the slow stages deferred ([DeferSlowStages]): templates parse what
 * they can at once; a likely event no template matched is stored and queued, and [SmsBatchWorker] runs the
 * on-device LLM and backend steps for it later while the phone charges.
 *
 * The cursor (largest inbox `_id` handled) is saved after every batch, so a stopped run resumes without redoing
 * work. Running it again later is the catch-up for anything the receiver missed; a message already stored has the
 * same RawSmsId and is skipped by the pipeline.
 *
 * Nothing is lost when a message fails, for example because the disk is full: its row joins a list of waiting rows
 * ([BackfillCursorStore.failedRows]) that later runs try again, the least recently tried first. After [MAX_ATTEMPTS]
 * counted attempts the row is given up and counted in [BackfillStats.missed].
 *
 * A failed try counts only when storing works, so an outage gives up nothing, and once per [ATTEMPT_SPACING] at most.
 * The run stored something, or [storageWorks] says so. It is asked after [MAX_FAILURES_IN_A_ROW] failures with nothing
 * stored in between, when a failing row no longer fits on the list ([MAX_WAITING]), and at the end of a run with failures
 * that stored nothing. Its last answer decides. When storing does not work the run stops; when it does, the messages
 * are at fault and the run goes on, except that it never moves past a failing row the list has no room for. A run that
 * leaves rows waiting is not finished.
 */
class InboxBackfill(
    private val reader: InboxReader,
    private val senderFilter: SenderFilter,
    private val pipeline: SmsPipeline,
    private val cursor: BackfillCursorStore,
    private val derived: DerivedViewsRefresher,
    /** Keys the filter accepts now ([SenderRegistry.acceptedSenderKeys]); null while no catalog is loaded. */
    private val acceptedSenderKeys: () -> Set<String>?,
    /** Writes to the encrypted database and deletes it again. False, or an exception, when that does not work. */
    private val storageWorks: suspend () -> Boolean,
    private val batchSize: Int = DEFAULT_BATCH,
    /** Shared with [SmsIngestion] and [SmsBacklogProcessor], so no two runs work on one message at once. */
    private val inFlight: InFlightIds = InFlightIds(),
    private val clock: Clock = Clock.systemUTC(),
    /** Asks the phone's model once per run, unless the batch this run is part of already did ([ModelAtStart]). */
    private val modelAtStart: suspend () -> ModelAtStart? = { null },
) {
    init {
        require(batchSize > 0)
    }

    /** The import worker and the charging batch both run the backfill; two at once would overwrite each other's cursor. */
    private val oneRun = Mutex()

    /**
     * Runs until the inbox is exhausted or [shouldStop] returns true between messages. Returns this run's counts;
     * [onBatch] receives the cumulative counts (all runs) after each batch, and [onProgress] how far the inbox is read, at
     * the start and after every new message (so the caller has to throttle it); it is not called when the inbox cannot be counted.
     *
     * Returns null, touching nothing, while no sender registry is loaded: with an empty filter every row would be
     * rejected and the cursor would move past the whole inbox. The caller should try again later.
     *
     * When the registry accepts a sender key the cursor was not advanced under (a newer catalog added a sender),
     * the cursor goes back to the start so older rows from that sender are imported; rows already stored come back
     * as ALREADY_STORED from the pipeline.
     *
     * A message another run is working on is waited for, not passed over: the cursor would move past it for good, and
     * that run may fail before it stores anything. Afterwards the pipeline skips it when it was stored.
     *
     * A message the pipeline throws on waits for a later run ([BackfillStats.failed]) and this one goes on with the next
     * (see the class comment). Only the exception type is logged.
     */
    suspend fun run(
        shouldStop: () -> Boolean = { false },
        onProgress: suspend (ImportProgress) -> Unit = {},
        onBatch: suspend (BackfillStats) -> Unit = {},
    ): BackfillStats? = oneRun.withLock { runLocked(shouldStop, onProgress, onBatch) }

    private suspend fun runLocked(
        shouldStop: () -> Boolean,
        onProgress: suspend (ImportProgress) -> Unit,
        onBatch: suspend (BackfillStats) -> Unit,
    ): BackfillStats? {
        val keys = acceptedSenderKeys() ?: return null
        val prior = cursor.senderKeys()
        val rescan = if (prior == null) cursor.lastRowId() > 0 else !prior.containsAll(keys)
        if (rescan) {
            cursor.setLastRowId(0)
            cursor.setFailedRows(emptyList())
            // Parsed and queued totals stay right (re-read rows that were stored are not counted again); the rest
            // are recounted by the rescan.
            cursor.setStats(cursor.stats().copy(read = 0, accepted = 0, failed = 0, missed = 0, finished = false))
        }
        if (prior != keys) cursor.setSenderKeys(keys)
        val model = currentCoroutineContext()[ModelAtStart] ?: modelAtStart()
        return withContext(model ?: EmptyCoroutineContext) { Run(shouldStop, onProgress, onBatch).toEnd() }
    }

    /** One run: rows after the cursor first, then the rows that were already waiting. */
    private inner class Run(
        private val shouldStop: () -> Boolean,
        private val onProgress: suspend (ImportProgress) -> Unit,
        private val onBatch: suspend (BackfillStats) -> Unit,
    ) {
        /** Rows waiting for another try, least recently tried first. */
        private val waiting = LinkedHashMap<Long, FailedRow>().apply { cursor.failedRows().forEach { put(it.rowId, it) } }
        private val failedNow = LinkedHashSet<Long>()
        private var failuresInARow = 0

        /** The last answer of [storageWorks] in this run; null while it was not asked. */
        private var storageChecked: Boolean? = null
        private var total = BackfillStats()

        /** Where in the inbox this run is; null when it could not be counted. */
        private var place: ImportProgress? = null

        /** Counts since the last [save]. */
        private var delta = BackfillStats()

        /** Asks [storageWorks]: the failure streak starts again when storing works and ends the run when it does not. */
        private suspend fun checkStorage(): Boolean {
            val works = try {
                storageWorks()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "storage check failed: ${e.javaClass.simpleName}")
                false
            }
            storageChecked = works
            failuresInARow = if (works) 0 else MAX_FAILURES_IN_A_ROW
            return works
        }

        private fun stop() = failuresInARow >= MAX_FAILURES_IN_A_ROW || shouldStop()

        suspend fun toEnd(): BackfillStats {
            val retries = waiting.keys.toList()
            if (retries.isNotEmpty()) cursor.setStats(cursor.stats().copy(failed = retries.size, finished = false))
            place = placeInInbox()
            cursor.setProgress(place)
            place?.let { onProgress(it) }
            val readAll = readNew()
            if (readAll) {
                // Messages deleted or received since the count.
                place = place?.let { it.copy(done = it.total) }
                cursor.setProgress(place)
                place?.let { onProgress(it) }
            }
            retry(retries)
            val missed = countAttempts()
            cursor.setFailedRows(waiting.values.toList())
            val saved = cursor.stats()
            val finished = readAll && waiting.isEmpty()
            cursor.setStats(
                saved.copy(failed = waiting.size, missed = saved.missed + missed, finished = if (readAll) finished else saved.finished),
            )
            return total.copy(failed = waiting.size, missed = missed, finished = finished)
        }

        /** From the saved cursor, so a new run goes on where the last one stopped. Only for show: a failed count is not an error. */
        private fun placeInInbox(): ImportProgress? = try {
            val all = reader.count(0)
            val left = reader.count(cursor.lastRowId())
            if (all == null || left == null || all == 0) null else ImportProgress((all - left).coerceAtLeast(0), all)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "inbox not counted: ${e.javaClass.simpleName}")
            null
        }

        /** True when the inbox was read to its end. */
        private suspend fun readNew(): Boolean {
            var goOn = true
            while (goOn && !stop()) {
                val batch = reader.readBatch(cursor.lastRowId(), batchSize)
                if (batch.isEmpty()) return true
                var lastHandled: Long? = null
                withContext(DeferSlowStages) {
                    for (m in batch) {
                        if (stop()) break
                        goOn = handle(m)
                        if (!goOn) break
                        lastHandled = m.rowId
                        place = place?.let { it.copy(done = (it.done + 1).coerceAtMost(it.total)) }
                        place?.let { onProgress(it) }
                    }
                }
                save(lastHandled)
            }
            return false
        }

        private suspend fun retry(rowIds: List<Long>) {
            for (chunk in rowIds.chunked(batchSize)) {
                if (stop()) return
                try {
                    withContext(DeferSlowStages) {
                        for (rowId in chunk) {
                            if (stop()) break
                            val m = reader.readBatch(rowId - 1, 1).firstOrNull()?.takeIf { it.rowId == rowId }
                            // Null: no longer in the inbox. A read that fails throws instead, and the row keeps waiting.
                            if (m == null) waiting.remove(rowId) else if (!handle(m)) break
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    save(lastHandled = null) // The rows before the one that could not be read are stored.
                    throw e
                }
                save(lastHandled = null)
            }
        }

        /** False when the run must stop before [m]: told to stop while waiting for it, or it failed and the list is full. */
        private suspend fun handle(m: InboxMessage): Boolean {
            val accepted = senderFilter.accept(m.sms.senderHeader) != null
            if (accepted) {
                val id = senderFilter.normalise(m.sms.senderHeader)?.let { RawSmsIds.of(it, m.sms.receivedAt, m.sms.body) }
                if (id != null && !inFlight.acquire(id, shouldStop)) return false
                val outcome = try {
                    pipeline.process(m.sms, ParseMode.BACKFILL)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "backfill message failed: ${e.javaClass.simpleName}")
                    null
                } finally {
                    if (id != null) inFlight.release(id)
                }
                if (outcome == null) {
                    failuresInARow++
                    if (m.rowId !in waiting && waiting.size >= MAX_WAITING) {
                        checkStorage()
                        return false
                    }
                    // Moved to the end: the others get their turn first next time.
                    waiting[m.rowId] = waiting.remove(m.rowId) ?: FailedRow(m.rowId, attempts = 0, lastAttemptAt = null)
                    failedNow += m.rowId
                    if (failuresInARow >= MAX_FAILURES_IN_A_ROW) checkStorage()
                }
                when (outcome) {
                    is ParseOutcome.Parsed -> delta = delta.copy(parsed = delta.parsed + 1)
                    is ParseOutcome.Queued -> delta = delta.copy(queued = delta.queued + 1)
                    is ParseOutcome.Ignored, null -> Unit
                }
                if (outcome.changesLedger()) failuresInARow = 0
                delta = delta.copy(accepted = delta.accepted + 1)
                if (outcome != null) waiting.remove(m.rowId)
            } else {
                waiting.remove(m.rowId)
            }
            delta = delta.copy(read = delta.read + 1)
            return true
        }

        private suspend fun save(lastHandled: Long?) {
            if (delta.stored > 0) derived.refresh()
            // The waiting rows first: a process killed between the two writes must not have moved past one.
            cursor.setFailedRows(waiting.values.toList())
            lastHandled?.let(cursor::setLastRowId)
            cursor.setProgress(place)
            val saved = (cursor.stats() + delta).copy(failed = waiting.size, finished = false)
            cursor.setStats(saved)
            total += delta
            delta = BackfillStats()
            onBatch(saved)
        }

        /** Counts this run's failures as attempts if storing works. Returns how many rows were given up. */
        private suspend fun countAttempts(): Int {
            if (failedNow.none { it in waiting }) return 0
            if (!(storageChecked ?: (total.stored > 0 || checkStorage()))) return 0
            val now = clock.instant()
            var givenUp = 0
            for (rowId in failedNow) {
                val row = waiting[rowId] ?: continue
                // A time in the future (the clock was set back) does not hold the row up.
                val last = row.lastAttemptAt?.takeIf { !it.isAfter(now) }
                if (last != null && now.isBefore(last.plus(ATTEMPT_SPACING))) continue
                if (row.attempts + 1 >= MAX_ATTEMPTS) {
                    waiting.remove(rowId)
                    givenUp++
                } else {
                    waiting[rowId] = row.copy(attempts = row.attempts + 1, lastAttemptAt = now)
                }
            }
            return givenUp
        }
    }

    companion object {
        const val DEFAULT_BATCH = 200

        /** Counted attempts before a failing row is given up. */
        const val MAX_ATTEMPTS = 3

        /** At most one attempt per row is counted in this time. */
        val ATTEMPT_SPACING: Duration = Duration.ofHours(24)

        /** Failures with nothing stored in between before a run checks that storing works, and stops if it does not. */
        const val MAX_FAILURES_IN_A_ROW = 10

        /** Failed rows remembered at once. */
        const val MAX_WAITING = 1_000
        private const val TAG = "InboxBackfill"
    }
}
