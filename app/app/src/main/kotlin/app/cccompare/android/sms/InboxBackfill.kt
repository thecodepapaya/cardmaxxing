package app.cccompare.android.sms

import app.cccompare.core.ports.ParseMode
import app.cccompare.core.ports.ParseOutcome
import app.cccompare.core.ports.SenderFilter

/**
 * Imports historical SMS from the inbox, a batch at a time, from where the last run stopped.
 *
 * Only the fast stages run here: sender filter, templates and likely-event detection. A likely event that no
 * template matched is stored PENDING and left for [SmsBatchWorker], which runs the on-device LLM and backend
 * templating while the phone charges. Messages from unregistered or promotional senders are skipped before the
 * pipeline sees them and are never stored.
 *
 * The cursor (largest inbox `_id` handled) is saved after every batch, so a stopped run resumes without redoing
 * work. Running it again later is the catch-up for anything the receiver missed; already-stored messages are
 * recognised by RawSmsId and skipped.
 */
class InboxBackfill(
    private val reader: InboxReader,
    private val senderFilter: () -> SenderFilter,
    private val pipeline: SmsParsePipeline,
    private val cursor: BackfillCursorStore,
    private val derived: DerivedViewsRefresher,
    private val batchSize: Int = DEFAULT_BATCH,
) {
    init {
        require(batchSize > 0)
    }

    /**
     * Runs until the inbox is exhausted or [shouldStop] returns true between batches. Returns the totals of this run.
     * [onBatch] receives the cumulative totals after each batch (for progress reporting).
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
            val filter = senderFilter()
            var delta = BackfillStats(read = batch.size)
            for (m in batch) {
                if (filter.accept(m.sms.senderHeader) == null) continue
                delta = delta.copy(accepted = delta.accepted + 1)
                when (val r = pipeline.ingest(m.sms, ParseMode.BACKFILL, deferSlowStages = true)) {
                    is IngestResult.Deferred -> delta = delta.copy(deferred = delta.deferred + 1)
                    is IngestResult.Done -> when (r.outcome) {
                        is ParseOutcome.Parsed -> delta = delta.copy(parsed = delta.parsed + 1)
                        is ParseOutcome.Queued -> delta = delta.copy(queued = delta.queued + 1)
                        is ParseOutcome.Ignored -> Unit
                    }
                }
            }
            if (delta.parsed + delta.queued > 0) derived.refresh()
            cursor.setLastRowId(batch.maxOf { it.rowId })
            val total = cursor.stats() + delta
            cursor.setStats(total.copy(finished = false))
            run += delta
            onBatch(total)
        }
        return run
    }

    companion object {
        const val DEFAULT_BATCH = 200
    }
}
