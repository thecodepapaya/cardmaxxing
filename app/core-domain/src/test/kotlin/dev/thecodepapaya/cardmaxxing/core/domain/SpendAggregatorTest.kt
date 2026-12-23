package dev.thecodepapaya.cardmaxxing.core.domain

import dev.thecodepapaya.cardmaxxing.core.domain.TestData.BANK
import dev.thecodepapaya.cardmaxxing.core.domain.TestData.CARD
import dev.thecodepapaya.cardmaxxing.core.domain.TestData.CARD2
import dev.thecodepapaya.cardmaxxing.core.domain.TestData.d
import dev.thecodepapaya.cardmaxxing.core.domain.TestData.emi
import dev.thecodepapaya.cardmaxxing.core.domain.TestData.fee
import dev.thecodepapaya.cardmaxxing.core.domain.TestData.instrument
import dev.thecodepapaya.cardmaxxing.core.domain.TestData.payment
import dev.thecodepapaya.cardmaxxing.core.domain.TestData.refund
import dev.thecodepapaya.cardmaxxing.core.domain.TestData.rupees
import dev.thecodepapaya.cardmaxxing.core.domain.TestData.spend
import dev.thecodepapaya.cardmaxxing.core.model.DateWindow
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentKind
import dev.thecodepapaya.cardmaxxing.core.model.Paise
import dev.thecodepapaya.cardmaxxing.core.model.Rail
import dev.thecodepapaya.cardmaxxing.core.model.catalog.PeriodType
import dev.thecodepapaya.cardmaxxing.core.ports.SpendFilter
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith

@ExtendWith(ResetTestIds::class)
class SpendAggregatorTest {
    private val agg = DefaultSpendAggregator()
    private val dec = DateWindow(d("2026-12-01"), d("2026-12-31"))

    @Test
    fun `refunds and reversals are netted, other events are never spend`() {
        val events = listOf(
            spend(CARD, "2026-12-02", rupees(1000), id = "s1"),
            spend(CARD, "2026-12-05", rupees(500), rail = Rail.UPI),
            refund(CARD, "2026-12-06", rupees(200)),
            refund(CARD, "2026-12-07", rupees(100), reversal = true, rail = Rail.UPI),
            payment(CARD, "2026-12-08", rupees(5000)),
            fee(CARD, "2026-12-09", rupees(500)),
            emi(CARD, "2026-12-10", rupees(1000), tenure = 6, original = "s1"),
        )
        assertEquals(rupees(1200), agg.netEligibleSpend(events, CARD, dec, SpendFilter.ALL, d("2026-12-31")))

        val s = agg.summarize(events, CARD, dec, d("2026-12-31"))
        assertEquals(rupees(1500), s.gross)
        assertEquals(rupees(300), s.refunds)
        assertEquals(rupees(1200), s.net)
        assertEquals(2, s.spendCount)
        assertEquals(mapOf(Rail.CARD to rupees(800), Rail.UPI to rupees(400)), s.byRail)
    }

    @Test
    fun `EMI conversion does not double count the purchase`() {
        val events = listOf(
            spend(CARD, "2026-12-02", rupees(30000), id = "phone"),
            emi(CARD, "2026-12-04", rupees(30000), tenure = 6, original = "phone"),
        )
        assertEquals(rupees(30000), agg.netEligibleSpend(events, CARD, dec, SpendFilter.ALL, d("2026-12-31")))
        assertEquals(1, agg.summarize(events, CARD, dec, d("2026-12-31")).spendCount)
    }

    @Test
    fun `net is floored at zero when refunds exceed spend in the window`() {
        val events = listOf(spend(CARD, "2026-11-30", rupees(900)), refund(CARD, "2026-12-01", rupees(900)))
        assertEquals(Paise.ZERO, agg.netEligibleSpend(events, CARD, dec, SpendFilter.ALL, d("2026-12-31")))
        val s = agg.summarize(events, CARD, dec, d("2026-12-31"))
        assertEquals(Paise.ZERO, s.net)
        assertEquals(rupees(900), s.refunds)
        assertEquals(mapOf(Rail.CARD to Paise.ZERO), s.byRail)
    }

    @Test
    fun `window bounds, as-of and India dates`() {
        val events = listOf(
            // 30 Nov 23:30 India time is 18:00 UTC; still November in India.
            spend(CARD, "2026-11-30", rupees(1), time = "23:30"),
            // 1 Dec 00:15 India time is still 30 Nov in UTC but December in India.
            spend(CARD, "2026-12-01", rupees(10), time = "00:15"),
            spend(CARD, "2026-12-31", rupees(100), time = "23:59"),
            spend(CARD, "2026-12-20", rupees(1000)),
        )
        assertEquals(rupees(1110), agg.netEligibleSpend(events, CARD, dec, SpendFilter.ALL, d("2026-12-31")))
        assertEquals(rupees(10), agg.netEligibleSpend(events, CARD, dec, SpendFilter.ALL, d("2026-12-19")))
    }

    @Test
    fun `other instruments are ignored`() {
        val events = listOf(spend(CARD, "2026-12-02", rupees(10)), spend(CARD2, "2026-12-02", rupees(20)))
        assertEquals(rupees(20), agg.netEligibleSpend(events, CARD2, dec, SpendFilter.ALL, d("2026-12-31")))
    }

    @Test
    fun `filter rules of catalog-schema 4_4`() {
        val events = listOf(
            spend(CARD, "2026-12-02", rupees(100), category = "fuel"),
            spend(CARD, "2026-12-02", rupees(200), category = "dining"),
            spend(CARD, "2026-12-02", rupees(400), category = null, merchantKey = "fake cafe"),
            spend(CARD, "2026-12-02", rupees(800), category = "dining", rail = Rail.UPI),
            refund(CARD, "2026-12-03", rupees(50), category = "dining"),
        )
        val asOf = d("2026-12-31")
        assertEquals(rupees(1350), agg.netEligibleSpend(events, CARD, dec, SpendFilter(excludedCategories = setOf("fuel")), asOf))
        assertEquals(rupees(950), agg.netEligibleSpend(events, CARD, dec, SpendFilter(eligibleCategories = setOf("dining")), asOf))
        assertEquals(rupees(150), agg.netEligibleSpend(events, CARD, dec, SpendFilter(eligibleCategories = setOf("dining"), upiSpendCounts = false), asOf))
        assertEquals(rupees(550), agg.netEligibleSpend(events, CARD, dec, SpendFilter(eligibleCategories = setOf("dining"), eligibleMerchants = setOf("fake cafe"), upiSpendCounts = false), asOf))
        // A null category is never excluded.
        assertEquals(rupees(400), agg.netEligibleSpend(events, CARD, dec, SpendFilter(excludedCategories = setOf("fuel", "dining")), asOf))
    }

    @Test
    fun `UPI on a RuPay credit card is card spend and reported once`() {
        val instruments = listOf(instrument(CARD), instrument(BANK, InstrumentKind.BANK_ACCOUNT, last4 = "9876"))
        val events = listOf(
            // The UPI app's SMS mentions the bank; the card issuer's SMS names the RuPay credit card. Same ref.
            spend(BANK, "2026-12-05", rupees(250), rail = Rail.UPI, upiRef = "600000000001", time = "10:00"),
            spend(CARD, "2026-12-05", rupees(250), rail = Rail.UPI, upiRef = "600000000001", time = "10:01"),
            spend(BANK, "2026-12-06", rupees(40), rail = Rail.UPI, upiRef = "600000000002"),
        )
        val report = SpendReporter().report(events, instruments, dec, d("2026-12-31"))
        assertEquals(listOf(CARD, BANK), report.perInstrument.map { it.instrumentId })
        assertEquals(rupees(250), report.perInstrument[0].net)
        assertEquals(mapOf(Rail.UPI to rupees(250)), report.perInstrument[0].byRail)
        assertEquals(rupees(40), report.perInstrument[1].net)
        assertEquals(rupees(290), report.net)
        assertEquals(mapOf(Rail.UPI to rupees(290)), report.byRail)
    }

    @Test
    fun `report per period uses each card's own statement cycle`() {
        val instruments = listOf(instrument(CARD), instrument(CARD2, last4 = "5678"))
        val events = listOf(
            spend(CARD, "2026-12-10", rupees(100)),
            spend(CARD, "2026-12-18", rupees(200)),
            spend(CARD2, "2026-12-10", rupees(400)),
            spend(CARD2, "2026-12-03", rupees(800)),
        )
        val r = SpendReporter().reportForPeriod(events, instruments, PeriodType.STATEMENT_CYCLE, d("2026-12-23"), mapOf(CARD to 15, CARD2 to 5))
        assertNull(r.window)
        assertEquals(DateWindow(d("2026-12-16"), d("2027-01-15")), r.perInstrument[0].window)
        assertEquals(rupees(200), r.perInstrument[0].net)
        assertEquals(DateWindow(d("2026-12-06"), d("2027-01-05")), r.perInstrument[1].window)
        assertEquals(rupees(400), r.perInstrument[1].net)

        val month = SpendReporter().reportForPeriod(events, instruments, PeriodType.CALENDAR_MONTH, d("2026-12-23"))
        assertEquals(dec, month.window)
        assertEquals(rupees(1500), month.net)
    }
}
