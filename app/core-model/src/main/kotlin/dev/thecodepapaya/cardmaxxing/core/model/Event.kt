@file:UseSerializers(InstantIso::class, LocalDateIso::class)

package dev.thecodepapaya.cardmaxxing.core.model

import dev.thecodepapaya.cardmaxxing.core.model.serialization.InstantIso
import dev.thecodepapaya.cardmaxxing.core.model.serialization.LocalDateIso
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Instant
import java.time.LocalDate
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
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

/** Where the rupee value of a [ForeignAmount] came from (8.8). */
@Serializable
enum class RupeeSource {
    /** The same message states it. */
    @SerialName("stated") STATED,
    /** A later message of the bank posted the payment in rupees; the two are linked. */
    @SerialName("posted") POSTED,
    /** The user typed it. */
    @SerialName("user") USER,
    /** Nobody has said: the phone's own [RupeeEstimate]. */
    @SerialName("estimated") ESTIMATED,
}

/**
 * How the phone estimated the rupees of a [ForeignAmount]: everything the figure follows from, so it can be explained and
 * is the same whenever it is worked out again (8.8). Made once and kept; a later rate or fee does not change it.
 */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class RupeeEstimate(
    /** Millionths of a rupee for one unit of the currency. */
    @SerialName("rate_micros") val rateMicros: Long,
    /** The day the rate is of: the payment's, or the last one before it that has a rate. */
    @SerialName("rate_on") val rateOn: LocalDate,
    /** The foreign currency fee, in basis points, without the GST that [rupeesFor] adds on it. */
    @SerialName("markup_bp") val markupBp: Int,
    /** The catalog states no fee for the card, so [markupBp] is [DEFAULT_MARKUP_BP]. */
    @SerialName("markup_assumed") @EncodeDefault(EncodeDefault.Mode.NEVER) val markupAssumed: Boolean = false,
    /** The bank reported the fee in a message of its own, so neither it nor its GST is in the rupees. Never stored: ForeignSettlement works it out. */
    @SerialName("fee_apart") @EncodeDefault(EncodeDefault.Mode.NEVER) val feeApart: Boolean = false,
) {
    init {
        require(rateMicros > 0) { "a rate is above zero" }
        require(markupBp >= 0) { "a markup is not negative" }
    }

    /** [hundredths] of the currency in paise, with the fee and the GST on it, half up. Exact until that one rounding. */
    fun rupeesFor(hundredths: Long): Paise {
        val fee = if (feeApart) 0L else markupBp * (100L + GST_PERCENT)
        val exact = BigDecimal(hundredths) * BigDecimal(rateMicros) * BigDecimal(WHOLE_BP * 100L + fee)
        return Paise(exact.divide(PER_UNIT, 0, RoundingMode.HALF_UP).longValueExact())
    }

    companion object {
        /** The fee taken for a card whose own is not known: 3.5%, the owner's choice (D113). A fee the catalog states always wins. */
        const val DEFAULT_MARKUP_BP = 350

        /** GST, in percent of the fee itself, on a stated fee and the default alike. Owner, 2026-12-25 (D113): "leave at 3.5% + GST". */
        const val GST_PERCENT = 18
        private const val WHOLE_BP = 10_000
        private val PER_UNIT = BigDecimal(1_000_000L * WHOLE_BP * 100)
    }
}

/**
 * An amount in a currency other than the rupee (8.8). [hundredths] counts hundredths of the unit for every currency,
 * also for those that print no decimals (JPY 500 is 50000). [currency] is ISO 4217 and never INR. [rupees] says where
 * the event's rupee `amount` came from; null while it is unknown, and then `amount` is zero.
 */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class ForeignAmount(
    @SerialName("amount") val hundredths: Long,
    val currency: String,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val rupees: RupeeSource? = null,
    /** Kept beside a value the user typed too: it counts again when that is removed. Null when no rate was known. */
    @EncodeDefault(EncodeDefault.Mode.NEVER) val estimate: RupeeEstimate? = null,
) {
    init {
        require(currency.length == 3 && currency.all { it in 'A'..'Z' } && currency != "INR") { "foreign currency expected" }
        require(hundredths >= 0) { "amount must not be negative" }
    }

    /** The bank has said what this is in rupees: in the same message or in a later one. */
    val fromBank: Boolean get() = rupees == RupeeSource.STATED || rupees == RupeeSource.POSTED

    /** The figure alone, for comparing two copies of one payment. */
    val figure: Pair<Long, String> get() = hundredths to currency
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

@OptIn(ExperimentalSerializationApi::class)
@Serializable
sealed interface EventSource {
    @Serializable
    @SerialName("sms")
    data class Sms(
        @SerialName("raw_sms_id") val rawSmsId: RawSmsId,
        @SerialName("parser_version") val parserVersion: ParserVersion,
        /** When the message arrived: orders events of one [Event.occurredAt] (8.2). Null only in hand-written fixtures. */
        @EncodeDefault(EncodeDefault.Mode.NEVER) @SerialName("received_at") val receivedAt: Instant? = null,
        /** The hash of the message's text: tells one message delivered twice from two that read alike (8.2). Null as above. */
        @EncodeDefault(EncodeDefault.Mode.NEVER) @SerialName("text_hash") val textHash: Int? = null,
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

    /** When it happened, as far as the SMS says, and never later than it arrived (section 4). */
    val occurredAt: Instant
    val source: EventSource
}

/** An event that moves money. [amount] is always rupees: what it adds to a rupee total, zero while that is unknown (8.8). */
sealed interface MoneyEvent : Event {
    val amount: Paise
    val foreign: ForeignAmount?
}

/** In another currency and no rupee value, not even an estimate: in no rupee total, shown apart (8.8). */
val Event.isUnconverted: Boolean get() = (this as? MoneyEvent)?.foreign?.let { it.rupees == null } == true

/** In another currency, and [MoneyEvent.amount] is the phone's own estimate (8.8). */
val Event.isEstimated: Boolean get() = (this as? MoneyEvent)?.foreign?.rupees == RupeeSource.ESTIMATED

/** In another currency, and the bank has not said the rupees: an estimate, a typed value or nothing stands in for them (8.8). */
val Event.awaitsPosting: Boolean get() = (this as? MoneyEvent)?.foreign?.fromBank == false

/** This event with [amount] as the rupee value of its foreign amount; unchanged when it has none. */
fun MoneyEvent.withRupees(amount: Paise, from: RupeeSource): MoneyEvent {
    val known = foreign?.copy(rupees = from) ?: return this
    return when (this) {
        is Spend -> copy(amount = amount, foreign = known)
        is Refund -> copy(amount = amount, foreign = known)
        is PaymentReceived -> copy(amount = amount, foreign = known)
        is FeeCharged -> copy(amount = amount, foreign = known)
    }
}

/** This event with [estimate] as the rupee value of its foreign amount; unchanged when it has none. */
fun MoneyEvent.estimated(estimate: RupeeEstimate): MoneyEvent {
    val known = foreign?.copy(estimate = estimate) ?: return this
    val open = when (this) {
        is Spend -> copy(foreign = known)
        is Refund -> copy(foreign = known)
        is PaymentReceived -> copy(foreign = known)
        is FeeCharged -> copy(foreign = known)
    }
    return open.withRupees(estimate.rupeesFor(known.hundredths), RupeeSource.ESTIMATED)
}

/** This event in its own currency alone, whoever said what it is in rupees; unchanged when it is in rupees. */
fun MoneyEvent.withoutRupees(): MoneyEvent {
    val alone = foreign?.copy(rupees = null, estimate = null) ?: return this
    return when (this) {
        is Spend -> copy(amount = Paise.ZERO, foreign = alone)
        is Refund -> copy(amount = Paise.ZERO, foreign = alone)
        is PaymentReceived -> copy(amount = Paise.ZERO, foreign = alone)
        is FeeCharged -> copy(amount = Paise.ZERO, foreign = alone)
    }
}

/** Money out of the instrument for a purchase or transfer. */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
@SerialName("spend")
data class Spend(
    override val id: EventId,
    @SerialName("instrument_id") override val instrumentId: InstrumentId,
    @SerialName("occurred_at") override val occurredAt: Instant,
    override val source: EventSource,
    override val amount: Paise,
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
    /** Set when the message states the amount in another currency; [amount] is then its rupee value, or zero (8.8). */
    @EncodeDefault(EncodeDefault.Mode.NEVER) override val foreign: ForeignAmount? = null,
    /** The amount is foreign, or the message says the transaction is international (8.8). */
    @EncodeDefault(EncodeDefault.Mode.NEVER) val international: Boolean = false,
    /** The reference the message prints, of any kind (UPI, NEFT, a bank's own); tells an own transfer (8.2). */
    @EncodeDefault(EncodeDefault.Mode.NEVER) val reference: String? = null,
    /**
     * The user's own wallet this card payment put money in (8.2, P95): it stays a spend of the card, and is in no total over
     * all cards, because what the wallet pays is counted there. OwnTransfers works it out whenever the ledger is read; never in JSON.
     */
    @Transient val loadedTo: InstrumentId? = null,
    /**
     * The own card, account or wallet this would have gone to, had the user not said that it was a spend (8.2, P98). It counts like
     * any spend; the screens offer the way back by it. Worked out like [loadedTo]; never in JSON.
     */
    @Transient val saidNotTo: InstrumentId? = null,
    /**
     * The message tells again of money that left: a bank says that the user's transfer reached somebody, or a wallet's shop that
     * the order paid with it is confirmed. Most say it after the payment's own message (8.2).
     */
    @EncodeDefault(EncodeDefault.Mode.NEVER) val confirmsDebit: Boolean = false,
) : MoneyEvent

/** Money back: a refund, or a reversal of a failed transaction. */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
@SerialName("refund")
data class Refund(
    override val id: EventId,
    @SerialName("instrument_id") override val instrumentId: InstrumentId,
    @SerialName("occurred_at") override val occurredAt: Instant,
    override val source: EventSource,
    override val amount: Paise,
    val rail: Rail,
    @SerialName("merchant_raw") val merchantRaw: String?,
    @SerialName("merchant_key") val merchantKey: String?,
    val category: String?,
    @SerialName("upi_ref") val upiRef: String?,
    /** The spend it undoes, when it can be matched. */
    @SerialName("original_event_id") val originalEventId: EventId?,
    @SerialName("is_reversal") val isReversal: Boolean,
    @SerialName("balance_after") val balanceAfter: BalanceReading?,
    @EncodeDefault(EncodeDefault.Mode.NEVER) override val foreign: ForeignAmount? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val international: Boolean = false,
) : MoneyEvent

/** Which of the two messages some banks send about one card payment this is, by its wording (8.2). Null: neither, or unclear. */
@Serializable
enum class PaymentStep {
    @SerialName("received") RECEIVED,
    @SerialName("credited") CREDITED,
}

/** A card bill payment received, or money credited to a bank account or a wallet. */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
@SerialName("payment_received")
data class PaymentReceived(
    override val id: EventId,
    @SerialName("instrument_id") override val instrumentId: InstrumentId,
    @SerialName("occurred_at") override val occurredAt: Instant,
    override val source: EventSource,
    override val amount: Paise,
    val rail: Rail,
    @SerialName("balance_after") val balanceAfter: BalanceReading?,
    @EncodeDefault(EncodeDefault.Mode.NEVER) override val foreign: ForeignAmount? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val step: PaymentStep? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val reference: String? = null,
    /** Wallets: the last day this money can be spent, when the message prints one (8.2, "Money that runs out"). */
    @EncodeDefault(EncodeDefault.Mode.NEVER) @SerialName("expires_on") val expiresOn: LocalDate? = null,
    /** Wallets: the provider gave it (cashback, a promotional credit); the user did not add it, so it is never one side of a transfer. */
    @EncodeDefault(EncodeDefault.Mode.NEVER) val promotional: Boolean = false,
) : MoneyEvent

/**
 * Money the user moved from a bank account to a card, a wallet or another account of their own (8.2, P94, P95): out of the account like a
 * [Spend], but in no spend total. OwnTransfers makes it from a [Spend], with its id, whenever the ledger is read; it is never stored.
 */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
@SerialName("own_transfer")
data class OwnTransfer(
    override val id: EventId,
    @SerialName("instrument_id") override val instrumentId: InstrumentId,
    @SerialName("occurred_at") override val occurredAt: Instant,
    override val source: EventSource,
    val amount: Paise,
    val rail: Rail,
    @SerialName("balance_after") val balanceAfter: BalanceReading?,
    /** The card, account or wallet the money went to. */
    @SerialName("to_instrument_id") val to: InstrumentId,
    /** The debit's, when it is in another currency: [amount] is then its rupee value (8.8). */
    @EncodeDefault(EncodeDefault.Mode.NEVER) val foreign: ForeignAmount? = null,
    /** Who the debit's message says was paid ([Spend.merchantRaw]), so a wrong join can be seen (P98). Taken from the debit; never stored, never in JSON. */
    @Transient val paidTo: String? = null,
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

@OptIn(ExperimentalSerializationApi::class)
@Serializable
@SerialName("fee_charged")
data class FeeCharged(
    override val id: EventId,
    @SerialName("instrument_id") override val instrumentId: InstrumentId,
    @SerialName("occurred_at") override val occurredAt: Instant,
    override val source: EventSource,
    override val amount: Paise,
    @SerialName("fee_kind") val feeKind: FeeKind,
    @EncodeDefault(EncodeDefault.Mode.NEVER) override val foreign: ForeignAmount? = null,
) : MoneyEvent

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
@OptIn(ExperimentalSerializationApi::class)
@Serializable
@SerialName("benefit_usage_logged")
data class BenefitUsageLogged(
    override val id: EventId,
    @SerialName("instrument_id") override val instrumentId: InstrumentId,
    @SerialName("occurred_at") override val occurredAt: Instant,
    override val source: EventSource,
    @SerialName("benefit_type") val benefitType: BenefitType,
    val count: Int,
    /** The benefit it was used on, by the series of its rule; null in what names a type alone. */
    @SerialName("rule_series") @EncodeDefault(EncodeDefault.Mode.NEVER) val ruleSeries: String? = null,
) : Event
