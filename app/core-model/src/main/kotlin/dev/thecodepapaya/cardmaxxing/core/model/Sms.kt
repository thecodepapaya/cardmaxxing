@file:UseSerializers(InstantIso::class, LocalDateIso::class)

package dev.thecodepapaya.cardmaxxing.core.model

import dev.thecodepapaya.cardmaxxing.core.model.serialization.InstantIso
import dev.thecodepapaya.cardmaxxing.core.model.serialization.LocalDateIso
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.UseSerializers

@Serializable
enum class ParseStatus {
    /** Stored, not yet through the pipeline (for example backfill in progress). */
    @SerialName("pending") PENDING,
    @SerialName("parsed") PARSED,
    @SerialName("in_review") IN_REVIEW,

    /** The user dismissed it from the review queue. Kept, never re-parsed automatically. */
    @SerialName("dismissed") DISMISSED,
}

@Serializable
enum class ParsedBy {
    @SerialName("template") TEMPLATE,

    /** The deterministic structural extractor (8.6, P35): rules only, no bank names, no model. */
    @SerialName("structural") STRUCTURAL,
    @SerialName("on_device_llm") ON_DEVICE_LLM,

    /** A template the backend wrote for this message, tested locally first (D43). */
    @SerialName("backend_template") BACKEND_TEMPLATE,
    @SerialName("manual") MANUAL,
}

/**
 * One SMS from an admitted sender that the detector judged a likely event (D21).
 * Stored in the SQLCipher database. The source of truth: every event with an Sms source is rebuilt from these.
 * Admitted (8.5, P34): a sender in the phone's directory, or a business header whose message passed the admission
 * gate. Messages from personal numbers, promotional messages, messages that fail admission and messages detected as
 * not-an-event are never stored.
 */
@Serializable
data class RawSms(
    val id: RawSmsId,
    /** Header exactly as received, for example "AD-NWBANK-S". */
    @SerialName("sender_header") val senderHeader: String,
    /** Normalised registry key, for example "NWBANK" (catalog-schema.md, Sender). */
    @SerialName("sender_key") val senderKey: String,
    @SerialName("received_at") val receivedAt: Instant,
    val body: String,
    val status: ParseStatus,
    @SerialName("parsed_by") val parsedBy: ParsedBy?,
    /** Template that parsed it, when parsedBy is TEMPLATE or BACKEND_TEMPLATE. */
    @SerialName("template_id") val templateId: String?,
    /** Parser that produced the current derived events. Null until parsed. */
    @SerialName("parser_version") val parserVersion: ParserVersion?,
    @SerialName("last_parsed_at") val lastParsedAt: Instant?,
)

/**
 * Local state the server never sees, per template id (template-format.md section 10).
 * Template content is the SmsTemplate record; the two are stored side by side.
 */
@Serializable
data class TemplateLocalState(
    @SerialName("template_id") val templateId: String,
    /** When the phone first stored any version of this id. Set once. */
    @SerialName("first_seen_at") val firstSeenAt: Instant,
    /** Latest received_at of any message this template matched; never moves backwards. */
    @SerialName("last_matched_at") val lastMatchedAt: Instant?,
) {
    /** Retired as of t when t - reference > 183 days exactly (template-format.md section 10). */
    fun isRetiredAsOf(t: Instant): Boolean =
        Duration.between(lastMatchedAt ?: firstSeenAt, t) > RETIREMENT

    /** After a matched outcome in either mode. */
    fun matched(receivedAt: Instant): TemplateLocalState =
        copy(lastMatchedAt = if (lastMatchedAt == null || receivedAt.isAfter(lastMatchedAt)) receivedAt else lastMatchedAt)

    companion object {
        val RETIREMENT: Duration = Duration.ofDays(183)
    }
}

@Serializable
enum class ReviewReason {
    /** Backend template failed the local test against the original SMS (D43). */
    @SerialName("template_test_failed") TEMPLATE_TEST_FAILED,

    /** On-device LLM output failed the literal guard (D20) and the backend was not tried or failed. */
    @SerialName("llm_guard_rejected") LLM_GUARD_REJECTED,

    /**
     * The phone's own model has not tried it yet: put off, still downloading, or no answer (phone-data-model.md 8.1, P30).
     * Never offered for sending and never sent. Here `attempts` counts only runs in which the model was there and gave
     * no answer.
     */
    @SerialName("waiting_for_phone_model") WAITING_FOR_PHONE_MODEL,

    /** The user has not yet approved sending the scrubbed text (D42). */
    @SerialName("awaiting_upload_consent") AWAITING_UPLOAD_CONSENT,

    /** The user declined to send it. */
    @SerialName("upload_declined") UPLOAD_DECLINED,

    /** Network error, rate limit or server refusal. Retried by the daily job. */
    @SerialName("backend_unavailable") BACKEND_UNAVAILABLE,

    /** Parsed, but no instrument could be identified from it. */
    @SerialName("instrument_unknown") INSTRUMENT_UNKNOWN,
}

@Serializable
enum class ReviewResolution {
    @SerialName("parsed_by_new_template") PARSED_BY_NEW_TEMPLATE,
    @SerialName("entered_manually") ENTERED_MANUALLY,
    @SerialName("dismissed") DISMISSED,
}

/**
 * A bank account that waiting messages print and none has proven to be the user's (phone-data-model.md 8.7, "Is this your
 * account?", P105). [issuerId] is the sender's issuer key, [ending] the digits as printed, 3 to 6.
 */
@Serializable
data class UnprovenAccount(
    @SerialName("issuer_id") val issuerId: String,
    val ending: String,
)

/** The manual review queue, the last step of the parse order (D19). */
@Serializable
data class ReviewItem(
    @SerialName("raw_sms_id") val rawSmsId: RawSmsId,
    val reason: ReviewReason,
    /** What the detector thought it was, if anything. */
    @SerialName("detected_type") val detectedType: EventType?,
    @SerialName("created_at") val createdAt: Instant,
    val attempts: Int,
    @SerialName("resolved_at") val resolvedAt: Instant?,
    val resolution: ReviewResolution?,
    /** With [ReviewReason.INSTRUMENT_UNKNOWN] only: the account Review asks about. Null when there is nothing the user can be asked. */
    val account: UnprovenAccount? = null,
)

/** A manual entry; the source of truth for every Event with source Manual. */
@Serializable
data class ManualEntry(
    val id: EventId,
    @SerialName("created_at") val createdAt: Instant,
    val event: Event,
)

@Serializable
enum class BalanceBasis {
    /** The figure is exactly what the last SMS said; no events since. */
    @SerialName("observed") OBSERVED,

    /** Anchor adjusted by ledger events since it was observed. */
    @SerialName("estimated") ESTIMATED,
}

/** The last balance an SMS stated (D46). */
@Serializable
data class BalanceAnchor(
    @SerialName("instrument_id") val instrumentId: InstrumentId,
    val kind: BalanceKind,
    val amount: Paise,
    @SerialName("observed_at") val observedAt: Instant,
    @SerialName("source_event_id") val sourceEventId: EventId,
)

/** What the UI shows: a figure, whether it was observed or estimated, and when it was last observed. */
@Serializable
data class BalanceEstimate(
    val anchor: BalanceAnchor,
    val amount: Paise,
    val basis: BalanceBasis,
    /** Events applied on top of the anchor. 0 exactly when basis is OBSERVED. */
    @SerialName("events_applied") val eventsApplied: Int,
)

@Serializable
enum class BillingCycleMethod {
    @SerialName("user_override") USER_OVERRIDE,
    @SerialName("statement_history") STATEMENT_HISTORY,
    @SerialName("due_date_minus_grace") DUE_DATE_MINUS_GRACE,

    /** No statement day can be estimated (debit cards, bank accounts, or no evidence yet). */
    @SerialName("none") NONE,
}

@Serializable
data class BillingCycleEstimate(
    @SerialName("instrument_id") val instrumentId: InstrumentId,
    /** 1..31; months shorter than this use their last day. */
    @SerialName("statement_day") val statementDay: Int?,
    val method: BillingCycleMethod,
    /** 0.0..1.0. Internal; shown only in advanced settings (D23). */
    val confidence: Double,
    /** Observations that agreed with statementDay, and all observations used. */
    @SerialName("supporting_observations") val supportingObservations: Int,
    @SerialName("total_observations") val totalObservations: Int,
    /** Most common (statement date to due date) gap seen, else the issuer's typical grace days. */
    @SerialName("grace_days") val graceDays: Int?,
    @SerialName("next_statement_date") val nextStatementDate: LocalDate?,
    @SerialName("next_due_date") val nextDueDate: LocalDate?,
)
