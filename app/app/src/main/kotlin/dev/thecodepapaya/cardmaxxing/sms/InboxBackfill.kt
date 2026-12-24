package dev.thecodepapaya.cardmaxxing.sms

import android.util.Log
import dev.thecodepapaya.cardmaxxing.core.parsing.pipeline.RawSmsIds
import dev.thecodepapaya.cardmaxxing.core.ports.ParseMode
import dev.thecodepapaya.cardmaxxing.core.ports.ParseOutcome
import dev.thecodepapaya.cardmaxxing.core.ports.SenderFilter
import kotlin.coroutines.cancellation.CancellationException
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
 * Nothing is lost when a message fails, for example because the disk is full: the lowest failed row is saved with the
 * number of attempts ([BackfillCursorStore.failedRow]) and the next run starts again from it. After [MAX_ATTEMPTS]
 * the row is given up, so one bad message cannot hold the import back for ever; it is then counted in
 * [BackfillStats.missed]. A run that leaves a failed row behind is not finished.
 */
class InboxBackfill(
    private val reader: InboxReader,
    private val senderFilter: SenderFilter,
    private val pipeline: SmsPipeline,
    private val cursor: BackfillCursorStore,
    private val derived: DerivedViewsRefresher,
    /** Keys the filter accepts now ([SenderRegistry.acceptedSenderKeys]); null while no catalog is loaded. */
    private val acceptedSenderKeys: () -> Set<String>?,
    private val batchSize: Int = DEFAULT_BATCH,
    /** Shared with [SmsIngestion] and [SmsBacklogProcessor], so no two runs work on one message at once. */
    private val inFlight: InFlightIds = InFlightIds(),
) {
    init {
        require(batchSize > 0)
    }

    /** The import worker and the charging batch both run the backfill; two at once would overwrite each other's cursor. */
    private val oneRun = Mutex()

    /**
     * Runs until the inbox is exhausted or [shouldStop] returns true between messages. Returns this run's counts;
     * [onBatch] receives the cumulative counts (all runs) after each batch.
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
     * A message the pipeline throws on is counted in [BackfillStats.failed] and the run goes on with the next one. The
     * next run starts again from the first such row (see the class comment). Only the exception type is logged.
     */
    suspend fun run(shouldStop: () -> Boolean = { false }, onBatch: suspend (BackfillStats) -> Unit = {}): BackfillStats? =
        oneRun.withLock { runLocked(shouldStop, onBatch) }

    private suspend fun runLocked(shouldStop: () -> Boolean, onBatch: suspend (BackfillStats) -> Unit): BackfillStats? {
        val keys = acceptedSenderKeys() ?: return null
        val prior = cursor.senderKeys()
        val rescan = if (prior == null) cursor.lastRowId() > 0 else !prior.containsAll(keys)
        if (rescan) {
            cursor.setLastRowId(0)
            cursor.setFailedRow(null)
            // Parsed and queued totals stay right (re-read rows that were stored are not counted again); the rest
            // are recounted by the rescan.
            cursor.setStats(cursor.stats().copy(read = 0, accepted = 0, failed = 0, missed = 0, finished = false))
        }
        if (prior != keys) cursor.setSenderKeys(keys)

        // The row to retry, and the lowest one that failed in this run. Every waiting row is at or after the former.
        val retry = cursor.failedRow()
        var firstFailed: FailedRow? = null
        if (retry != null) {
            cursor.setLastRowId(minOf(cursor.lastRowId(), retry.rowId - 1))
            cursor.setStats(cursor.stats().copy(failed = 0, finished = false))
        }

        var run = BackfillStats()
        while (!shouldStop()) {
            val batch = reader.readBatch(cursor.lastRowId(), batchSize)
            if (batch.isEmpty()) {
                // Also clears a row that is no longer in the inbox.
                cursor.setFailedRow(firstFailed)
                run = run.copy(finished = firstFailed == null)
                cursor.setStats(cursor.stats().copy(finished = firstFailed == null))
                break
            }
            var delta = BackfillStats()
            var lastHandled: Long? = null
            withContext(DeferSlowStages) {
                for (m in batch) {
                    if (shouldStop()) break
                    val accepted = senderFilter.accept(m.sms.senderHeader) != null
                    val id = if (accepted) {
                        senderFilter.normalise(m.sms.senderHeader)?.let { RawSmsIds.of(it, m.sms.receivedAt, m.sms.body) }
                    } else null
                    // Told to stop while waiting: the cursor stays before this message.
                    if (id != null && !inFlight.acquire(id, shouldStop)) break
                    delta = delta.copy(read = delta.read + 1)
                    if (accepted) {
                        delta = delta.copy(accepted = delta.accepted + 1)
                        val outcome = try {
                            pipeline.process(m.sms, ParseMode.BACKFILL)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            Log.w(TAG, "backfill message failed: ${e.javaClass.simpleName}")
                            val attempts = (if (retry?.rowId == m.rowId) retry.attempts else 0) + 1
                            if (attempts >= MAX_ATTEMPTS) {
                                delta = delta.copy(missed = delta.missed + 1)
                            } else {
                                delta = delta.copy(failed = delta.failed + 1)
                                if (firstFailed == null) firstFailed = FailedRow(m.rowId, attempts)
                            }
                            null
                        } finally {
                            if (id != null) inFlight.release(id)
                        }
                        when (outcome) {
                            is ParseOutcome.Parsed -> delta = delta.copy(parsed = delta.parsed + 1)
                            is ParseOutcome.Queued -> delta = delta.copy(queued = delta.queued + 1)
                            is ParseOutcome.Ignored, null -> Unit
                        }
                    }
                    lastHandled = m.rowId
                }
            }
            if (delta.parsed + delta.queued > 0) derived.refresh()
            lastHandled?.let {
                // The failed row first: a process killed between the two writes must not have moved past it.
                cursor.setFailedRow(firstFailed)
                cursor.setLastRowId(it)
            }
            val total = (cursor.stats() + delta).copy(finished = false)
            cursor.setStats(total)
            run += delta
            onBatch(total)
        }
        return run
    }

    companion object {
        const val DEFAULT_BATCH = 200

        /** Runs that try a failing row before it is given up. */
        const val MAX_ATTEMPTS = 3
        private const val TAG = "InboxBackfill"
    }
}
