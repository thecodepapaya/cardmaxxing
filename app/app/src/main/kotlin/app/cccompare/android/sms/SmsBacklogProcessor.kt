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
 * 1. inbox catch-up (templates only) when READ_SMS is granted;
 * 2. when templates changed (D54, template-format.md 11): re-parse in mode REPARSE every stored message that is
 *    PENDING or IN_REVIEW, and every message parsed by a template that is now withdrawn;
 * 3. the slow stages (on-device LLM, then backend templating as consent allows) for messages left PENDING and for
 *    open review items that were deferred or hit an unavailable backend, at most [maxAttempts] attempts each.
 * Then the derived views are refreshed once.
 */
class SmsBacklogProcessor(
    private val pipeline: SmsPipeline,
    private val queries: BacklogQueries,
    private val backfill: InboxBackfill?,
    private val derived: DerivedViewsRefresher,
    private val maxAttempts: Int = DEFAULT_MAX_ATTEMPTS,
) {
    suspend fun run(reparse: Boolean, canReadInbox: Boolean, shouldStop: () -> Boolean = { false }): BacklogReport {
        var parsed = 0
        var queued = 0
        fun count(o: ParseOutcome?) {
            when (o) {
                is ParseOutcome.Parsed -> parsed++
                is ParseOutcome.Queued -> queued++
                is ParseOutcome.Ignored, null -> Unit
            }
        }

        val catchUp = if (canReadInbox && backfill != null) backfill.run(shouldStop) else null

        var reparsed = 0
        if (reparse && !shouldStop()) {
            val ids = LinkedHashSet<RawSmsId>()
            queries.rawWithStatus(ParseStatus.PENDING, ParseStatus.IN_REVIEW).forEach { ids += it.id }
            val withdrawn = queries.withdrawnTemplateIds()
            if (withdrawn.isNotEmpty()) {
                queries.rawParsedByTemplates(withdrawn).filter { it.status == ParseStatus.PARSED }.forEach { ids += it.id }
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
            queries.rawWithStatus(ParseStatus.PENDING).forEach { ids += it.id }
            queries.openReviewItems(*RETRY_REASONS)
                .filter { it.attempts < maxAttempts }
                .forEach { ids += it.rawSmsId }
            for (id in ids) {
                if (shouldStop()) break
                count(pipeline.retry(id, ParseMode.BACKFILL))
                retried++
            }
        }

        if (parsed + queued > 0) derived.refresh()
        return BacklogReport(catchUp, reparsed, retried, parsed, queued, stoppedEarly = shouldStop())
    }

    companion object {
        const val DEFAULT_MAX_ATTEMPTS = 3
        private const val CHUNK = 100

        /**
         * Reasons a later run can still fix without the user: deferred by the backfill (queued awaiting consent before
         * the LLM ran) or a backend that was unreachable.
         */
        private val RETRY_REASONS = arrayOf(ReviewReason.AWAITING_UPLOAD_CONSENT, ReviewReason.BACKEND_UNAVAILABLE)
    }
}
