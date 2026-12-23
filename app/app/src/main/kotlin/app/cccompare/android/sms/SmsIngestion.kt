package app.cccompare.android.sms

import app.cccompare.core.model.RawSmsId
import app.cccompare.core.ports.IgnoreReason
import app.cccompare.core.ports.IncomingSms
import app.cccompare.core.ports.ParseMode
import app.cccompare.core.ports.ParseOutcome
import app.cccompare.core.ports.SenderFilter
import kotlin.coroutines.cancellation.CancellationException

/**
 * Entry points of SMS ingestion for the receiver and the screens.
 *
 * The sender filter runs first, before anything else touches the message: a message from an unregistered or
 * promotional sender is dropped here and never stored (D18). Accepted messages go straight into the pipeline.
 */
class SmsIngestion(
    private val senderFilter: () -> SenderFilter,
    private val pipeline: SmsParsePipeline,
    private val derived: DerivedViewsRefresher,
) {
    /** True when [header] belongs to a registered, non-promotional sender. Cheap; no I/O. */
    fun accepts(header: String): Boolean = senderFilter().accept(header) != null

    /**
     * Messages that just arrived (ON_ARRIVAL, D22: the LLM runs on arrival too). Returns the outcomes of the messages that were
     * processed without an error. A failure on one message does not stop the others; that message is caught later by the inbox catch-up.
     */
    suspend fun onArrival(messages: List<IncomingSms>): List<ParseOutcome> {
        val outcomes = messages.map { sms ->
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
        return outcomes.filterNotNull()
    }

    /**
     * Runs stored messages again now, for example after the user approved sending the scrubbed preview (D42).
     * Uses ON_ARRIVAL, so the consent decision may now allow the upload.
     */
    suspend fun retry(ids: List<RawSmsId>, mode: ParseMode = ParseMode.ON_ARRIVAL): List<ParseOutcome> {
        val outcomes = ids.map { pipeline.retryStored(it, mode) }
        if (outcomes.any { it.changesLedger() }) derived.refresh()
        return outcomes
    }

    /**
     * The user approved the previewed scrubbed text of this stored message (D42, UiHooks.retryWithConsent): run it
     * again with consent ALLOW, so the scrubbed text goes to the backend and the template is tested locally (D43).
     */
    suspend fun retryWithConsent(id: RawSmsId): ParseOutcome {
        val outcome = pipeline.retryStored(id, ParseMode.ON_ARRIVAL, consentGiven = true)
        if (outcome.changesLedger()) derived.refresh()
        return outcome
    }
}

/** Parsed and queued outcomes can add or remove events; ignored ones change nothing. */
internal fun ParseOutcome?.changesLedger(): Boolean = this is ParseOutcome.Parsed || this is ParseOutcome.Queued
