package dev.thecodepapaya.cardmaxxing.sms

import android.util.Log
import dev.thecodepapaya.cardmaxxing.core.model.RawSmsId
import dev.thecodepapaya.cardmaxxing.core.parsing.pipeline.RawSmsIds
import dev.thecodepapaya.cardmaxxing.core.ports.IgnoreReason
import dev.thecodepapaya.cardmaxxing.core.ports.IncomingSms
import dev.thecodepapaya.cardmaxxing.core.ports.ParseMode
import dev.thecodepapaya.cardmaxxing.core.ports.ParseOutcome
import dev.thecodepapaya.cardmaxxing.core.ports.SenderFilter
import kotlin.coroutines.cancellation.CancellationException

/**
 * Entry points of SMS ingestion for the receiver and the review screen.
 *
 * The sender filter runs first, before anything else touches the message: a message from an unregistered or
 * promotional sender is dropped here and never stored (D18). Accepted messages go straight into the pipeline.
 * After anything that can change the ledger, the derived views are refreshed.
 */
class SmsIngestion(
    private val senderFilter: SenderFilter,
    private val pipeline: SmsPipeline,
    private val derived: DerivedViewsRefresher,
    private val consent: GatedConsent,
    /** Shared with [SmsBacklogProcessor] so the batch skips messages being processed here. */
    private val inFlight: InFlightIds = InFlightIds(),
    /** The scrubbed text of a stored message exactly as it would be sent, or null when the message is unknown. */
    private val scrubbedPreview: suspend (RawSmsId) -> String?,
) {
    /** True when [header] belongs to a registered, non-promotional sender. No I/O. */
    fun accepts(header: String): Boolean = senderFilter.accept(header) != null

    /**
     * Messages that just arrived (ON_ARRIVAL; D22: the on-device LLM runs on arrival too). A message that throws is
     * skipped so the others still go through; [ArrivalResult.failed] tells the caller to schedule a batch run, which
     * retries anything stored as PENDING and catches up from the inbox. Only the exception type is logged.
     */
    suspend fun onArrival(messages: List<IncomingSms>): ArrivalResult {
        var failed = 0
        val outcomes = messages.mapNotNull { sms ->
            if (!accepts(sms.senderHeader)) {
                ParseOutcome.Ignored(IgnoreReason.UNREGISTERED_SENDER)
            } else {
                val id = senderFilter.normalise(sms.senderHeader)?.let { RawSmsIds.of(it, sms.receivedAt, sms.body) }
                val held = id != null && inFlight.tryAcquire(id)
                try {
                    pipeline.process(sms, ParseMode.ON_ARRIVAL)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "arrival processing failed: ${e.javaClass.simpleName}")
                    failed++
                    null
                } finally {
                    if (held) inFlight.release(id!!)
                }
            }
        }
        if (outcomes.any { it.changesLedger() }) derived.refresh()
        return ArrivalResult(outcomes, failed)
    }

    /**
     * The user approved the previewed scrubbed text of a stored message (D42; UiHooks.retryWithConsent): run it again
     * with that exact text allowed, so it goes to the backend and the returned template is tested locally (D43).
     * Null when the message is unknown or already parsed or dismissed.
     */
    suspend fun retryWithConsent(id: RawSmsId): ParseOutcome? {
        val preview = scrubbedPreview(id) ?: return null
        val held = inFlight.tryAcquire(id)
        consent.approve(preview)
        val outcome = try {
            pipeline.retry(id, ParseMode.ON_ARRIVAL)
        } finally {
            consent.revoke(preview)
            if (held) inFlight.release(id)
        }
        if (outcome.changesLedger()) derived.refresh()
        return outcome
    }

    private companion object {
        const val TAG = "SmsIngestion"
    }
}

/** What [SmsIngestion.onArrival] did: outcomes of the messages processed without an error, in order, and how many threw. */
data class ArrivalResult(val outcomes: List<ParseOutcome>, val failed: Int)

/** Parsed and queued outcomes can add or remove events; ignored ones change nothing. */
internal fun ParseOutcome?.changesLedger(): Boolean = this is ParseOutcome.Parsed || this is ParseOutcome.Queued
