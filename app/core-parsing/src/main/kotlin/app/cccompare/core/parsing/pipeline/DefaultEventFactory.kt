package app.cccompare.core.parsing.pipeline

import app.cccompare.core.model.BalanceKind
import app.cccompare.core.model.BalanceReading
import app.cccompare.core.model.BalanceUpdate
import app.cccompare.core.model.BenefitType
import app.cccompare.core.model.DueReminder
import app.cccompare.core.model.EmiConversion
import app.cccompare.core.model.Event
import app.cccompare.core.model.EventId
import app.cccompare.core.model.EventSource
import app.cccompare.core.model.EventType
import app.cccompare.core.model.FeeCharged
import app.cccompare.core.model.FeeKind
import app.cccompare.core.model.Instrument
import app.cccompare.core.model.LoungeVoucherIssued
import app.cccompare.core.model.ParserVersion
import app.cccompare.core.model.PaymentReceived
import app.cccompare.core.model.Rail
import app.cccompare.core.model.RawSms
import app.cccompare.core.model.Refund
import app.cccompare.core.model.RewardPointsCredited
import app.cccompare.core.model.Spend
import app.cccompare.core.model.StatementGenerated
import app.cccompare.core.model.TermsChange
import app.cccompare.core.model.serialization.INDIA
import app.cccompare.core.ports.EventFactory
import app.cccompare.core.ports.FieldExtraction
import app.cccompare.core.ports.MerchantNormaliser
import app.cccompare.core.ports.ParsedFields
import java.time.Instant
import java.time.LocalTime
import java.time.ZonedDateTime

/**
 * The phone's [EventFactory] (phone-data-model.md sections 4 and 8). Deterministic: one SMS gives at most one event,
 * with id `sms:<rawSmsId>:0`, so a rebuild reproduces the same ids.
 *
 * - occurredAt: txn_date + txn_time in India time when both are present, txn_date at 12:00 India time when only the
 *   date is, else the SMS's receivedAt.
 * - Merchant key and spend category come from [merchants] (core-merchant's categoriser in the app), so spend
 *   aggregation and benefit exclusions all see the same category.
 * - A non-INR currency yields no event (an INR ledger cannot use it).
 * - `voucher_code` is never copied out of the SMS.
 *
 * [merchants] is read on every call, so the app can swap in a normaliser for a newly installed catalog.
 */
class DefaultEventFactory(private val merchants: () -> MerchantNormaliser) : EventFactory {

    constructor(merchants: MerchantNormaliser) : this({ merchants })

    override fun build(sms: RawSms, extraction: FieldExtraction, instrument: Instrument, parserVersion: ParserVersion): List<Event> {
        val f = extraction.fields
        if (f.currency != null && f.currency != "INR") return emptyList()
        val id = EventId("sms:${sms.id.value}:0")
        val source = EventSource.Sms(sms.id, parserVersion)
        val at = occurredAt(f, sms.receivedAt)
        val iid = instrument.id
        val rail = extraction.rail ?: Rail.OTHER
        val event: Event? = when (extraction.eventType) {
            EventType.SPEND -> f.amount?.let { amount ->
                val (key, category) = merchant(f)
                Spend(id, iid, at, source, amount, rail, f.merchant, key, category, f.upiRef, balanceReading(f))
            }
            EventType.REFUND -> f.amount?.let { amount ->
                val (key, category) = merchant(f)
                Refund(
                    id, iid, at, source, amount, rail, f.merchant, key, category, f.upiRef,
                    originalEventId = null,
                    isReversal = sms.body.contains("revers", ignoreCase = true),
                    balanceAfter = balanceReading(f),
                )
            }
            EventType.PAYMENT_RECEIVED -> f.amount?.let { PaymentReceived(id, iid, at, source, it, rail, balanceReading(f)) }
            EventType.STATEMENT_GENERATED -> StatementGenerated(id, iid, at, source, f.statementDate, f.totalDue, f.minimumDue, f.dueDate)
            EventType.DUE_REMINDER -> DueReminder(id, iid, at, source, f.dueDate, f.totalDue, f.minimumDue)
            EventType.BALANCE_UPDATE -> balanceReading(f)?.let { BalanceUpdate(id, iid, at, source, it) }
            EventType.FEE_CHARGED -> f.amount?.let { FeeCharged(id, iid, at, source, it, feeKind(f.feeDescription)) }
            EventType.EMI_CONVERSION -> f.amount?.let {
                EmiConversion(id, iid, at, source, it, f.emiTenureMonths?.toInt(), originalEventId = null)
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
        private val NOON: LocalTime = LocalTime.NOON

        fun occurredAt(f: ParsedFields, receivedAt: Instant): Instant {
            val date = f.txnDate ?: return receivedAt
            return ZonedDateTime.of(date, f.txnTime ?: NOON, INDIA).toInstant()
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
                "markup" in d || "cross currency" in d -> FeeKind.FOREX_MARKUP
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
