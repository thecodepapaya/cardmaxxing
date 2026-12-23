package dev.thecodepapaya.cardmaxxing.ui.review

import androidx.compose.runtime.Immutable
import dev.thecodepapaya.cardmaxxing.ui.design.Tone
import dev.thecodepapaya.cardmaxxing.ui.format.Format
import dev.thecodepapaya.cardmaxxing.ui.source.ReviewEntry
import dev.thecodepapaya.cardmaxxing.ui.source.UploadResult
import dev.thecodepapaya.cardmaxxing.core.model.RawSmsId
import dev.thecodepapaya.cardmaxxing.core.model.ReviewReason
import java.time.LocalDate

@Immutable
data class ReviewRow(
    val id: RawSmsId,
    /** Sender header exactly as received, for example "AD-NWBANK-S". */
    val sender: String,
    val received: String,
    val detected: String,
    val reason: String,
    /** Original body, shown on the phone only. */
    val body: String,
    /** Messages that may be sent for a template: the user can preview the scrubbed text and approve (D42). */
    val canSend: Boolean,
    val attempts: Int,
    /** Short sender name for the row ("NWBANK"), from the normalised sender key. */
    val senderName: String = sender,
    /** Short status ("Needs your OK", "Unknown card"): what TalkBack hears for the status glyph. */
    val status: String = "",
    val statusTone: Tone = Tone.Neutral,
    /** One line under the message: the reason, plus how many times it was tried when that helps. */
    val detail: String = reason,
    /** Sender and time under the headline: "NWBANK · 22 Dec, 1:30 pm". */
    val meta: String = "$senderName · $received",
    /** Label of the send action, worded for the status ("Send anyway" after the user declined). Unused when ![canSend]. */
    val sendLabel: String = "Check and send",
)

/** The scrubbed preview the user approves. [text] is exactly what would be sent; [unsafe] blocks sending. */
@Immutable
data class ScrubPreview(val id: RawSmsId, val original: String, val text: String, val placeholders: Int, val unsafe: Boolean) {
    /** Legend under the scrubbed text. */
    val replacedSummary: String
        get() = when (placeholders) {
            0 -> "Nothing was replaced. Check that nothing of yours is left."
            1 -> "1 detail replaced, highlighted above. Check that nothing of yours is left."
            else -> "$placeholders details replaced, highlighted above. Check that nothing of yours is left."
        }
}

@Immutable
data class ReviewUiState(
    val loading: Boolean = true,
    val items: List<ReviewRow> = emptyList(),
    val preview: ScrubPreview? = null,
    val message: String? = null,
    /** The queue could not be read; the screen offers a retry. */
    val loadFailed: Boolean = false,
    /** The message whose scrub preview is being prepared (its button shows a spinner). */
    val preparingId: RawSmsId? = null,
    /** The approved scrubbed text is being sent. */
    val sending: Boolean = false,
) {
    /** Messages whose scrubbed text can be sent, first in the list. */
    val sendable: List<ReviewRow> get() = items.filter { it.canSend }

    /** Messages that sending would not help (unknown card, template did not fit). */
    val others: List<ReviewRow> get() = items.filterNot { it.canSend }

    /** Line under the screen title: "2 messages · 1 ready to send". */
    val summary: String? get() = ReviewPresenter.summary(items)
}

object ReviewPresenter {
    /** Reasons for which sending the scrubbed text could still help. */
    private val sendable = setOf(
        ReviewReason.AWAITING_UPLOAD_CONSENT,
        ReviewReason.UPLOAD_DECLINED,
        ReviewReason.BACKEND_UNAVAILABLE,
        ReviewReason.LLM_GUARD_REJECTED,
    )

    /** Mirrors the pipeline's upload refusal (phone-data-model.md 8.1): no run of 4 or more ASCII digits may survive. */
    val digitRun = Regex("[0-9]{4,}")

    fun isUploadSafe(scrubbed: String): Boolean = !digitRun.containsMatchIn(scrubbed)

    /** What actually happened after the user approved sending the scrubbed text. */
    fun uploadMessage(result: UploadResult): String = when (result) {
        UploadResult.PARSED -> "Sent the scrubbed text; the message is now read"
        UploadResult.STILL_QUEUED -> "Sent the scrubbed text, but the message still could not be read; it stays in review"
        UploadResult.BACKEND_UNAVAILABLE -> "Could not reach the server; the message stays in review and is retried later"
        UploadResult.NOT_PROCESSED -> "Nothing was sent: this message is no longer processed"
    }

    /**
     * Status word and tone per reason. One rule: Accent when the message waits on the user's OK and sending would
     * help; Neutral for everything the app handles or that the user cannot fix from here (retrying, declined, no
     * template fit, unknown card). Nothing on this screen is a warning: no message here is a fault the user must fix.
     */
    fun status(r: ReviewReason): Pair<String, Tone> = when (r) {
        ReviewReason.AWAITING_UPLOAD_CONSENT -> "Needs your OK" to Tone.Accent
        ReviewReason.LLM_GUARD_REJECTED -> "Needs your OK" to Tone.Accent
        ReviewReason.UPLOAD_DECLINED -> "Not sent" to Tone.Neutral
        ReviewReason.BACKEND_UNAVAILABLE -> "Will retry" to Tone.Neutral
        ReviewReason.TEMPLATE_TEST_FAILED -> "No match" to Tone.Neutral
        ReviewReason.INSTRUMENT_UNKNOWN -> "Unknown card" to Tone.Neutral
    }

    /** The send action's label: it must not contradict the status line above it. */
    fun sendLabel(r: ReviewReason): String = when (r) {
        ReviewReason.UPLOAD_DECLINED -> "Send anyway"
        ReviewReason.BACKEND_UNAVAILABLE -> "Try again now"
        else -> "Check and send"
    }

    fun summary(items: List<ReviewRow>): String? {
        if (items.isEmpty()) return null
        val n = items.size
        val ready = items.count { it.canSend }
        val head = if (n == 1) "1 message" else "$n messages"
        return if (ready == 0) "$head · all stay on this phone" else "$head · $ready ready to send"
    }

    private fun tries(n: Int): String? = when {
        n <= 0 -> null
        n == 1 -> "tried once"
        else -> "tried $n times"
    }

    fun build(entries: List<ReviewEntry>, today: LocalDate): List<ReviewRow> =
        entries.filter { it.item.resolvedAt == null }
            .sortedByDescending { it.sms.receivedAt }
            .map { (item, sms) ->
                val reason = Format.reviewReason(item.reason)
                val (status, tone) = status(item.reason)
                ReviewRow(
                    id = sms.id,
                    sender = sms.senderHeader,
                    received = Format.dateTime(sms.receivedAt, today),
                    detected = item.detectedType?.let(Format::eventType) ?: "Bank message",
                    reason = reason,
                    body = sms.body,
                    canSend = item.reason in sendable,
                    attempts = item.attempts,
                    senderName = sms.senderKey.ifBlank { sms.senderHeader },
                    status = status,
                    statusTone = tone,
                    detail = listOfNotNull(reason, tries(item.attempts)).joinToString(" · "),
                    sendLabel = sendLabel(item.reason),
                )
            }
}
