package app.cccompare.android.ui.review

import app.cccompare.android.ui.format.Format
import app.cccompare.android.ui.source.ReviewEntry
import app.cccompare.android.ui.source.UploadResult
import app.cccompare.core.model.RawSmsId
import app.cccompare.core.model.ReviewReason
import java.time.LocalDate

data class ReviewRow(
    val id: RawSmsId,
    val sender: String,
    val received: String,
    val detected: String,
    val reason: String,
    /** Original body, shown on the phone only. */
    val body: String,
    /** Messages that may be sent for a template: the user can preview the scrubbed text and approve (D42). */
    val canSend: Boolean,
    val attempts: Int,
)

/** The scrubbed preview the user approves. [text] is exactly what would be sent; [unsafe] blocks sending. */
data class ScrubPreview(val id: RawSmsId, val original: String, val text: String, val placeholders: Int, val unsafe: Boolean)

data class ReviewUiState(
    val loading: Boolean = true,
    val items: List<ReviewRow> = emptyList(),
    val preview: ScrubPreview? = null,
    val message: String? = null,
)

object ReviewPresenter {
    /** Reasons for which sending the scrubbed text could still help. */
    private val sendable = setOf(
        ReviewReason.AWAITING_UPLOAD_CONSENT,
        ReviewReason.UPLOAD_DECLINED,
        ReviewReason.BACKEND_UNAVAILABLE,
        ReviewReason.LLM_GUARD_REJECTED,
    )

    /** Mirrors the pipeline's upload refusal (phone-data-model.md 8.1): no run of 4 or more ASCII digits may survive. */
    private val digitRun = Regex("[0-9]{4,}")

    fun isUploadSafe(scrubbed: String): Boolean = !digitRun.containsMatchIn(scrubbed)

    /** What actually happened after the user approved sending the scrubbed text. */
    fun uploadMessage(result: UploadResult): String = when (result) {
        UploadResult.PARSED -> "Sent the scrubbed text; the message is now read"
        UploadResult.STILL_QUEUED -> "Sent the scrubbed text, but the message still could not be read; it stays in review"
        UploadResult.BACKEND_UNAVAILABLE -> "Could not reach the server; the message stays in review and is retried later"
        UploadResult.NOT_PROCESSED -> "Nothing was sent: this message is no longer processed"
    }

    fun build(entries: List<ReviewEntry>, today: LocalDate): List<ReviewRow> =
        entries.filter { it.item.resolvedAt == null }
            .sortedByDescending { it.sms.receivedAt }
            .map { (item, sms) ->
                ReviewRow(
                    id = sms.id,
                    sender = sms.senderHeader,
                    received = Format.dateTime(sms.receivedAt, today),
                    detected = Format.eventType(item.detectedType),
                    reason = Format.reviewReason(item.reason),
                    body = sms.body,
                    canSend = item.reason in sendable,
                    attempts = item.attempts,
                )
            }
}
