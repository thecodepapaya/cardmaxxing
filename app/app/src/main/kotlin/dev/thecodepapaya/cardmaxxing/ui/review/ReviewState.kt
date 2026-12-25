package dev.thecodepapaya.cardmaxxing.ui.review

import androidx.compose.runtime.Immutable
import dev.thecodepapaya.cardmaxxing.ui.design.Tone
import dev.thecodepapaya.cardmaxxing.ui.format.Format
import dev.thecodepapaya.cardmaxxing.ui.source.ReviewEntry
import dev.thecodepapaya.cardmaxxing.ui.source.UploadResult
import dev.thecodepapaya.cardmaxxing.core.model.EventType
import dev.thecodepapaya.cardmaxxing.core.model.RawSmsId
import dev.thecodepapaya.cardmaxxing.core.model.ReviewReason
import dev.thecodepapaya.cardmaxxing.core.parsing.scrub.ScrubRules
import dev.thecodepapaya.cardmaxxing.pack.CurrentPack
import dev.thecodepapaya.cardmaxxing.core.ports.Placeholder
import java.time.LocalDate

@Immutable
data class ReviewRow(
    val id: RawSmsId,
    /** Sender header exactly as received, for example "AD-NWBANK-S". */
    val sender: String,
    val received: String,
    /** What the message seems to be, in plain words: "Looks like a payment you made". */
    val headline: String,
    /** Original body, shown on the phone only. */
    val body: String,
    /** Messages where a copy could help: the user can look at the copy and choose to send it (D42). */
    val canSend: Boolean,
    /** Short sender name for the row ("NWBANK"), from the normalised sender key. */
    val senderName: String = sender,
    /** One plain line under the message when there is something worth saying; null for most messages. */
    val note: String? = null,
    /** Sender and time under the headline: "NWBANK · 22 Dec, 1:30 pm". */
    val meta: String = "$senderName · $received",
    /** The user already said no to sending this one: it is listed apart and never asks again. */
    val declined: Boolean = false,
)

/** A piece of the copy as the sheet shows it: ordinary words, or ([hidden]) what stands where a detail was hidden. */
@Immutable
data class CopyPart(val text: String, val hidden: Boolean)

/** The copy the user approves. [text] is exactly what would be sent; [unsafe] blocks sending. */
@Immutable
data class ScrubPreview(
    val id: RawSmsId,
    val original: String,
    val text: String,
    val placeholders: Int,
    val unsafe: Boolean,
    /** The sender name that goes with the copy ("NWBANK"). */
    val senderName: String = "",
) {
    /** What TalkBack hears with the copy. */
    val replacedSummary: String
        get() = when (placeholders) {
            0 -> "Nothing was hidden."
            1 -> "1 detail hidden."
            else -> "$placeholders details hidden."
        }

    /** Chip beside the copy's label. */
    val replacedChip: String
        get() = if (placeholders == 0) "Nothing hidden" else "$placeholders hidden"

    /** The copy in readable form, for reading only: [text] is what is sent. */
    val parts: List<CopyPart>
        get() = ReviewPresenter.copyParts(text)

    /** What goes to the server besides the text: part of what the user agrees to, so always visible. */
    val alsoSent: String
        get() = if (senderName.isBlank()) "We'd also see who sent it, and what kind of message it is."
        else "We'd also see it came from $senderName, and what kind of message it is."

    /** The line under the sheet's title. Rules can miss a name in free text, so the user is asked to look for one. */
    val supporting: String
        get() = when {
            unsafe -> ReviewPresenter.CANNOT_SEND
            placeholders == 0 -> "We found nothing personal to hide, so please check it first."
            else -> "We've hidden the personal details we found. Check your name isn't there."
        }
}

/**
 * What happened after the user approved sending (D42), shown in the sheet in place of the copy. [sent] is false when
 * the user's tap did not go through; it only picks the haptic (confirm when true, reject otherwise), so it is also true
 * when the phone read the message without sending. [settled]: the message was dealt with elsewhere, so the tap neither
 * worked nor failed and there is no haptic.
 */
@Immutable
data class SendOutcome(val title: String, val body: String, val tone: Tone, val sent: Boolean, val settled: Boolean = false)

@Immutable
data class ReviewUiState(
    val loading: Boolean = true,
    val items: List<ReviewRow> = emptyList(),
    val preview: ScrubPreview? = null,
    val message: String? = null,
    /** The messages could not be loaded; the screen offers a retry. */
    val loadFailed: Boolean = false,
    /** The message whose copy is being prepared (its button shows a spinner). */
    val preparingId: RawSmsId? = null,
    /** The approved copy is being sent. */
    val sending: Boolean = false,
    /** The result of the last approved send; while set, the sheet shows it instead of the copy. */
    val outcome: SendOutcome? = null,
    /** Whether [message] reports a failure (the screen pairs it with a reject haptic instead of confirm). */
    val messageFailed: Boolean = false,
    /** Changes with every new [message], so the same words twice in a row are still shown twice. */
    val messageId: Int = 0,
    /** Messages being skipped right now; their actions are disabled. */
    val skippingIds: Set<RawSmsId> = emptySet(),
) {
    /** Messages where sending a copy could help and the user has not answered yet, first in the list. */
    val sendable: List<ReviewRow> get() = items.filter { it.canSend && !it.declined }

    /** Messages where it would not (card not recognised, or already tried), or that the phone has yet to try itself. */
    val others: List<ReviewRow> get() = items.filterNot { it.canSend }

    /** Messages the user chose not to send, last in the list. */
    val declined: List<ReviewRow> get() = items.filter { it.canSend && it.declined }
}

object ReviewPresenter {
    /** Reasons for which sending a copy could still help. Not WAITING_FOR_PHONE_MODEL: the phone tries first (P30). */
    private val sendable = setOf(
        ReviewReason.AWAITING_UPLOAD_CONSENT,
        ReviewReason.UPLOAD_DECLINED,
        ReviewReason.BACKEND_UNAVAILABLE,
        ReviewReason.LLM_GUARD_REJECTED,
    )

    /** What the sheet marks in red in a copy that cannot be sent. Only for show: [isUploadSafe] decides. */
    val digitRun = Regex("[0-9]{4,}")

    /**
     * The shared scrubbed-text check (docs/specs/scrub-check.md), the same one the pipeline and the last check before
     * upload apply, so Send is offered only for a copy they would let through. No copy is safe while [rules] cannot be read.
     */
    fun isUploadSafe(scrubbed: String, rules: () -> ScrubRules = { CurrentPack.shared.pack.scrubRules }): Boolean =
        runCatching { rules().check(scrubbed) == null }.getOrDefault(false)

    const val CANNOT_SEND = "We couldn't hide everything personal in this one, so we won't send it."

    private val placeholder = Regex("""\{([A-Z0-9_]+)(?::[^}]*)?\}""")

    /** Words shown for each kind of hidden detail, by the token written in the copy. */
    private val hiddenLabels: Map<String, String> = Placeholder.entries.associate { p ->
        p.token to when (p) {
            Placeholder.AMT -> "amount"
            Placeholder.BAL -> "balance"
            Placeholder.CARD4 -> "card number"
            Placeholder.ACCT -> "account number"
            Placeholder.REF -> "reference number"
            Placeholder.DATE -> "date"
            Placeholder.TIME -> "time"
            Placeholder.NAME -> "name"
            Placeholder.VPA -> "UPI ID"
            Placeholder.MERCHANT -> "shop or person"
            Placeholder.NUM -> "number"
            Placeholder.PHONE -> "phone number"
            Placeholder.EMAIL -> "email"
            Placeholder.URL -> "link"
        }
    }

    /**
     * The copy split for reading: `{AMT}` becomes a hidden part "amount", `{DATE:dd-MMM-yy}` "date"; everything else,
     * braces around an unknown word included, stays as it is. The exact text is always one tap away (D42).
     */
    fun copyParts(copy: String): List<CopyPart> = buildList {
        var i = 0
        placeholder.findAll(copy).forEach { m ->
            val label = hiddenLabels[m.groupValues[1]] ?: return@forEach
            if (m.range.first > i) add(CopyPart(copy.substring(i, m.range.first), hidden = false))
            add(CopyPart(label, hidden = true))
            i = m.range.last + 1
        }
        if (i < copy.length) add(CopyPart(copy.substring(i), hidden = false))
    }

    /** What the message seems to be about. A guess from its wording, so it says "looks like". */
    fun headline(type: EventType?): String = when (type) {
        EventType.SPEND -> "Looks like a payment you made"
        EventType.REFUND -> "Looks like a refund"
        EventType.PAYMENT_RECEIVED -> "Looks like a payment received"
        EventType.STATEMENT_GENERATED -> "Looks like a card statement"
        EventType.DUE_REMINDER -> "Looks like a bill reminder"
        EventType.BALANCE_UPDATE -> "Looks like a balance update"
        EventType.FEE_CHARGED -> "Looks like a fee"
        EventType.EMI_CONVERSION -> "Looks like an EMI"
        EventType.REWARD_POINTS_CREDITED -> "Looks like reward points"
        EventType.LOUNGE_VOUCHER_ISSUED -> "Looks like a lounge voucher"
        EventType.TERMS_CHANGE -> "Looks like a change to your card"
        null -> "Message from your bank"
    }

    /** Only what helps the user make sense of the message; why the app could not read it is never explained. */
    private fun note(r: ReviewReason): String? = when (r) {
        ReviewReason.INSTRUMENT_UNKNOWN -> "We couldn't tell which card or account this is for."
        ReviewReason.WAITING_FOR_PHONE_MODEL -> "Your phone is still getting ready to read this one."
        else -> null
    }

    /**
     * The sheet's result after an approved send. The result does not say whether the copy itself reached the server
     * (a refusal or a busy server counts as "unavailable" too), so the words never claim that nothing was sent.
     */
    fun outcome(result: UploadResult): SendOutcome = when (result) {
        UploadResult.PARSED -> SendOutcome(
            "Done, we can read it now",
            "Messages like this one can now be read on your phone.",
            Tone.Positive, sent = true,
        )
        UploadResult.PARSED_ON_PHONE -> SendOutcome(
            "Done, we can read it now",
            "Your phone could read this one by itself, so we didn't send the copy.",
            Tone.Positive, sent = true,
        )
        UploadResult.CHANGED -> SendOutcome(
            "This message changed",
            "Have another look before sending.",
            Tone.Neutral, sent = false,
        )
        UploadResult.BUSY -> SendOutcome(
            "Still reading this one",
            "Try again in a moment.",
            Tone.Neutral, sent = false,
        )
        UploadResult.STILL_QUEUED -> SendOutcome(
            "We still can't read this one",
            "There's nothing more you need to do. Skip it, or leave it here.",
            Tone.Neutral, sent = true,
        )
        UploadResult.BACKEND_UNAVAILABLE -> SendOutcome(
            "That didn't go through",
            "Check your internet and try again.",
            Tone.Negative, sent = false,
        )
        UploadResult.NOT_PROCESSED -> SendOutcome(
            "Nothing to send",
            "This message doesn't need your help any more.",
            Tone.Neutral, sent = false,
        )
        UploadResult.SETTLED_MEANWHILE -> SendOutcome(
            "This one is already sorted",
            "It was read or skipped in the meantime. The copy may already have been sent.",
            Tone.Neutral, sent = false, settled = true,
        )
    }

    /** The sheet's result when sending failed with an error. */
    val sendFailed = SendOutcome(
        "That didn't work",
        "Try again later. Your message is still here.",
        Tone.Negative, sent = false,
    )

    fun build(entries: List<ReviewEntry>, today: LocalDate): List<ReviewRow> =
        entries.filter { it.item.resolvedAt == null }
            .sortedByDescending { it.sms.receivedAt }
            .map { (item, sms) ->
                ReviewRow(
                    id = sms.id,
                    sender = sms.senderHeader,
                    received = Format.dateTime(sms.receivedAt, today),
                    headline = headline(item.detectedType),
                    body = sms.body,
                    canSend = item.reason in sendable,
                    senderName = sms.senderKey.ifBlank { sms.senderHeader },
                    note = note(item.reason),
                    declined = item.reason == ReviewReason.UPLOAD_DECLINED,
                )
            }
}
