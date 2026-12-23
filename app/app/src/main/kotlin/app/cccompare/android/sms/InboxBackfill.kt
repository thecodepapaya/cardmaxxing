package app.cccompare.android.sms

import app.cccompare.core.ports.ParseMode
import app.cccompare.core.ports.ParseOutcome
import app.cccompare.core.ports.SenderFilter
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
 */
class InboxBackfill(
    private val reader: InboxReader,
    private val senderFilter: SenderFilter,
    private val pipeline: SmsPipeline,
    private val cursor: BackfillCursorStore,
    private val derived: DerivedViewsRefresher,
    private val batchSize: Int = DEFAULT_BATCH,
) {
    init {
        require(batchSize > 0)
    }

    /**
     * Runs until the inbox is exhausted or [shouldStop] returns true between messages. Returns this run's counts;
     * [onBatch] receives the cumulative counts (all runs) after each batch.
     */
    suspend fun run(shouldStop: () -> Boolean = { false }, onBatch: suspend (BackfillStats) -> Unit = {}): BackfillStats {
        var run = BackfillStats()
        while (!shouldStop()) {
            val batch = reader.readBatch(cursor.lastRowId(), batchSize)
            if (batch.isEmpty()) {
                run = run.copy(finished = true)
                cursor.setStats(cursor.stats().copy(finished = true))
                break
            }
            var delta = BackfillStats()
            var lastHandled: Long? = null
            withContext(DeferSlowStages) {
                for (m in batch) {
                    if (shouldStop()) break
                    delta = delta.copy(read = delta.read + 1)
                    if (senderFilter.accept(m.sms.senderHeader) != null) {
                        delta = delta.copy(accepted = delta.accepted + 1)
                        when (pipeline.process(m.sms, ParseMode.BACKFILL)) {
                            is ParseOutcome.Parsed -> delta = delta.copy(parsed = delta.parsed + 1)
                            is ParseOutcome.Queued -> delta = delta.copy(queued = delta.queued + 1)
                            is ParseOutcome.Ignored -> Unit
                        }
                    }
                    lastHandled = m.rowId
                }
            }
            if (delta.parsed + delta.queued > 0) derived.refresh()
            lastHandled?.let { cursor.setLastRowId(it) }
            val total = (cursor.stats() + delta).copy(finished = false)
            cursor.setStats(total)
            run += delta
            onBatch(total)
        }
        return run
    }

    companion object {
        const val DEFAULT_BATCH = 200
    }
}
