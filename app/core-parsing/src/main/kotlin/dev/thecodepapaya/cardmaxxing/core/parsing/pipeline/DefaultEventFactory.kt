package dev.thecodepapaya.cardmaxxing.core.parsing.pipeline

import dev.thecodepapaya.cardmaxxing.core.model.BalanceKind
import dev.thecodepapaya.cardmaxxing.core.model.BalanceReading
import dev.thecodepapaya.cardmaxxing.core.model.BalanceUpdate
import dev.thecodepapaya.cardmaxxing.core.model.BenefitType
import dev.thecodepapaya.cardmaxxing.core.model.DueReminder
import dev.thecodepapaya.cardmaxxing.core.model.EmiConversion
import dev.thecodepapaya.cardmaxxing.core.model.Event
import dev.thecodepapaya.cardmaxxing.core.model.EventId
import dev.thecodepapaya.cardmaxxing.core.model.EventSource
import dev.thecodepapaya.cardmaxxing.core.model.EventType
import dev.thecodepapaya.cardmaxxing.core.model.FeeCharged
import dev.thecodepapaya.cardmaxxing.core.model.FeeKind
import dev.thecodepapaya.cardmaxxing.core.model.ForeignAmount
import dev.thecodepapaya.cardmaxxing.core.model.Instrument
import dev.thecodepapaya.cardmaxxing.core.model.LoungeVoucherIssued
import dev.thecodepapaya.cardmaxxing.core.model.Paise
import dev.thecodepapaya.cardmaxxing.core.model.ParserVersion
import dev.thecodepapaya.cardmaxxing.core.model.PaymentReceived
import dev.thecodepapaya.cardmaxxing.core.model.Rail
import dev.thecodepapaya.cardmaxxing.core.model.RawSms
import dev.thecodepapaya.cardmaxxing.core.model.Refund
import dev.thecodepapaya.cardmaxxing.core.model.RewardPointsCredited
import dev.thecodepapaya.cardmaxxing.core.model.Spend
import dev.thecodepapaya.cardmaxxing.core.model.StatementGenerated
import dev.thecodepapaya.cardmaxxing.core.model.TermsChange
import dev.thecodepapaya.cardmaxxing.core.model.serialization.INDIA
import dev.thecodepapaya.cardmaxxing.core.parsing.detect.Lexicon
import dev.thecodepapaya.cardmaxxing.core.parsing.detect.StatedMoney
import dev.thecodepapaya.cardmaxxing.core.parsing.template.Normalization
import dev.thecodepapaya.cardmaxxing.core.ports.EventFactory
import dev.thecodepapaya.cardmaxxing.core.ports.FieldExtraction
import dev.thecodepapaya.cardmaxxing.core.ports.MerchantNormaliser
import dev.thecodepapaya.cardmaxxing.core.ports.ParsedFields
import java.time.Instant
import java.time.LocalTime
import java.time.ZonedDateTime

/**
 * The phone's [EventFactory] (phone-data-model.md sections 4 and 8). Deterministic: one SMS gives at most one event,
 * with id `sms:<rawSmsId>:0`, so a rebuild reproduces the same ids.
 *
 * - occurredAt: txn_date + txn_time in India time, the end of txn_date when there is no time, and never later than the SMS's
 *   receivedAt, which it is when there is no date.
 * - Merchant key and spend category come from [merchants] (core-merchant's categoriser in the app), so spend
 *   aggregation and benefit exclusions all see the same category.
 * - The currency of an amount is read from the message at that amount, for every parser ([StatedMoney.amount], 8.8): an event's
 *   `amount` is rupees or zero, and an amount in another currency is in `foreign`. No rate is applied here.
 * - Balances and dues that stand only in another currency are left out; an EMI in one yields no event.
 * - `reference` is the parsed `upi_ref`, else `txn_ref`, else the 12 digits the message prints right after "UPI", if they are one number.
 * - On a wallet, a payment received keeps `valid_until` as the last day to spend it, and the words "cashback", "promotional" or
 *   "reward" say that the provider gave it (P95).
 * - `voucher_code` is never copied out of the SMS.
 *
 * [merchants] is read on every call, so the app can swap in a normaliser for a newly installed catalog.
 */
class DefaultEventFactory(private val merchants: () -> MerchantNormaliser) : EventFactory {

    constructor(merchants: MerchantNormaliser) : this({ merchants })

    override fun build(sms: RawSms, extraction: FieldExtraction, instrument: Instrument, parserVersion: ParserVersion): List<Event> {
        val f = extraction.fields
        val text = Lexicon.fold(Normalization.canonicalText(sms.body))
        val figures = Lexicon.figures(text)
        val money = f.amount?.let { StatedMoney.amount(text, figures, it.value, f.currency) ?: return emptyList() }
        val foreign = money?.foreign
        val international = foreign != null || StatedMoney.saysInternational(text)
        fun rupees(p: Paise?): Paise? = p?.takeIf { StatedMoney.inRupees(text, figures, it.value) }
        val balance = balanceReading(f)?.takeIf { rupees(it.amount) != null }
        val id = EventId("sms:${sms.id.value}:0")
        val source = EventSource.Sms(sms.id, parserVersion, sms.receivedAt, sms.body.hashCode())
        val at = occurredAt(f, sms.receivedAt)
        val iid = instrument.id
        val rail = extraction.rail ?: Rail.OTHER
        val reference = f.upiRef ?: f.txnRef ?: upiNumber(sms.body)
        val event: Event? = when (extraction.eventType) {
            EventType.SPEND -> money?.let {
                val (key, category) = merchant(f)
                Spend(id, iid, at, source, it.rupees, rail, f.merchant, key, category, f.upiRef, balance, foreign, international, reference)
            }
            EventType.REFUND -> money?.let {
                val (key, category) = merchant(f)
                Refund(
                    id, iid, at, source, it.rupees, rail, f.merchant, key, category, f.upiRef,
                    originalEventId = null,
                    isReversal = sms.body.contains("revers", ignoreCase = true),
                    balanceAfter = balance,
                    foreign = foreign,
                    international = international,
                )
            }
            EventType.PAYMENT_RECEIVED -> money?.let {
                PaymentReceived(
                    id, iid, at, source, it.rupees, rail, balance, foreign, reference = reference,
                    expiresOn = f.validUntil.takeIf { instrument.isWallet },
                    promotional = instrument.isWallet && GIVEN.containsMatchIn(text),
                )
            }
            EventType.STATEMENT_GENERATED -> StatementGenerated(id, iid, at, source, f.statementDate, rupees(f.totalDue), rupees(f.minimumDue), f.dueDate)
            EventType.DUE_REMINDER -> DueReminder(id, iid, at, source, f.dueDate, rupees(f.totalDue), rupees(f.minimumDue))
            EventType.BALANCE_UPDATE -> balance?.let { BalanceUpdate(id, iid, at, source, it) }
            EventType.FEE_CHARGED -> money?.let { FeeCharged(id, iid, at, source, it.rupees, feeKind(f.feeDescription), foreign) }
            EventType.EMI_CONVERSION -> money?.takeIf { foreign == null || foreign.rupees != null }?.let {
                EmiConversion(id, iid, at, source, it.rupees, f.emiTenureMonths?.toInt(), originalEventId = null)
            }
            EventType.REWARD_POINTS_CREDITED -> f.points?.let { RewardPointsCredited(id, iid, at, source, it, f.pointsBalance) }
            EventType.LOUNGE_VOUCHER_ISSUED ->
                LoungeVoucherIssued(id, iid, at, source, loungeType(sms.body), (f.voucherCount ?: 1L).toInt())
            EventType.TERMS_CHANGE -> TermsChange(id, iid, at, source, f.effectiveDate)
        }
        return listOfNotNull(event)
    }

    private fun merchant(f: ParsedFields): Pair<String?, String?> {
        val n = merchants()
        val key = n.key(f.merchant)
        return key to n.category(key, f.vpa)
    }

    companion object {
        /**
         * "(UPI 700000000001)": the payment's number, with no word such as "ref" before it. Never a mobile number with its 91
         * ("BLOCK UPI 919800000001") or an address ("UPI/919800000001@bank"): those are the same in message after message.
         */
        private val UPI_NUMBER = Regex("""\bUPI[\s:/-]*(?!91[6-9])(\d{12})(?![\d@])""", RegexOption.IGNORE_CASE)

        private fun upiNumber(body: String): String? = UPI_NUMBER.findAll(body).map { it.groupValues[1] }.distinct().singleOrNull()

        /** What a provider calls money it gives. Not "gift": a gift card is money somebody paid. */
        private val GIVEN = Regex("""\b(?:cash ?back|promotional|promo|reward)\b""", RegexOption.IGNORE_CASE)

        private val END_OF_DAY: LocalTime = LocalTime.of(23, 59, 59)

        fun occurredAt(f: ParsedFields, receivedAt: Instant): Instant {
            val date = f.txnDate ?: return receivedAt
            return minOf(ZonedDateTime.of(date, f.txnTime ?: END_OF_DAY, INDIA).toInstant(), receivedAt)
        }

        /** available_balance, available_limit, total_outstanding: the first present, in that order. */
        fun balanceReading(f: ParsedFields): BalanceReading? = when {
            f.availableBalance != null -> BalanceReading(BalanceKind.AVAILABLE_BALANCE, f.availableBalance!!)
            f.availableLimit != null -> BalanceReading(BalanceKind.AVAILABLE_CREDIT_LIMIT, f.availableLimit!!)
            f.totalOutstanding != null -> BalanceReading(BalanceKind.OUTSTANDING, f.totalOutstanding!!)
            else -> null
        }

        fun feeKind(description: String?): FeeKind {
            val d = description?.lowercase() ?: return FeeKind.OTHER
            return when {
                "annual" in d || "renewal" in d -> FeeKind.ANNUAL
                "joining" in d -> FeeKind.JOINING
                "late" in d -> FeeKind.LATE_PAYMENT
                "interest" in d || "finance charge" in d -> FeeKind.INTEREST
                "markup" in d || "cross currency" in d || "forex" in d || "foreign currency" in d -> FeeKind.FOREX_MARKUP
                "gst" in d || "tax" in d -> FeeKind.TAX
                else -> FeeKind.OTHER
            }
        }

        fun loungeType(body: String): BenefitType = when {
            body.contains("international", ignoreCase = true) -> BenefitType.INTERNATIONAL_AIRPORT_LOUNGE
            body.contains("rail", ignoreCase = true) -> BenefitType.RAILWAY_LOUNGE
            else -> BenefitType.DOMESTIC_AIRPORT_LOUNGE
        }
    }
}
