@file:UseSerializers(InstantIso::class, LocalDateIso::class)

package dev.thecodepapaya.cardmaxxing.core.model

import dev.thecodepapaya.cardmaxxing.core.model.serialization.InstantIso
import dev.thecodepapaya.cardmaxxing.core.model.serialization.LocalDateIso
import java.time.Instant
import java.time.LocalDate
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.UseSerializers

/**
 * How money moved (D35). Values and meaning: template-format.md section 4.
 * Separate from the funding source, which is the event's instrument: UPI on a RuPay credit card is rail UPI on a
 * CREDIT_CARD instrument, and it is credit card spend.
 */
@Serializable
enum class Rail {
    @SerialName("card") CARD,
    @SerialName("upi") UPI,

    /** NEFT, IMPS, RTGS. */
    @SerialName("bank_transfer") BANK_TRANSFER,
    @SerialName("atm") ATM,
    @SerialName("other") OTHER,
}

/** Template funding_source (template-format.md section 4). A debit card is BANK_ACCOUNT with card_last4 set. */
@Serializable
enum class FundingSource {
    @SerialName("credit_card") CREDIT_CARD,
    @SerialName("bank_account") BANK_ACCOUNT,
}

@Serializable
enum class BalanceKind {
    /** Bank account: money available. */
    @SerialName("available_balance") AVAILABLE_BALANCE,

    /** Credit card: credit limit still available. */
    @SerialName("available_credit_limit") AVAILABLE_CREDIT_LIMIT,

    /** Credit card: amount owed. */
    @SerialName("outstanding") OUTSTANDING,
}

/** A balance figure read from an SMS. */
@Serializable
data class BalanceReading(val kind: BalanceKind, val amount: Paise)

@Serializable
enum class FeeKind {
    @SerialName("annual") ANNUAL,
    @SerialName("joining") JOINING,
    @SerialName("late_payment") LATE_PAYMENT,
    @SerialName("interest") INTEREST,
    @SerialName("forex_markup") FOREX_MARKUP,
    @SerialName("tax") TAX,
    @SerialName("other") OTHER,
}

/** Event types; values identical to template-format.md section 3. */
@Serializable
enum class EventType {
    @SerialName("spend") SPEND,
    @SerialName("refund") REFUND,
    @SerialName("payment_received") PAYMENT_RECEIVED,
    @SerialName("statement_generated") STATEMENT_GENERATED,
    @SerialName("due_reminder") DUE_REMINDER,
    @SerialName("balance_update") BALANCE_UPDATE,
    @SerialName("fee_charged") FEE_CHARGED,
    @SerialName("emi_conversion") EMI_CONVERSION,
    @SerialName("reward_points_credited") REWARD_POINTS_CREDITED,
    @SerialName("lounge_voucher_issued") LOUNGE_VOUCHER_ISSUED,
    @SerialName("terms_change") TERMS_CHANGE,
}

@Serializable
sealed interface EventSource {
    @Serializable
    @SerialName("sms")
    data class Sms(
        @SerialName("raw_sms_id") val rawSmsId: RawSmsId,
        @SerialName("parser_version") val parserVersion: ParserVersion,
    ) : EventSource

    /** Entered by the user. Stored in manual_entries, never derived, so it survives a rebuild. */
    @Serializable
    @SerialName("manual")
    data object Manual : EventSource
}

/**
 * Everything the ledger knows happened. Derived from raw SMS (rebuildable) or entered by hand.
 * JSON form: CoreJson, discriminator "type" = the @SerialName of the subclass.
 */
@Serializable
sealed interface Event {
    val id: EventId

    /** The funding source or account the event is about. */
    val instrumentId: InstrumentId

    /** When it happened, or when the SMS arrived if the text gives no time. */
    val occurredAt: Instant
    val source: EventSource
}

/** Money out of the instrument for a purchase or transfer. */
@Serializable
@SerialName("spend")
data class Spend(
    override val id: EventId,
    @SerialName("instrument_id") override val instrumentId: InstrumentId,
    @SerialName("occurred_at") override val occurredAt: Instant,
    override val source: EventSource,
    val amount: Paise,
    val rail: Rail,
    /** As written in the SMS. Stays on the phone. */
    @SerialName("merchant_raw") val merchantRaw: String?,
    /** Normalised: lower case, single spaces, matched against catalog eligible_merchants. */
    @SerialName("merchant_key") val merchantKey: String?,
    /** Catalog spend category key inferred from the merchant, or null if unknown. */
    val category: String?,
    @SerialName("upi_ref") val upiRef: String?,
    /** Balance the same SMS reported after the spend, if any. */
    @SerialName("balance_after") val balanceAfter: BalanceReading?,
) : Event

/** Money back: a refund, or a reversal of a failed transaction. */
@Serializable
@SerialName("refund")
data class Refund(
    override val id: EventId,
    @SerialName("instrument_id") override val instrumentId: InstrumentId,
    @SerialName("occurred_at") override val occurredAt: Instant,
    override val source: EventSource,
    val amount: Paise,
    val rail: Rail,
    @SerialName("merchant_raw") val merchantRaw: String?,
    @SerialName("merchant_key") val merchantKey: String?,
    val category: String?,
    @SerialName("upi_ref") val upiRef: String?,
    /** The spend it undoes, when it can be matched. */
    @SerialName("original_event_id") val originalEventId: EventId?,
    @SerialName("is_reversal") val isReversal: Boolean,
    @SerialName("balance_after") val balanceAfter: BalanceReading?,
) : Event

/** A card bill payment received, or money credited to a bank account. */
@Serializable
@SerialName("payment_received")
data class PaymentReceived(
    override val id: EventId,
    @SerialName("instrument_id") override val instrumentId: InstrumentId,
    @SerialName("occurred_at") override val occurredAt: Instant,
    override val source: EventSource,
    val amount: Paise,
    val rail: Rail,
    @SerialName("balance_after") val balanceAfter: BalanceReading?,
) : Event

@Serializable
@SerialName("statement_generated")
data class StatementGenerated(
    override val id: EventId,
    @SerialName("instrument_id") override val instrumentId: InstrumentId,
    @SerialName("occurred_at") override val occurredAt: Instant,
    override val source: EventSource,
    /** Stated in the SMS, else null and the arrival date stands in for it. */
    @SerialName("statement_date") val statementDate: LocalDate?,
    @SerialName("total_due") val totalDue: Paise?,
    @SerialName("minimum_due") val minimumDue: Paise?,
    @SerialName("due_date") val dueDate: LocalDate?,
) : Event

@Serializable
@SerialName("due_reminder")
data class DueReminder(
    override val id: EventId,
    @SerialName("instrument_id") override val instrumentId: InstrumentId,
    @SerialName("occurred_at") override val occurredAt: Instant,
    override val source: EventSource,
    @SerialName("due_date") val dueDate: LocalDate?,
    @SerialName("total_due") val totalDue: Paise?,
    @SerialName("minimum_due") val minimumDue: Paise?,
) : Event

/** An SMS whose point is a balance figure. */
@Serializable
@SerialName("balance_update")
data class BalanceUpdate(
    override val id: EventId,
    @SerialName("instrument_id") override val instrumentId: InstrumentId,
    @SerialName("occurred_at") override val occurredAt: Instant,
    override val source: EventSource,
    val reading: BalanceReading,
) : Event

@Serializable
@SerialName("fee_charged")
data class FeeCharged(
    override val id: EventId,
    @SerialName("instrument_id") override val instrumentId: InstrumentId,
    @SerialName("occurred_at") override val occurredAt: Instant,
    override val source: EventSource,
    val amount: Paise,
    @SerialName("fee_kind") val feeKind: FeeKind,
) : Event

@Serializable
@SerialName("emi_conversion")
data class EmiConversion(
    override val id: EventId,
    @SerialName("instrument_id") override val instrumentId: InstrumentId,
    @SerialName("occurred_at") override val occurredAt: Instant,
    override val source: EventSource,
    val amount: Paise,
    @SerialName("tenure_months") val tenureMonths: Int?,
    @SerialName("original_event_id") val originalEventId: EventId?,
) : Event

@Serializable
@SerialName("reward_points_credited")
data class RewardPointsCredited(
    override val id: EventId,
    @SerialName("instrument_id") override val instrumentId: InstrumentId,
    @SerialName("occurred_at") override val occurredAt: Instant,
    override val source: EventSource,
    val points: Long,
    @SerialName("balance_after") val balanceAfter: Long?,
) : Event

/** A lounge voucher arrived by SMS. Counts as one use of the matching quota (D24). */
@Serializable
@SerialName("lounge_voucher_issued")
data class LoungeVoucherIssued(
    override val id: EventId,
    @SerialName("instrument_id") override val instrumentId: InstrumentId,
    @SerialName("occurred_at") override val occurredAt: Instant,
    override val source: EventSource,
    @SerialName("benefit_type") val benefitType: BenefitType,
    val count: Int,
) : Event

@Serializable
@SerialName("terms_change")
data class TermsChange(
    override val id: EventId,
    @SerialName("instrument_id") override val instrumentId: InstrumentId,
    @SerialName("occurred_at") override val occurredAt: Instant,
    override val source: EventSource,
    @SerialName("effective_from") val effectiveFrom: LocalDate?,
) : Event

/** The one-tap manual log of a benefit use (D24). Source is always Manual. */
@Serializable
@SerialName("benefit_usage_logged")
data class BenefitUsageLogged(
    override val id: EventId,
    @SerialName("instrument_id") override val instrumentId: InstrumentId,
    @SerialName("occurred_at") override val occurredAt: Instant,
    override val source: EventSource,
    @SerialName("benefit_type") val benefitType: BenefitType,
    val count: Int,
) : Event
