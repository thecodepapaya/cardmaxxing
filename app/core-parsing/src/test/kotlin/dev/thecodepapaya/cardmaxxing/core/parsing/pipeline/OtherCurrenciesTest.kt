package dev.thecodepapaya.cardmaxxing.core.parsing.pipeline

import dev.thecodepapaya.cardmaxxing.core.model.Event
import dev.thecodepapaya.cardmaxxing.core.model.EventType
import dev.thecodepapaya.cardmaxxing.core.model.FeeCharged
import dev.thecodepapaya.cardmaxxing.core.model.FeeKind
import dev.thecodepapaya.cardmaxxing.core.model.ForeignAmount
import dev.thecodepapaya.cardmaxxing.core.model.FundingSource
import dev.thecodepapaya.cardmaxxing.core.model.Instrument
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentId
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentKind
import dev.thecodepapaya.cardmaxxing.core.model.Paise
import dev.thecodepapaya.cardmaxxing.core.model.ParseStatus
import dev.thecodepapaya.cardmaxxing.core.model.ParserVersion
import dev.thecodepapaya.cardmaxxing.core.model.Rail
import dev.thecodepapaya.cardmaxxing.core.model.RawSms
import dev.thecodepapaya.cardmaxxing.core.model.RawSmsId
import dev.thecodepapaya.cardmaxxing.core.model.Refund
import dev.thecodepapaya.cardmaxxing.core.model.RupeeSource
import dev.thecodepapaya.cardmaxxing.core.model.Spend
import dev.thecodepapaya.cardmaxxing.core.model.StatementGenerated
import dev.thecodepapaya.cardmaxxing.core.model.isUnconverted
import dev.thecodepapaya.cardmaxxing.core.parsing.bundledWording
import dev.thecodepapaya.cardmaxxing.core.parsing.detect.KeywordEventDetector
import dev.thecodepapaya.cardmaxxing.core.parsing.detect.StructuralAdmissionGate
import dev.thecodepapaya.cardmaxxing.core.parsing.scrub.RuleScrubber
import dev.thecodepapaya.cardmaxxing.core.parsing.structural.RuleStructuralExtractor
import dev.thecodepapaya.cardmaxxing.core.parsing.template.LiteralExtractionGuard
import dev.thecodepapaya.cardmaxxing.core.ports.FieldExtraction
import dev.thecodepapaya.cardmaxxing.core.ports.GuardVerdict
import dev.thecodepapaya.cardmaxxing.core.ports.LlmExtraction
import dev.thecodepapaya.cardmaxxing.core.ports.LlmField
import dev.thecodepapaya.cardmaxxing.core.ports.MerchantNormaliser
import dev.thecodepapaya.cardmaxxing.core.ports.ParsedFields
import java.time.Instant
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** What a message in another currency becomes, from the admission gate to the event (phone-data-model.md 8.8). Invented banks and shops. */
class OtherCurrenciesTest {
    private val at = Instant.parse("2026-12-12T06:30:00Z")
    private val gate = StructuralAdmissionGate(bundledWording)
    private val detector = KeywordEventDetector(bundledWording)
    private val extractor = RuleStructuralExtractor(bundledWording)
    private val guard = LiteralExtractionGuard(bundledWording.lexicon)
    private val factory = DefaultEventFactory({ bundledWording }, { object : MerchantNormaliser {
        override fun key(merchant: String?): String? = merchant?.lowercase()?.trim()
        override fun category(merchantKey: String?, vpa: String?): String? = null
    } })
    private val card = Instrument(
        id = InstrumentId("card-1"), kind = InstrumentKind.CREDIT_CARD, issuerId = "sample", last4 = "1234", productId = null,
        nickname = null, discoveredAt = at, discoveredFrom = null, cardSince = null, statementDayOverride = null, archived = false,
    )

    private fun sms(body: String) = RawSms(RawSmsId("abc"), "AD-SMPLBK-S", "SMPLBK", at, body, ParseStatus.PENDING, null, null, null, null)

    private fun event(body: String, x: FieldExtraction): Event? = factory.build(sms(body), x, card, ParserVersion(8, 1)).singleOrNull()

    /** The event the rules alone make of [body]. */
    private fun byRules(body: String): Event? = extractor.extract(body, at, detector.detect("SMPLBK", body).type)?.let {
        event(body, (guard.check(body, at, it) as GuardVerdict.Accepted).extraction)
    }

    private fun admitted(body: String) = gate.admits(body)

    private fun unconverted(hundredths: Long, currency: String) = ForeignAmount(hundredths, currency)

    @Test
    fun `a spend told only in another currency is kept in that currency and adds no rupees`() {
        for ((body, foreign) in listOf(
            "USD 25.00 spent on your XYZ Bank Credit Card XX1234 at AMAZON.COM on 12-Dec-26" to unconverted(2500, "USD"),
            "Your card ending 1234 was used for EUR 14,50 at CAFE LUMEN on 12-Dec-26" to unconverted(1450, "EUR"),
            "You have spent $12.99 on your XYZ Bank Credit Card XX1234 at STREAMBOX on 12-Dec-26." to unconverted(1299, "USD"),
            "US$ 25 spent on your Credit Card XX1234 at AMAZON.COM on 12-Dec-26" to unconverted(2500, "USD"),
            "EUR 1.234,56 spent on your Credit Card XX1234 at HOTEL ALTMARKT on 12-Dec-26" to unconverted(123456, "EUR"),
            "AED 300.00 spent on Credit Card XX1234 at DUNE MART on 12-Dec-26. Avl limit: INR 1,45,000.00" to unconverted(30000, "AED"),
            "USD 25.00 spent on Credit Card XX1234 at AMAZON.COM. 1 USD = INR 84.18" to unconverted(2500, "USD"),
        )) {
            assertTrue(admitted(body), body)
            val e = byRules(body) as Spend
            assertEquals(foreign, e.foreign, body)
            assertEquals(Paise.ZERO, e.amount, body)
            assertTrue(e.isUnconverted && e.international, body)
            assertFalse(e.merchantRaw.isNullOrEmpty(), body)
        }
        val aed = byRules("AED 300.00 spent on Credit Card XX1234 at DUNE MART on 12-Dec-26. Avl limit: INR 1,45,000.00") as Spend
        assertEquals(Paise(14500000), aed.balanceAfter?.amount)
    }

    @Test
    fun `when the message states the rupees they are the amount and the foreign figure is kept`() {
        for ((body, want) in listOf(
            "INR 2,104.55 (USD 25.00) debited from your XYZ Bank Credit Card XX1234 at AMAZON.COM on 12-Dec-26" to (210455L to ForeignAmount(2500, "USD", RupeeSource.STATED)),
            "USD 25.00 (INR 2,104.55) spent on your Credit Card XX1234 at AMAZON.COM" to (210455L to ForeignAmount(2500, "USD", RupeeSource.STATED)),
            "Txn of GBP 9.99 on Credit Card XX1234 at BOOKNOOK converted to INR 1,065.20 on 12-Dec-26" to (106520L to ForeignAmount(999, "GBP", RupeeSource.STATED)),
            "GBP 9.99 spent on Credit Card XX1234 at BOOKNOOK. Equivalent INR 1,065.20." to (106520L to ForeignAmount(999, "GBP", RupeeSource.STATED)),
        )) {
            assertTrue(admitted(body), body)
            val e = byRules(body) as Spend
            assertEquals(want, e.amount.value to e.foreign, body)
            assertTrue(e.international)
        }
    }

    @Test
    fun `refunds, reversals and cash abroad`() {
        val refund = byRules("Refund of USD 25.00 credited to your XYZ Bank Credit Card XX1234 from AMAZON.COM on 14-Dec-26") as Refund
        assertEquals(unconverted(2500, "USD") to Paise.ZERO, refund.foreign to refund.amount)
        assertFalse(refund.isReversal)
        val reversal = byRules("Txn of USD 25.00 on your Credit Card XX1234 at AMAZON.COM has been reversed.") as Refund
        assertTrue(reversal.isReversal && reversal.isUnconverted)
        val cash = "USD 100.00 withdrawn using Debit Card XX9087 at CITY ATM on 12-Dec-26. Avl bal INR 40,000.00"
        val e = byRules(cash) as Spend
        assertEquals(Rail.ATM, e.rail)
        assertEquals(unconverted(10000, "USD"), e.foreign)
        assertEquals(Paise(4000000), e.balanceAfter?.amount)
    }

    @Test
    fun `an international spend in rupees is an ordinary spend that says so`() {
        val e = byRules("Rs 2,104.55 spent on Credit Card XX1234 at AMAZON.COM on 12-Dec-26. Intl txn.") as Spend
        assertEquals(Paise(210455), e.amount)
        assertNull(e.foreign)
        assertTrue(e.international)
        assertFalse((byRules("Rs 2,104.55 spent on Credit Card XX1234 at AMAZON.COM on 12-Dec-26.") as Spend).international)
    }

    @Test
    fun `a bill in rupees that includes them is unchanged`() {
        val body = "Statement for Credit Card XX1234 is generated. Total due: Rs 12,480.50. Min due: Rs 625. Due date 05-Jan-27. Includes intl txns."
        val e = byRules(body) as StatementGenerated
        assertEquals(Paise(1248050) to Paise(62500), e.totalDue to e.minimumDue)
    }

    @Test
    fun `a bill in another currency has no rupee total, only its day`() {
        val e = byRules("Your statement of the card ending with 1234 is ready. The total amount due is USD 500.00. Minimum due is USD 50.00. Due date is 05Jan27") as StatementGenerated
        assertEquals(listOf(null, null, "2027-01-05"), listOf(e.totalDue, e.minimumDue, e.dueDate?.toString()))
    }

    @Test
    fun `declined payments and forex card loads are no events, an unclear figure is not guessed`() {
        for (body in listOf(
            "Your transaction of USD 25.00 on Credit Card XX1234 at AMAZON.COM was declined due to insufficient limit.",
            "Your XYZ Multi-Currency Forex Card XX7788 has been loaded with USD 500.00 on 12-Dec-26",
        )) {
            assertFalse(admitted(body), body)
            assertFalse(detector.detect("SMPLBK", body).likelyEvent, body)
            assertNull(byRules(body), body)
        }
        for (body in listOf(
            "USD 500.00 spent on your Forex Card XX7788 at ACME STORE",
            "EUR 1.234 spent on Credit Card XX1234 at ACME STORE",
            "R$ 50 spent on Credit Card XX1234 at ACME STORE",
            "USD 25.00 spent on Credit Card XX1234 at ACME STORE and Rs 73.66 paid",
        )) assertNull(byRules(body), body)
        assertFalse(admitted("You spent $12.99 at STREAMBOX."), "no card or account is named")
    }

    // ------------------------------------------------------------------------------------- templates and the model

    private fun template(amount: Long, currency: String? = null, limit: Long? = null, type: EventType = EventType.SPEND, fee: String? = null) = FieldExtraction(
        "t1", 1, type, Rail.CARD.takeIf { type == EventType.SPEND }, FundingSource.CREDIT_CARD,
        ParsedFields(amount = Paise(amount), cardLast4 = "1234", currency = currency, availableLimit = limit?.let(::Paise), feeDescription = fee),
    )

    @Test
    fun `a template that forgets or captures the currency books no dollars as rupees`() {
        val body = "USD 25.00 spent on card XX1234. Avl limit USD 900.00"
        for (currency in listOf(null, "INR", "USD")) {
            val e = event(body, template(2500, currency, limit = 90000)) as Spend
            assertEquals(unconverted(2500, "USD") to Paise.ZERO, e.foreign to e.amount, "$currency")
            assertNull(e.balanceAfter, "a limit in dollars is not a rupee reading")
        }
        // The rupee rules read "14,50" as 1450; the message is read again by the rules of 8.8.
        assertEquals(unconverted(1450, "EUR"), (event("EUR 14,50 spent on card XX1234", template(145000, "EUR")) as Spend).foreign)
        assertNull(event("EUR 1.234 spent on card XX1234", template(123400, "EUR")))
        // A code outside the list, captured by a template beside its amount.
        assertEquals(unconverted(5000, "BRL"), (event("BRL 50.00 spent on card XX1234", template(5000, "BRL")) as Spend).foreign)
        assertNull(event("ABC 50.00 spent on card XX1234", template(5000, "ABC")))
        val both = event("USD 25.00 (INR 2,104.55) spent on card XX1234", template(2500, "USD")) as Spend
        assertEquals(Paise(210455) to RupeeSource.STATED, both.amount to both.foreign?.rupees)
    }

    @Test
    fun `no parser books an amount as rupees that the message puts in another currency, or in one it cannot name`() {
        for ((body, raw) in listOf(
            "Spent 25.00 US$ on card XX1234" to 2500L, "25.00 (USD) spent on card XX1234" to 2500L, "MXN 25.00 spent on card XX1234" to 2500L,
            "Dhs 25 spent on card XX1234. Avl Lmt INR 90,000" to 2500L, "Spent 25.00 dollars on card XX1234" to 2500L,
            "25.00 USD 2,104.55 INR spent on card XX1234" to 2500L, "2,104.55 INR 25.00 USD spent on card XX1234" to 2500L,
            "USD 25.00 spent on card XX1234. INR 25.00 markup charged" to 2500L,
        )) {
            assertEquals(0L, (event(body, template(raw)) as Spend?)?.amount?.value ?: 0L, body)
            assertEquals(0L, (byRules(body) as Spend?)?.amount?.value ?: 0L, body)
            val number = if ("25.00" in body) "25.00" else "25"
            assertEquals(GuardVerdict.Rejected("currency"), claims(body, "amount" to (number to "$raw")), body)
        }
        // The same digits in both currencies: a template that captures the currency says which one it stood on.
        val both = "USD 25.00 spent on card XX1234. INR 25.00 markup charged"
        assertEquals(unconverted(2500, "USD"), (event(both, template(2500, "USD")) as Spend).foreign)
    }

    @Test
    fun `a rupee figure that is no conversion is not taken for one`() {
        for (tail in listOf("Available approx INR 45,000", "You can still spend approx INR 45,000", "1 USD = INR 84.18", "Avl limit INR 45,000")) {
            val e = event("USD 1.00 spent on card XX1234 at ACME. $tail", template(100)) as Spend
            assertEquals(Paise.ZERO to unconverted(100, "USD"), e.amount to e.foreign, tail)
        }
    }

    @Test
    fun `a rupee payment stays one, whatever its shop is called`() {
        for (shop in listOf("CAD 24 STUDIO", "S$ MART", "$5 SHOP", "99 AED BAZAAR", "RM 2 MART")) {
            val e = event("Rs 500 spent on card XX1234 at $shop on 12-Dec-26", template(50000)) as Spend
            assertEquals(Paise(50000) to null, e.amount to e.foreign, shop)
            assertFalse(e.international, shop)
        }
    }

    @Test
    fun `fees for converting, in rupees and not`() {
        val body = "Forex markup fee of Rs 73.66 charged on your Credit Card XX1234 for international txn at AMAZON.COM"
        assertNull(byRules(body), "fees are left to a template or the model")
        val e = event(body, template(7366, type = EventType.FEE_CHARGED, fee = "Forex markup fee")) as FeeCharged
        assertEquals(Triple(Paise(7366), FeeKind.FOREX_MARKUP, null), Triple(e.amount, e.feeKind, e.foreign))
        val usd = event("Foreign currency fee of USD 1.10 charged on card XX1234", template(110, "USD", type = EventType.FEE_CHARGED, fee = "Foreign currency fee")) as FeeCharged
        assertTrue(usd.isUnconverted && usd.feeKind == FeeKind.FOREX_MARKUP)
    }

    private fun claims(body: String, vararg f: Pair<String, Pair<String, String>>): GuardVerdict = guard.check(
        body, at,
        LlmExtraction(EventType.SPEND, Rail.CARD, FundingSource.CREDIT_CARD, f.map { (n, v) -> LlmField(n, v.first, v.second) } + LlmField("card_last4", "1234", "1234")),
    )

    @Test
    fun `the model's currency counts only when it is literally at the amount`() {
        val body = "EUR 14,50 spent on card XX1234 at ACME. Offers in USD too"
        val ok = claims(body, "amount" to ("14,50" to "1450"), "currency" to ("EUR" to "EUR")) as GuardVerdict.Accepted
        assertEquals(Paise(1450) to "EUR", ok.extraction.fields.amount to ok.extraction.fields.currency)
        assertEquals(GuardVerdict.Rejected("currency"), claims(body, "amount" to ("14,50" to "1450"), "currency" to ("USD" to "USD")))
        assertEquals(GuardVerdict.Rejected("currency"), claims(body, "amount" to ("14,50" to "1450"), "currency" to ("GBP" to "GBP")))
        assertEquals(GuardVerdict.Rejected("currency"), claims(body, "amount" to ("14,50" to "145000")), "no currency claimed")
        assertEquals(GuardVerdict.Rejected("currency"), claims(body, "amount" to ("14,50" to "145000"), "currency" to ("EUR" to "INR")))
        assertEquals(GuardVerdict.Rejected("amount"), claims(body, "amount" to ("14,50" to "145000"), "currency" to ("EUR" to "EUR")))
        val symbol = claims("$12.99 spent on card XX1234", "amount" to ("12.99" to "1299"), "currency" to ("$" to "USD"))
        assertTrue(symbol is GuardVerdict.Accepted)
        assertEquals(GuardVerdict.Rejected("amount"), claims("EUR 1.234 spent on card XX1234", "amount" to ("1.234" to "123400"), "currency" to ("EUR" to "EUR")))
        assertTrue(claims("Rs 500 spent on card XX1234", "amount" to ("500" to "50000"), "currency" to ("Rs" to "INR")) is GuardVerdict.Accepted)
    }

    @Test
    fun `a foreign figure is scrubbed like a rupee one, whatever its mark`() {
        for ((body, want) in listOf(
            "US$ 25 spent on card XX1234" to "US$ {AMT} spent on card XX{CARD4}",
            "You spent $12.99 on card XX1234" to "You spent \${AMT} on card XX{CARD4}",
            "EUR 1.234,56 spent on card XX1234" to "EUR {AMT} spent on card XX{CARD4}",
            "EUR 14,50 spent on card XX1234" to "EUR {AMT} spent on card XX{CARD4}",
            "\u20AC9 spent on card XX1234" to "\u20AC{AMT} spent on card XX{CARD4}",
            "25 USD spent on card XX1234" to "{AMT} USD spent on card XX{CARD4}",
        )) assertEquals(want, RuleScrubber().scrub(body).scrubbedText)
    }
}
