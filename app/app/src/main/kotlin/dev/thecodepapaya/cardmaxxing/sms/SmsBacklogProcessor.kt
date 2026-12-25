package dev.thecodepapaya.cardmaxxing.sms

import android.util.Log
import dev.thecodepapaya.cardmaxxing.core.model.ParseStatus
import dev.thecodepapaya.cardmaxxing.core.model.RawSms
import dev.thecodepapaya.cardmaxxing.core.model.RawSmsId
import dev.thecodepapaya.cardmaxxing.core.model.ReviewReason
import dev.thecodepapaya.cardmaxxing.core.ports.LlmAvailability
import dev.thecodepapaya.cardmaxxing.core.ports.ParseMode
import dev.thecodepapaya.cardmaxxing.core.ports.ParseOutcome
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.withContext

/** What one batch run did. Counts only. */
data class BacklogReport(
    /** Null when the inbox could not be read. */
    val catchUp: BackfillStats?,
    val reparsed: Int,
    val retried: Int,
    val parsed: Int,
    val queued: Int,
    val stoppedEarly: Boolean,
    /** Re-parses and retries that threw; they were skipped and are tried again on a later run. */
    val failed: Int = 0,
    /** Re-parses and retries skipped because the receiver or a consent retry was working on the same message. */
    val skippedInFlight: Int = 0,
)

/**
 * The body of [SmsBatchWorker], which runs while the phone charges:
 * 1. inbox catch-up (templates only) when READ_SMS is granted;
 * 2. when templates changed (D54, template-format.md 11): re-parse in mode REPARSE every stored message that is
 *    PENDING or IN_REVIEW, every message parsed by a template that is now withdrawn, and every message the structural
 *    extractor parsed from a sender one of the added or changed templates names;
 * 3. the slow stages (on-device LLM, then backend templating as consent allows) for messages left PENDING and for
 *    open review items that were deferred or hit an unavailable backend.
 * Then the derived views are refreshed once.
 *
 * Retry limits: BACKEND_UNAVAILABLE is "Retried by the daily job" (phone-data-model.md, ReviewReason) with no cap,
 * so it is retried on every run. So is WAITING_FOR_PHONE_MODEL; the pipeline decides when it has waited long enough
 * (P30). AWAITING_UPLOAD_CONSENT is retried while attempts <= [maxAttempts], and only when the model is there, because
 * nothing else in this step can help it and the attempt would be wasted.
 *
 * [modelAtStart] asks the phone's model once for the whole run ([ModelAtStart]); null: it is asked for every message.
 *
 * Each step is isolated per message: an exception from one message is counted in [BacklogReport.failed] and the
 * run goes on. An inbox that cannot be read does not hold up steps 2 and 3; [run] throws at the end, so the worker retries. Messages in [inFlight] are skipped so the live path and the batch never work on one message at once.
 */
class SmsBacklogProcessor(
    private val pipeline: SmsPipeline,
    private val queries: BacklogQueries,
    private val backfill: InboxBackfill?,
    private val derived: DerivedViewsRefresher,
    private val maxAttempts: Int = DEFAULT_MAX_ATTEMPTS,
    private val inFlight: InFlightIds = InFlightIds(),
    private val modelAtStart: suspend () -> ModelAtStart? = { null },
    /** A message that waits for its sender to be confirmed (8.5): trying it again changes nothing. */
    private val isHeld: (RawSms) -> Boolean = { false },
) {
    /**
     * [reparseSenders]: with [reparse], the senders the added or changed templates name, whose structurally parsed
     * messages a template may now replace (8.1); null when they are not known, and every such message is tried.
     */
    suspend fun run(
        reparse: Boolean,
        canReadInbox: Boolean,
        shouldStop: () -> Boolean = { false },
        reparseSenders: Set<String>? = null,
    ): BacklogReport {
        val model = modelAtStart()
        return withContext(model ?: EmptyCoroutineContext) { runSteps(reparse, reparseSenders, canReadInbox, shouldStop, model) }
    }

    private suspend fun runSteps(
        reparse: Boolean,
        reparseSenders: Set<String>?,
        canReadInbox: Boolean,
        shouldStop: () -> Boolean,
        model: ModelAtStart?,
    ): BacklogReport {
        var parsed = 0
        var queued = 0
        var failed = 0
        var skipped = 0
        fun count(o: ParseOutcome?) {
            when (o) {
                is ParseOutcome.Parsed -> parsed++
                is ParseOutcome.Queued -> queued++
                is ParseOutcome.Ignored, null -> Unit
            }
        }

        var catchUpError: Exception? = null
        val catchUp = try {
            if (canReadInbox && backfill != null) backfill.run(shouldStop) else null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            catchUpError = e
            null
        }

        var reparsed = 0
        if (reparse && !shouldStop()) {
            val ids = LinkedHashSet<RawSmsId>()
            queries.rawWithStatus(ParseStatus.PENDING, ParseStatus.IN_REVIEW).filterNot(isHeld).forEach { ids += it.id }
            val withdrawn = queries.withdrawnTemplateIds()
            if (withdrawn.isNotEmpty()) {
                queries.rawParsedByTemplates(withdrawn).filter { it.status == ParseStatus.PARSED }.forEach { ids += it.id }
            }
            // A template, where one matches now, replaces a structural parse; one that matches none keeps its parse.
            if (reparseSenders == null || reparseSenders.isNotEmpty()) {
                queries.rawParsedStructurally(reparseSenders).forEach { ids += it.id }
            }
            // One message at a time, so each is held only while it is worked on and a failure costs only itself.
            for (id in ids) {
                if (shouldStop()) break
                if (!inFlight.tryAcquire(id)) {
                    skipped++
                    continue
                }
                try {
                    val outcomes = guarded { pipeline.reparse(listOf(id)) }
                    if (outcomes == null) failed++ else outcomes.forEach(::count)
                } finally {
                    inFlight.release(id)
                }
                reparsed++
            }
        }

        var retried = 0
        if (!shouldStop()) {
            val ids = LinkedHashSet<RawSmsId>()
            queries.rawWithStatus(ParseStatus.PENDING).filterNot(isHeld).forEach { ids += it.id }
            val modelReady = model == null || model.availability == LlmAvailability.AVAILABLE
            queries.openReviewItems(*RETRY_REASONS)
                .filter { it.reason != ReviewReason.AWAITING_UPLOAD_CONSENT || (modelReady && it.attempts <= maxAttempts) }
                .forEach { ids += it.rawSmsId }
            for (id in ids) {
                if (shouldStop()) break
                if (!inFlight.tryAcquire(id)) {
                    skipped++
                    continue
                }
                try {
                    val result = guarded { Ok(pipeline.retry(id, ParseMode.BACKFILL)) }
                    if (result == null) failed++ else count(result.outcome)
                } finally {
                    inFlight.release(id)
                }
                retried++
            }
        }

        if (parsed + queued > 0) derived.refresh()
        catchUpError?.let { throw it }
        return BacklogReport(catchUp, reparsed, retried, parsed, queued, stoppedEarly = shouldStop(), failed, skipped)
    }

    /** Wraps a nullable outcome so a null result can be told apart from a failure. */
    private class Ok(val outcome: ParseOutcome?)

    /** Null when [block] threw (other than cancellation). Logs the exception type only. */
    private suspend fun <T : Any> guarded(block: suspend () -> T): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(TAG, "backlog step failed: ${e.javaClass.simpleName}")
        null
    }

    companion object {
        const val DEFAULT_MAX_ATTEMPTS = 3
        private const val TAG = "SmsBacklog"

        /**
         * Reasons a later run can still fix without the user: the phone's model has yet to try the message, or may read
         * it at another try, or the backend was unreachable.
         */
        private val RETRY_REASONS =
            arrayOf(ReviewReason.WAITING_FOR_PHONE_MODEL, ReviewReason.AWAITING_UPLOAD_CONSENT, ReviewReason.BACKEND_UNAVAILABLE)
    }
}
