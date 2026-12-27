package dev.thecodepapaya.cardmaxxing.core.parsing.pipeline

import dev.thecodepapaya.cardmaxxing.core.model.BalanceKind
import dev.thecodepapaya.cardmaxxing.core.model.BalanceReading
import dev.thecodepapaya.cardmaxxing.core.model.BalanceUpdate
import dev.thecodepapaya.cardmaxxing.core.model.BenefitType
import dev.thecodepapaya.cardmaxxing.core.model.EventId
import dev.thecodepapaya.cardmaxxing.core.model.EventSource
import dev.thecodepapaya.cardmaxxing.core.model.EventType
import dev.thecodepapaya.cardmaxxing.core.model.FeeCharged
import dev.thecodepapaya.cardmaxxing.core.model.FeeKind
import dev.thecodepapaya.cardmaxxing.core.model.FundingSource
import dev.thecodepapaya.cardmaxxing.core.model.Instrument
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentId
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentKind
import dev.thecodepapaya.cardmaxxing.core.model.LoungeVoucherIssued
import dev.thecodepapaya.cardmaxxing.core.model.Paise
import dev.thecodepapaya.cardmaxxing.core.model.ParseStatus
import dev.thecodepapaya.cardmaxxing.core.model.ParserVersion
import dev.thecodepapaya.cardmaxxing.core.model.PaymentReceived
import dev.thecodepapaya.cardmaxxing.core.model.Rail
import dev.thecodepapaya.cardmaxxing.core.model.RawSms
import dev.thecodepapaya.cardmaxxing.core.model.RawSmsId
import dev.thecodepapaya.cardmaxxing.core.model.Spend
import dev.thecodepapaya.cardmaxxing.core.parsing.bundledWording
import dev.thecodepapaya.cardmaxxing.core.ports.FieldExtraction
import dev.thecodepapaya.cardmaxxing.core.ports.MerchantNormaliser
import dev.thecodepapaya.cardmaxxing.core.ports.ParsedFields
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Synthetic data only. */
class DefaultEventFactoryTest {
    private val merchants = object : MerchantNormaliser {
        override fun key(merchant: String?): String? = merchant?.lowercase()?.trim()
        override fun category(merchantKey: String?, vpa: String?): String? = if (merchantKey == "blue kettle cafe") "dining" else null
    }
    private val factory = DefaultEventFactory({ bundledWording }) { merchants }
    private val received = Instant.parse("2026-12-15T06:30:00Z")
    private val version = ParserVersion(1, 42)
    private val card = Instrument(
        id = InstrumentId("card-1"), kind = InstrumentKind.CREDIT_CARD, issuerId = "sample", last4 = "4321", productId = null,
        nickname = null, discoveredAt = received, discoveredFrom = null, cardSince = null, statementDayOverride = null, archived = false,
    )

    private fun sms(body: String = "synthetic") =
        RawSms(RawSmsId("abc"), "AD-SMPLBK-S", "SMPLBK", received, body, ParseStatus.PENDING, null, null, null, null)

    private fun ext(type: EventType, fields: ParsedFields, rail: Rail? = Rail.CARD) =
        FieldExtraction("t1", 1, type, rail, FundingSource.CREDIT_CARD, fields)

    @Test
    fun `spend carries merchant key, category from the normaliser and the balance`() {
        val f = ParsedFields(
            amount = Paise(150075), cardLast4 = "4321", merchant = "Blue Kettle Cafe", currency = "INR",
            txnDate = LocalDate.of(2026, 12, 14), txnTime = LocalTime.of(9, 5, 7), availableLimit = Paise(2500000),
        )
        val e = factory.build(sms(), ext(EventType.SPEND, f), card, version).single() as Spend
        assertEquals(EventId("sms:abc:0"), e.id)
        assertEquals("blue kettle cafe", e.merchantKey)
        assertEquals("dining", e.category)
        assertEquals(Instant.parse("2026-12-14T03:35:07Z"), e.occurredAt)
        assertEquals(BalanceReading(BalanceKind.AVAILABLE_CREDIT_LIMIT, Paise(2500000)), e.balanceAfter)
    }

    @Test
    fun `a spend and a payment received keep the reference the message prints, of either kind`() {
        fun fields(upi: String?, txn: String?) = ParsedFields(amount = Paise(100), upiRef = upi, txnRef = txn)
        fun spend(f: ParsedFields) = factory.build(sms(), ext(EventType.SPEND, f), card, version).single() as Spend
        fun payment(f: ParsedFields) = factory.build(sms(), ext(EventType.PAYMENT_RECEIVED, f), card, version).single() as PaymentReceived
        assertEquals("700000000001", spend(fields("700000000001", null)).reference)
        assertEquals("ZZTB0000012", spend(fields(null, "ZZTB0000012")).reference)
        assertEquals(null, spend(fields(null, "ZZTB0000012")).upiRef)
        assertEquals("700000000001", payment(fields("700000000001", null)).reference)
        assertEquals("ZZTB0000012", payment(fields(null, "ZZTB0000012")).reference)

        fun printed(body: String) = (factory.build(sms(body), ext(EventType.PAYMENT_RECEIVED, fields(null, null)), card, version).single() as PaymentReceived).reference
        assertEquals("700000000001", printed("Rs.1.00 credited from VPA test@example (UPI 700000000001)"))
        assertEquals(null, printed("Rs.1.00 credited. Not you? SMS BLOCK UPI to 7000000000"))
        assertEquals(null, printed("Rs.1.00 credited, UPI 700000000001, UPI 700000000002"))
        assertEquals(null, printed("Rs.1.00 credited. Not you? BLOCK UPI 919800000001"), "the bank's phone number is in all its messages")
        assertEquals(null, printed("Rs.1.00 credited by UPI/700000000001@okzz"), "an address, not a payment's number")
    }

    @Test
    fun `only on a wallet a credit has a last day and can be the provider's gift`() {
        val wallet = card.copy(id = InstrumentId("wallet:harbour-pay"), kind = InstrumentKind.WALLET, issuerId = "harbour-pay", last4 = "", providerName = "Harbour Pay")
        val f = ParsedFields(amount = Paise(5000), validUntil = LocalDate.of(2027, 1, 3))
        fun credit(body: String, on: Instrument, given: Boolean) = factory.build(sms(body), ext(EventType.PAYMENT_RECEIVED, f).copy(promotional = given), on, version).single() as PaymentReceived
        val gift = credit("Rs 50 Cashback added to your Harbour Pay wallet, valid till 03-Jan-27", wallet, given = true)
        assertEquals(LocalDate.of(2027, 1, 3), gift.expiresOn)
        assertTrue(gift.promotional)
        assertEquals(false, credit("Rs 50 added to your Harbour Pay wallet from a gift card. Get Rs 5 cashback on the next order", wallet, given = false).promotional)
        val onCard = credit("Payment of Rs 50 received. Cashback awaits, valid till 03-Jan-27", card, given = true)
        assertEquals(null, onCard.expiresOn)
        assertEquals(false, onCard.promotional)
    }

    private fun spentOn(date: LocalDate?, time: LocalTime? = null) =
        factory.build(sms(), ext(EventType.SPEND, ParsedFields(amount = Paise(1), txnDate = date, txnTime = time)), card, version).single()

    @Test
    fun `a date without a time is the end of that day, and nothing is later than the message`() {
        // The message arrived on 15 December at noon, India time.
        assertEquals(Instant.parse("2026-12-14T18:29:59Z"), spentOn(LocalDate.of(2026, 12, 14)).occurredAt)
        assertEquals(received, spentOn(LocalDate.of(2026, 12, 15)).occurredAt)
        assertEquals(received, spentOn(null).occurredAt)
        assertEquals(received, spentOn(LocalDate.of(2051, 3, 14)).occurredAt)
        assertEquals(received, spentOn(LocalDate.of(2026, 12, 15), LocalTime.of(12, 1)).occurredAt)
        assertEquals(Instant.parse("2026-12-15T06:29:00Z"), spentOn(LocalDate.of(2026, 12, 15), LocalTime.of(11, 59)).occurredAt)
    }

    @Test
    fun `an event carries the arrival of its message and the hash of its text, and a rebuild gives the same event`() {
        assertEquals(spentOn(LocalDate.of(2026, 12, 14)), spentOn(LocalDate.of(2026, 12, 14)))
        assertEquals(EventSource.Sms(RawSmsId("abc"), version, received, sms().body.hashCode()), spentOn(LocalDate.of(2026, 12, 14)).source)
    }

    @Test
    fun `no event is dated after its message, and a dated balance is the end of its day`() {
        fun at(type: EventType, date: LocalDate) =
            factory.build(sms(), ext(type, ParsedFields(amount = Paise(1), availableBalance = Paise(1), txnDate = date), rail = null), card, version).single().occurredAt
        val today = received.atZone(java.time.ZoneId.of("Asia/Kolkata")).toLocalDate()
        assertEquals(received, at(EventType.SPEND, LocalDate.of(2050, 1, 1)))
        assertEquals(received, at(EventType.SPEND, today.plusDays(1)))
        assertEquals(received, at(EventType.BALANCE_UPDATE, today))
        assertEquals(today.minusDays(1).atTime(23, 59, 59).atOffset(java.time.ZoneOffset.ofHoursMinutes(5, 30)).toInstant(), at(EventType.BALANCE_UPDATE, today.minusDays(1)))
    }

    @Test
    fun `a claimed currency that the message does not have gives no event`() {
        assertTrue(factory.build(sms(), ext(EventType.SPEND, ParsedFields(amount = Paise(1000), currency = "USD")), card, version).isEmpty())
    }

    @Test
    fun `balance update, fee and lounge voucher`() {
        val b = factory.build(sms(), ext(EventType.BALANCE_UPDATE, ParsedFields(totalOutstanding = Paise(500)), rail = null), card, version)
        assertEquals(BalanceReading(BalanceKind.OUTSTANDING, Paise(500)), (b.single() as BalanceUpdate).reading)
        val fee = factory.build(sms(), ext(EventType.FEE_CHARGED, ParsedFields(amount = Paise(50000), feeDescription = "Annual Fee"), rail = null), card, version)
        assertEquals(FeeKind.ANNUAL, (fee.single() as FeeCharged).feeKind)
        val v = factory.build(
            sms("Your international lounge voucher is ready"),
            ext(EventType.LOUNGE_VOUCHER_ISSUED, ParsedFields(voucherCount = 2), rail = null), card, version,
        ).single() as LoungeVoucherIssued
        assertEquals(BenefitType.INTERNATIONAL_AIRPORT_LOUNGE, v.benefitType)
        assertEquals(2, v.count)
    }
}
