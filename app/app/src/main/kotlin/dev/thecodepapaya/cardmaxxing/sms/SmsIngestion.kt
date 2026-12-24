package dev.thecodepapaya.cardmaxxing.sms

import android.util.Log
import dev.thecodepapaya.cardmaxxing.core.model.RawSmsId
import dev.thecodepapaya.cardmaxxing.core.model.ReviewReason
import dev.thecodepapaya.cardmaxxing.core.parsing.pipeline.RawSmsIds
import dev.thecodepapaya.cardmaxxing.core.ports.IgnoreReason
import dev.thecodepapaya.cardmaxxing.core.ports.SenderVerdict
import dev.thecodepapaya.cardmaxxing.core.ports.IncomingSms
import dev.thecodepapaya.cardmaxxing.core.ports.ModelRun
import dev.thecodepapaya.cardmaxxing.core.ports.ParseMode
import dev.thecodepapaya.cardmaxxing.core.ports.ParseOutcome
import dev.thecodepapaya.cardmaxxing.core.ports.SenderFilter
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.withContext

/**
 * Entry points of SMS ingestion for the receiver and the review screen.
 *
 * The sender directory is asked first, before anything else touches the message: a message from a personal number or
 * a promotional sender is dropped here from its header alone and never stored (D18, P34). The rest go straight into the
 * pipeline, where a business sender in no directory is kept only if its message passes the admission gate (8.5).
 * After anything that can change the ledger, the derived views are refreshed.
 */
class SmsIngestion(
    private val senderFilter: SenderFilter,
    private val pipeline: SmsPipeline,
    private val derived: DerivedViewsRefresher,
    private val consent: GatedConsent,
    /** Shared with [SmsBacklogProcessor] and [InboxBackfill] so no two runs work on one message at once. */
    private val inFlight: InFlightIds = InFlightIds(),
    /** The scrubbed text of a stored message exactly as it would be sent, or null when the message is unknown. */
    private val scrubbedPreview: suspend (RawSmsId) -> String?,
) {
    /** False when a message with [header] is never read: a personal number, a short code or a promotional sender. No I/O. */
    fun mayKeep(header: String): Boolean = senderFilter.classify(header) !is SenderVerdict.Rejected

    /**
     * Messages that just arrived (ON_ARRIVAL; D22: the on-device LLM runs on arrival too). A message that throws is
     * skipped so the others still go through, and one another run is working on is left to it.
     * [ArrivalResult.needsBatch] then tells the caller to schedule a batch run, which retries anything stored as PENDING
     * and catches up from the inbox. It does so too when a message was queued that the on-device model has yet to try
     * (still downloading, or no answer in time). Only the exception type is logged.
     */
    suspend fun onArrival(messages: List<IncomingSms>): ArrivalResult {
        var failed = 0
        var busy = 0
        var modelMissed = 0
        val outcomes = messages.mapNotNull { sms ->
            val key = when (val verdict = senderFilter.classify(sms.senderHeader)) {
                is SenderVerdict.Rejected -> return@mapNotNull ParseOutcome.Ignored(verdict.reason)
                is SenderVerdict.Known -> verdict.key
                is SenderVerdict.Unknown -> verdict.key
            }
            run {
                val id = RawSmsIds.of(key, sms.receivedAt, sms.body)
                // Taken: another run is processing it now. That run may still fail before it stores the message.
                if (!inFlight.tryAcquire(id)) {
                    busy++
                    return@mapNotNull ParseOutcome.Ignored(IgnoreReason.ALREADY_STORED)
                }
                try {
                    val modelRun = ModelRun()
                    withContext(modelRun) { pipeline.process(sms, ParseMode.ON_ARRIVAL) }
                        .also { if (it is ParseOutcome.Queued && modelRun.missed) modelMissed++ }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "arrival processing failed: ${e.javaClass.simpleName}")
                    failed++
                    null
                } finally {
                    inFlight.release(id)
                }
            }
        }
        if (outcomes.any { it.changesLedger() }) derived.refresh()
        return ArrivalResult(outcomes, failed, busy, modelMissed)
    }

    /**
     * The user approved [previewedText], the scrubbed text of stored message [id] they were shown (D42;
     * UiHooks.retryWithConsent): run the message again with exactly that text allowed, so it goes to the backend and
     * the returned template is tested locally (D43). Nothing is sent when the message is being worked on elsewhere
     * ([ConsentRetry.Busy]) or would now give another text ([ConsentRetry.Changed]). A message still waiting for the
     * phone's own model is tried on the phone only: the pipeline takes no approval for it (P30).
     */
    suspend fun retryWithConsent(id: RawSmsId, previewedText: String): ConsentRetry {
        if (!inFlight.tryAcquire(id)) return ConsentRetry.Busy
        val outcome = try {
            val current = scrubbedPreview(id) ?: return ConsentRetry.Ran(null)
            if (current != previewedText) return ConsentRetry.Changed
            consent.approve(id, previewedText)
            pipeline.retry(id, ParseMode.ON_ARRIVAL)
        } finally {
            consent.revoke(id)
            inFlight.release(id)
        }
        if (outcome.changesLedger()) derived.refresh()
        // The gate always allows the approved text, so "still waiting for consent" means the pipeline had another one, or
        // the message was never offered for sending until now. Either way nothing was sent and the user looks again.
        if (outcome is ParseOutcome.Queued && outcome.item.reason == ReviewReason.AWAITING_UPLOAD_CONSENT) return ConsentRetry.Changed
        return ConsentRetry.Ran(outcome)
    }

    private companion object {
        const val TAG = "SmsIngestion"
    }
}

/** What [SmsIngestion.retryWithConsent] did. */
sealed interface ConsentRetry {
    /** The pipeline ran. [outcome] is null when the message is unknown, or already parsed or dismissed. */
    data class Ran(val outcome: ParseOutcome?) : ConsentRetry

    /** Not sent: the message no longer gives the text the user approved. */
    data object Changed : ConsentRetry

    /** Not sent: the receiver or a batch run is working on the message right now. */
    data object Busy : ConsentRetry
}

/**
 * What [SmsIngestion.onArrival] did: outcomes of the messages that did not throw, in order, how many threw, and how many
 * were [busy], taken by another run (reported in [outcomes] as ALREADY_STORED). [modelMissed] counts the messages queued
 * without the on-device model having tried them.
 */
data class ArrivalResult(val outcomes: List<ParseOutcome>, val failed: Int, val busy: Int = 0, val modelMissed: Int = 0) {
    /** Some message may not be stored, or the on-device model has yet to try it: a batch run should follow. */
    val needsBatch: Boolean get() = failed > 0 || busy > 0 || modelMissed > 0
}

/** Parsed and queued outcomes can add or remove events; ignored ones change nothing. */
internal fun ParseOutcome?.changesLedger(): Boolean = this is ParseOutcome.Parsed || this is ParseOutcome.Queued
