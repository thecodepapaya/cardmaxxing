package app.cccompare.android.sms

import app.cccompare.core.model.ParseStatus
import app.cccompare.core.model.RawSmsId
import app.cccompare.core.model.ReviewReason
import app.cccompare.core.ports.ParseMode
import app.cccompare.core.ports.ParseOutcome

/** What one batch run did. Counts only. */
data class BacklogReport(
    val catchUp: BackfillStats?,
    val reparsed: Int,
    val retried: Int,
    val parsed: Int,
    val queued: Int,
    val stoppedEarly: Boolean,
)

/**
 * The body of [SmsBatchWorker], which runs while the phone charges:
 * 1. inbox catch-up (fast stages) when READ_SMS is granted;
 * 2. when templates changed (D54): re-parse, in mode REPARSE, every stored message that is PENDING or IN_REVIEW and
 *    every message parsed by a template that is now withdrawn;
 * 3. the slow stages (on-device LLM, backend templating) for messages still PENDING, and a retry of review items
 *    that failed only because the backend was unavailable (up to [maxBackendAttempts] attempts each).
 * Then the derived views are refreshed once.
 */
class SmsBacklogProcessor(
    private val pipeline: SmsParsePipeline,
    private val store: SmsStore,
    private val templates: SmsTemplateStore,
    private val backfill: InboxBackfill?,
    private val derived: DerivedViewsRefresher,
    private val maxBackendAttempts: Int = 5,
) {
    suspend fun run(reparse: Boolean, canReadInbox: Boolean, shouldStop: () -> Boolean = { false }): BacklogReport {
        var parsed = 0
        var queued = 0
        fun count(o: ParseOutcome) {
            when (o) {
                is ParseOutcome.Parsed -> parsed++
                is ParseOutcome.Queued -> queued++
                is ParseOutcome.Ignored -> Unit
            }
        }

        val catchUp = if (canReadInbox && backfill != null) backfill.run(shouldStop) else null

        var reparsed = 0
        if (reparse && !shouldStop()) {
            val withdrawn = templates.withdrawnIds()
            val ids = LinkedHashSet<RawSmsId>()
            store.rawWithStatus(ParseStatus.PENDING, ParseStatus.IN_REVIEW).forEach { ids += it.id }
            if (withdrawn.isNotEmpty()) {
                store.rawParsedByTemplates(withdrawn).filter { it.status == ParseStatus.PARSED }.forEach { ids += it.id }
            }
            for (chunk in ids.chunked(CHUNK)) {
                if (shouldStop()) break
                pipeline.reparse(chunk).forEach(::count)
                reparsed += chunk.size
            }
        }

        var retried = 0
        if (!shouldStop()) {
            val ids = LinkedHashSet<RawSmsId>()
            store.rawWithStatus(ParseStatus.PENDING).forEach { ids += it.id }
            store.openReviewItems(ReviewReason.BACKEND_UNAVAILABLE)
                .filter { it.attempts < maxBackendAttempts }
                .forEach { ids += it.rawSmsId }
            for (id in ids) {
                if (shouldStop()) break
                count(pipeline.retryStored(id, ParseMode.BACKFILL))
                retried++
            }
        }

        if (parsed + queued > 0) derived.refresh()
        return BacklogReport(catchUp, reparsed, retried, parsed, queued, stoppedEarly = shouldStop())
    }

    private companion object {
        const val CHUNK = 100
    }
}
