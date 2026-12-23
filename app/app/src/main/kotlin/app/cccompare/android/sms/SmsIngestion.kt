package app.cccompare.android.sms

import app.cccompare.core.model.RawSmsId
import app.cccompare.core.ports.IgnoreReason
import app.cccompare.core.ports.IncomingSms
import app.cccompare.core.ports.ParseMode
import app.cccompare.core.ports.ParseOutcome
import app.cccompare.core.ports.SenderFilter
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
    /** The scrubbed text of a stored message exactly as it would be sent, or null when the message is unknown. */
    private val scrubbedPreview: suspend (RawSmsId) -> String?,
) {
    /** True when [header] belongs to a registered, non-promotional sender. No I/O. */
    fun accepts(header: String): Boolean = senderFilter.accept(header) != null

    /**
     * Messages that just arrived (ON_ARRIVAL; D22: the on-device LLM runs on arrival too). Returns the outcomes of
     * the messages processed without an error, in order. A message that failed is caught later by the inbox catch-up.
     */
    suspend fun onArrival(messages: List<IncomingSms>): List<ParseOutcome> {
        val outcomes = messages.mapNotNull { sms ->
            if (!accepts(sms.senderHeader)) {
                ParseOutcome.Ignored(IgnoreReason.UNREGISTERED_SENDER)
            } else {
                try {
                    pipeline.process(sms, ParseMode.ON_ARRIVAL)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    null
                }
            }
        }
        if (outcomes.any { it.changesLedger() }) derived.refresh()
        return outcomes
    }

    /**
     * The user approved the previewed scrubbed text of a stored message (D42; UiHooks.retryWithConsent): run it again
     * with that exact text allowed, so it goes to the backend and the returned template is tested locally (D43).
     * Null when the message is unknown or already parsed or dismissed.
     */
    suspend fun retryWithConsent(id: RawSmsId): ParseOutcome? {
        val preview = scrubbedPreview(id) ?: return null
        consent.approve(preview)
        val outcome = try {
            pipeline.retry(id, ParseMode.ON_ARRIVAL)
        } finally {
            consent.revoke(preview)
        }
        if (outcome.changesLedger()) derived.refresh()
        return outcome
    }
}

/** Parsed and queued outcomes can add or remove events; ignored ones change nothing. */
internal fun ParseOutcome?.changesLedger(): Boolean = this is ParseOutcome.Parsed || this is ParseOutcome.Queued
