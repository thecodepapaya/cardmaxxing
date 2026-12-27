package dev.thecodepapaya.cardmaxxing.sms

import android.util.Log
import dev.thecodepapaya.cardmaxxing.core.parsing.pipeline.RawSmsIds
import dev.thecodepapaya.cardmaxxing.core.ports.IgnoreReason
import dev.thecodepapaya.cardmaxxing.core.ports.ParseMode
import dev.thecodepapaya.cardmaxxing.core.ports.ParseOutcome
import dev.thecodepapaya.cardmaxxing.core.ports.SenderFilter
import dev.thecodepapaya.cardmaxxing.core.ports.SenderVerdict
import java.time.Clock
import java.time.Duration
import java.time.Instant
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Imports historical SMS from the inbox, a batch at a time, from where the last run stopped.
 *
 * A personal number, a numeric short code and a promotional sender are skipped from the header alone and never reach
 * the pipeline. Every other message goes to it: a sender in the phone's directory is kept by the usual rules, and a
 * business sender in no directory only when its message passes the admission gate (phone-data-model.md 8.5); what
 * fails is stored nowhere. So the import needs no card list. Messages run in BACKFILL mode with the slow stages
 * deferred ([DeferSlowStages]): templates and the structural extractor parse what they can at once; a likely event
 * neither could read is stored and queued, and [SmsBatchWorker] runs the on-device LLM and backend steps for it later
 * while the phone charges.
 *
 * The cursor (largest inbox `_id` handled) is saved after every batch, so a stopped run resumes without redoing
 * work. Running it again later is the catch-up for anything the receiver missed; a message already stored has the
 * same RawSmsId and is skipped by the pipeline.
 *
 * **Reading again for new senders.** The cursor remembers the keys the directory knew when its read began
 * ([BackfillCursorStore.senderKeys]). When a read reaches the end of the inbox and the directory knows a key that set
 * lacks (a catalog or template sync added a sender, or one was learned: its earlier bills have no transaction verb and
 * were passed over), the inbox is read once more from the start, given-up rows included. However many keys were added
 * meanwhile, that is one more read, and a read in progress is never started over. It starts at the first row a new key
 * sent, found from the headers alone, and there is none when the new keys sent nothing before the cursor. For keys the
 * phone only learned ([isLearned]) there is at most one such read in [REREAD_SPACING]: the keys learned meanwhile wait
 * for it together. Such a read shows no count
 * ([ImportProgress] null): it is the end of the same import, not a new one from zero. A cursor written before the
 * phone admitted senders by itself (P34) has no such set and is read again once, so an upgraded install picks up the
 * senders it ignored before.
 *
 * **Reading again for new rules** (P93): [startOver] puts the cursor back to the start, once per set of rules.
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
    /** Every key the sender directory knows now ([SenderRegistry.knownKeys]); empty with no catalog, template or learned sender. */
    private val knownKeys: () -> Set<String>,
    /** Writes to the encrypted database and deletes it again. False, or an exception, when that does not work. */
    private val storageWorks: suspend () -> Boolean,
    private val batchSize: Int = DEFAULT_BATCH,
    /** Shared with [SmsIngestion] and [SmsBacklogProcessor], so no two runs work on one message at once. */
    private val inFlight: InFlightIds = InFlightIds(),
    private val clock: Clock = Clock.systemUTC(),
    /** Asks the phone's model once per run, unless the batch this run is part of already did ([ModelAtStart]). */
    private val modelAtStart: suspend () -> ModelAtStart? = { null },
    /** Where every run shows how far it is, whoever started it, so the screen and a waiting import can follow it. */
    private val live: ImportLive = ImportLive(),
    /** True for a key only this phone learned, not one a catalog or template names ([SenderRegistry.isLearned]). */
    private val isLearned: (key: String) -> Boolean = { false },
    /** True when a message of sender `key` with this very text, received between the two times, is stored. */
    private val isStored: suspend (key: String, body: String, from: Instant, to: Instant) -> Boolean = { _, _, _, _ -> false },
) {
    init {
        require(batchSize > 0)
    }

    /** The import worker and the charging batch both run the backfill; two at once would overwrite each other's cursor. */
    private val oneRun = Mutex()

    /**
     * Runs until the inbox is exhausted or [shouldStop] returns true between messages. Returns this run's counts;
     * [onBatch] receives the cumulative counts (all runs) after each batch, and [onProgress] how far the inbox is read, at
     * the start and after every new message (so the caller has to throttle it). It gets null while there is no count to
     * show: the inbox could not be counted, it is being read again for new senders, or only failed rows are left.
     *
     * While another run has the inbox (the charging batch, when this is the import), [onProgress] gets that run's
     * progress, so the caller's display keeps moving; this run then goes on from where the other stopped.
     *
     * A message another run is working on is waited for, not passed over: the cursor would move past it for good, and
     * that run may fail before it stores anything. Afterwards the pipeline skips it when it was stored.
     *
     * A message the pipeline throws on waits for a later run ([BackfillStats.failed]) and this one goes on with the next
     * (see the class comment). Only the exception type is logged.
     *
     * [newRowsOnly] is the catch-up when the app opens: never a read again for new senders, which waits for the batch.
     */
    suspend fun run(
        shouldStop: () -> Boolean = { false },
        newRowsOnly: Boolean = false,
        onProgress: suspend (ImportProgress?) -> Unit = {},
        onBatch: suspend (BackfillStats) -> Unit = {},
    ): BackfillStats {
        if (!oneRun.tryLock()) {
            coroutineScope {
                val mirror = launch { live.state.collect { if (it.active) onProgress(it.progress) } }
                try {
                    oneRun.lock()
                } finally {
                    mirror.cancelAndJoin()
                }
            }
        }
        try {
            return runLocked(shouldStop, newRowsOnly, onProgress, onBatch)
        } finally {
            oneRun.unlock()
        }
    }

    /**
     * True when the inbox was read before and has rows after the last one read. One query for ids, no message is read.
     * False while the inbox is being read again from the start: the import's job does that, and gets to the new rows.
     */
    fun hasNewRows(): Boolean = cursor.lastRowId() > 0 && !cursor.rereading() && reader.count(cursor.lastRowId()) != 0

    /**
     * The next run reads the whole inbox, because messages are read by other [rules] than when the read the cursor belongs
     * to began. Once per [rules]: a read that was stopped goes on from its place. A message already stored is skipped.
     */
    suspend fun startOver(rules: String) = oneRun.withLock {
        if (cursor.rules() == rules) return@withLock
        if (cursor.lastRowId() > 0) goBackTo(1L)
        // Last: a process killed before this starts over again.
        cursor.setRules(rules)
    }

    /**
     * Puts the cursor before row [from], to read again from there. The cursor goes back first: a process killed between
     * these writes reads the inbox again anyway. Parsed and queued totals stay right, because a stored message is skipped
     * (ALREADY_STORED).
     */
    private fun goBackTo(from: Long) {
        cursor.setRereading(true)
        cursor.setLastRowId(minOf(cursor.lastRowId(), from - 1))
        cursor.setSenderKeys(knownKeys())
        cursor.setLastRereadAt(clock.instant())
        // Given-up rows are read again too, and counted again if they are given up again.
        cursor.setStats(cursor.stats().copy(missed = 0))
        cursor.setProgress(null)
    }

    private suspend fun runLocked(
        shouldStop: () -> Boolean,
        newRowsOnly: Boolean,
        onProgress: suspend (ImportProgress?) -> Unit,
        onBatch: suspend (BackfillStats) -> Unit,
    ): BackfillStats {
        val model = currentCoroutineContext()[ModelAtStart] ?: modelAtStart()
        return try {
            withContext(model ?: EmptyCoroutineContext) { Run(shouldStop, newRowsOnly, onProgress, onBatch).toEnd() }
        } finally {
            live.end()
        }
    }

    /** One run: rows after the cursor first, then the rows that were already waiting. */
    private inner class Run(
        private val shouldStop: () -> Boolean,
        private val newRowsOnly: Boolean,
        private val onProgress: suspend (ImportProgress?) -> Unit,
        private val onBatch: suspend (BackfillStats) -> Unit,
    ) {
        /** A cursor from before P34: it moved, but under no recorded set of keys. */
        private val legacy = cursor.senderKeys() == null && cursor.lastRowId() > 0

        /** The inbox is being read again for new senders: no count is shown and rows are not counted as read twice. */
        private var rereading = cursor.rereading()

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
            // A key the directory has dropped (its card or wallet is hidden) is new again when it comes back.
            cursor.senderKeys()?.let { prior -> knownKeys().let { known -> if (!known.containsAll(prior)) cursor.setSenderKeys(prior intersect known) } }
            if (cursor.senderKeys() == null && !legacy) cursor.setSenderKeys(knownKeys())
            // Before new rows move the cursor on: they are read with the whole directory anyway.
            if (!newRowsOnly && grown() && !legacy && firstNewRow() == null) cursor.setSenderKeys(knownKeys())
            place = if (rereading) null else placeInInbox()
            show()
            var readAll = readNew()
            var rereads = 0
            // Learned senders wait for each other, but never hold up an import: what waits is not part of it.
            val wait = !rereading && learnedJustRead()
            while (!newRowsOnly && readAll && grown() && !(wait && onlyLearnedAreNew()) && rereads < MAX_REREADS && !stop()) {
                val from = firstNewRow()
                if (from == null) {
                    cursor.setSenderKeys(knownKeys())
                    break
                }
                rereads++
                readAgain(from)
                readAll = readNew()
            }
            val complete = readAll && (newRowsOnly || !grown() || (wait && onlyLearnedAreNew()))
            if (complete && rereading) {
                rereading = false
                cursor.setRereading(false)
            }
            if (readAll && waiting.isNotEmpty()) {
                // Only rows that failed before are left: no count, or a full one would look stuck.
                place = null
                show()
            }
            retry(retries.filter { it in waiting && it !in failedNow })
            val missed = countAttempts()
            cursor.setFailedRows(waiting.values.toList())
            val saved = cursor.stats()
            val finished = complete && waiting.isEmpty()
            cursor.setStats(
                saved.copy(failed = waiting.size, missed = saved.missed + missed, finished = if (readAll) finished else saved.finished),
            )
            if (readAll) {
                // Finished: the whole inbox, messages deleted or received since the count included. Else nothing to count.
                place = if (finished) placeAtEnd() else null
                show()
            }
            return total.copy(failed = waiting.size, missed = missed, finished = finished)
        }

        /** The directory knows a key the read the cursor belongs to did not start with. */
        private fun grown(): Boolean {
            val prior = cursor.senderKeys() ?: return legacy
            return !prior.containsAll(knownKeys())
        }

        /** The keys the directory has gained since the read the cursor belongs to began; null when that is not recorded. */
        private fun newKeys(): Set<String>? = cursor.senderKeys()?.let { knownKeys() - it }

        private fun onlyLearnedAreNew(): Boolean = newKeys()?.all(isLearned) == true

        /** The inbox was read again a short while ago, and the first import is done. */
        private fun learnedJustRead(): Boolean {
            val last = cursor.lastRereadAt()?.takeIf { !it.isAfter(clock.instant()) } ?: return false
            return cursor.stats().finished && clock.instant().isBefore(last.plus(REREAD_SPACING))
        }

        /** The first row at or before the cursor that one of the new keys sent, or null when they sent none. */
        private fun firstNewRow(): Long? {
            // Given-up rows are tried again with the rest, wherever they are.
            val new = newKeys()?.takeIf { cursor.stats().missed == 0 } ?: return 1L
            return reader.firstRowFrom(cursor.lastRowId()) { header -> senderFilter.normalise(header)?.let { it in new } == true }
        }

        /** Starts the one more read, at row [from]. */
        private suspend fun readAgain(from: Long) {
            rereading = true
            goBackTo(from)
            place = null
            show()
        }

        /** Saves and shows [place] now. */
        private suspend fun show() {
            cursor.setProgress(place)
            live.show(place, now = true)
            onProgress(place)
        }

        private fun placeAtEnd(): ImportProgress? = try {
            reader.count(0)?.takeIf { it > 0 }?.let { ImportProgress(it, it) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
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
                        place?.let { at ->
                            val next = at.copy(done = (at.done + 1).coerceAtMost(at.total))
                            place = next
                            live.show(next)
                            onProgress(next)
                        }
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
            val key = when (val verdict = senderFilter.classify(m.sms.senderHeader)) {
                is SenderVerdict.Rejected -> null
                is SenderVerdict.Known -> verdict.key
                // The pipeline's admission gate decides; a message it does not admit is stored nowhere.
                is SenderVerdict.Unknown -> verdict.key
            }
            if (key == null) {
                waiting.remove(m.rowId)
                if (!rereading) delta = delta.copy(read = delta.read + 1)
                return true
            }
            val id = RawSmsIds.of(key, m.sms.receivedAt, m.sms.body)
            if (!inFlight.acquire(id, shouldStop)) return false
            val outcome = try {
                if (seenLive(key, m)) ParseOutcome.Ignored(IgnoreReason.ALREADY_STORED) else pipeline.process(m.sms, ParseMode.BACKFILL)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "backfill message failed: ${e.javaClass.simpleName}")
                null
            } finally {
                inFlight.release(id)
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
            // Read again: only what is new to the ledger is counted, the rest was counted the first time.
            val counts = if (rereading) outcome.changesLedger() else outcome !is ParseOutcome.Ignored || outcome.reason !in NOT_ADMITTED
            if (counts) delta = delta.copy(accepted = delta.accepted + 1)
            if (outcome != null) waiting.remove(m.rowId)
            if (!rereading) delta = delta.copy(read = delta.read + 1)
            return true
        }

        /**
         * A row with no sent time has another id than the same message had for the receiver, so it is known by its text: the
         * same sender wrote it, received up to [SAME_MESSAGE] before the row says.
         */
        private suspend fun seenLive(key: String, m: InboxMessage): Boolean =
            !m.hasSentTime && isStored(key, m.sms.body, m.sms.receivedAt.minus(SAME_MESSAGE), m.sms.receivedAt)

        private suspend fun save(lastHandled: Long?) {
            if (delta.stored > 0) derived.refresh()
            // The waiting rows first: a process killed between the two writes must not have moved past one.
            cursor.setFailedRows(waiting.values.toList())
            lastHandled?.let(cursor::setLastRowId)
            cursor.setProgress(place)
            val before = cursor.stats()
            // A finished import stays finished while new rows, or the whole inbox again, are read, unless a row fails.
            val saved = (before + delta).copy(failed = waiting.size, finished = before.finished && waiting.isEmpty())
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

        /** Learned senders alone do not start another read of the inbox sooner than this after the last one. */
        val REREAD_SPACING: Duration = Duration.ofHours(6)

        /** Reads from the start in one run for keys added meanwhile; one is the rule, the rest is for keys added during it. */
        const val MAX_REREADS = 3

        /** How long before an inbox row's arrival time the network may have stamped the same message. */
        val SAME_MESSAGE: Duration = Duration.ofMinutes(5)

        private val NOT_ADMITTED = setOf(IgnoreReason.UNREGISTERED_SENDER, IgnoreReason.PROMOTIONAL_SENDER)
        private const val TAG = "InboxBackfill"
    }
}
