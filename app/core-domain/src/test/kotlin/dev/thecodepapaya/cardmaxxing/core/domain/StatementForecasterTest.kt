package dev.thecodepapaya.cardmaxxing.core.domain

import dev.thecodepapaya.cardmaxxing.core.domain.TestData.BANK
import dev.thecodepapaya.cardmaxxing.core.domain.TestData.CARD
import dev.thecodepapaya.cardmaxxing.core.domain.TestData.d
import dev.thecodepapaya.cardmaxxing.core.domain.TestData.emi
import dev.thecodepapaya.cardmaxxing.core.domain.TestData.fee
import dev.thecodepapaya.cardmaxxing.core.domain.TestData.instrument
import dev.thecodepapaya.cardmaxxing.core.domain.TestData.issuer
import dev.thecodepapaya.cardmaxxing.core.domain.TestData.payment
import dev.thecodepapaya.cardmaxxing.core.domain.TestData.refund
import dev.thecodepapaya.cardmaxxing.core.domain.TestData.rupees
import dev.thecodepapaya.cardmaxxing.core.domain.TestData.spend
import dev.thecodepapaya.cardmaxxing.core.domain.TestData.statement
import dev.thecodepapaya.cardmaxxing.core.model.DateWindow
import dev.thecodepapaya.cardmaxxing.core.model.FeeKind
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentKind
import dev.thecodepapaya.cardmaxxing.core.model.Paise
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith

@ExtendWith(ResetTestIds::class)
class StatementForecasterTest {
    private val estimator = DefaultBillingCycleEstimator()

    @Test
    fun `unbilled spend and predicted statement after a part payment`() {
        val card = instrument(CARD)
        val events = listOf(
            spend(CARD, "2026-12-10", rupees(1000)),
            statement(CARD, "2026-12-15", statementDate = "2026-12-15", due = "2027-01-04", total = rupees(10000), minimum = rupees(500)),
            spend(CARD, "2026-12-17", rupees(2000)),
            refund(CARD, "2026-12-18", rupees(500)),
            fee(CARD, "2026-12-19", rupees(100), FeeKind.LATE_PAYMENT),
            payment(CARD, "2026-12-20", rupees(4000)),
            spend(CARD, "2026-12-20", rupees(12000), id = "tv"),
            emi(CARD, "2026-12-21", rupees(12000), tenure = 6, original = "tv"),
            spend(CARD, "2026-12-24", rupees(99999)), // after today
        )
        val today = d("2026-12-23")
        val f = StatementForecaster.forecast(card, events, estimator.estimate(card, events, null, today), today)!!
        assertEquals(DateWindow(d("2026-12-16"), d("2027-01-15")), f.cycle)
        assertEquals(d("2027-01-15"), f.statementDate)
        assertEquals(d("2027-02-04"), f.dueDate)
        assertEquals(DateWindow(d("2026-12-16"), today), f.unbilledWindow)
        assertEquals(rupees(13500), f.unbilledSpend)
        assertEquals(rupees(100), f.unbilledActivity.fees)
        assertEquals(rupees(-12000 + 2000), f.unbilledActivity.emiAdjustment)
        assertEquals(rupees(6000), f.carriedOver)
        assertTrue(f.hasBaseline)
        assertEquals(rupees(6000 + 2000 - 500 + 100 + 12000 - 10000), f.predictedAmount)
    }

    @Test
    fun `on statement day after the SMS the forecast moves to the next cycle`() {
        val card = instrument(CARD)
        val events = listOf(
            statement(CARD, "2026-11-15", total = rupees(1)),
            spend(CARD, "2027-01-14", rupees(700)),
            statement(CARD, "2027-01-15", total = rupees(4200)),
        )
        val today = d("2027-01-15")
        val f = StatementForecaster.forecast(card, events, estimator.estimate(card, events, issuer(20), today), today)!!
        assertEquals(DateWindow(d("2027-01-16"), d("2027-02-15")), f.cycle)
        assertNull(f.unbilledWindow)
        assertEquals(Paise.ZERO, f.unbilledSpend)
        assertEquals(rupees(4200), f.predictedAmount)
        assertEquals(d("2027-03-07"), f.dueDate)
    }

    @Test
    fun `a missed statement carries the activity between it and this cycle`() {
        val card = instrument(CARD, override = 15)
        val events = listOf(
            statement(CARD, "2026-10-15", total = rupees(5000)),
            payment(CARD, "2026-10-30", rupees(5000)),
            spend(CARD, "2026-11-01", rupees(3000)),
            spend(CARD, "2026-12-20", rupees(1000)),
        )
        val today = d("2026-12-23")
        val f = StatementForecaster.forecast(card, events, estimator.estimate(card, events, null, today), today)!!
        assertEquals(rupees(3000), f.carriedOver)
        assertEquals(rupees(1000), f.unbilledSpend)
        assertEquals(rupees(4000), f.predictedAmount)
    }

    @Test
    fun `an overpayment is a credit that reduces the next bill`() {
        val card = instrument(CARD, override = 15)
        val events = listOf(
            statement(CARD, "2026-12-15", total = rupees(1000)),
            payment(CARD, "2026-12-16", rupees(1500)),
            spend(CARD, "2026-12-17", rupees(200)),
        )
        val today = d("2026-12-23")
        val f = StatementForecaster.forecast(card, events, estimator.estimate(card, events, null, today), today)!!
        assertEquals(rupees(-500), f.carriedOver)
        assertEquals(Paise.ZERO, f.predictedAmount)
    }

    @Test
    fun `without a statement baseline only unbilled activity is predicted`() {
        val card = instrument(CARD, override = 15)
        val events = listOf(spend(CARD, "2026-12-10", rupees(50)), spend(CARD, "2026-12-20", rupees(300)), payment(CARD, "2026-12-21", rupees(900)))
        val today = d("2026-12-23")
        val f = StatementForecaster.forecast(card, events, estimator.estimate(card, events, null, today), today)!!
        assertFalse(f.hasBaseline)
        assertNull(f.dueDate)
        assertEquals(rupees(300), f.predictedAmount)
    }

    @Test
    fun `EMI conversion of an unseen purchase adds only the instalment`() {
        val card = instrument(CARD, override = 15)
        val events = listOf(emi(CARD, "2026-12-20", rupees(6001), tenure = 6, original = null))
        val today = d("2026-12-23")
        val f = StatementForecaster.forecast(card, events, estimator.estimate(card, events, null, today), today)!!
        assertEquals(Paise(100_017), f.unbilledActivity.emiAdjustment) // ceil(600100 / 6)
    }

    @Test
    fun `leap-year cycle with statement day 31`() {
        val card = instrument(CARD, override = 31)
        val events = listOf(statement(CARD, "2024-01-31", total = rupees(100)), spend(CARD, "2024-02-29", rupees(10)))
        val today = d("2024-02-29")
        val f = StatementForecaster.forecast(card, events, estimator.estimate(card, events, null, today), today)!!
        assertEquals(DateWindow(d("2024-02-01"), d("2024-02-29")), f.cycle)
        assertEquals(rupees(110), f.predictedAmount)
    }

    @Test
    fun `a late statement SMS with no stated date does not lose spend made before it arrived`() {
        // Statement day 15; the SMS for the 15 Mar statement arrives on 17 Mar and states no date.
        val card = instrument(CARD, override = 15)
        val events = listOf(
            statement(CARD, "2027-02-15", total = rupees(1000)),
            payment(CARD, "2027-03-01", rupees(1000)),
            spend(CARD, "2027-03-10", rupees(3000)), // on the 15 Mar statement
            spend(CARD, "2027-03-16", rupees(400)), // after the statement was generated, before its SMS
            payment(CARD, "2027-03-16", rupees(3000)), // pays the 15 Mar bill
            statement(CARD, "2027-03-17", total = rupees(3000)),
            spend(CARD, "2027-03-18", rupees(600)),
        )
        val today = d("2027-03-20")
        val f = StatementForecaster.forecast(card, events, estimator.estimate(card, events, null, today), today)!!
        assertEquals(d("2027-03-15"), f.lastStatement!!.statementDate)
        assertFalse(f.lastStatement!!.dateStated)
        assertEquals(DateWindow(d("2027-03-16"), d("2027-04-15")), f.cycle)
        assertEquals(DateWindow(d("2027-03-16"), today), f.unbilledWindow)
        assertEquals(rupees(1000), f.unbilledSpend)
        assertEquals(Paise.ZERO, f.carriedOver)
        assertEquals(rupees(1000), f.predictedAmount)
    }

    @Test
    fun `an unstated statement too late to match the statement day still starts unbilled at the cycle start`() {
        // Statement day 15, SMS arrives on the 18th (beyond the drift tolerance, so it keeps its arrival date).
        val card = instrument(CARD, override = 15)
        val events = listOf(
            spend(CARD, "2027-03-16", rupees(400)),
            statement(CARD, "2027-03-18", total = rupees(0)),
            spend(CARD, "2027-03-19", rupees(600)),
        )
        val today = d("2027-03-20")
        val f = StatementForecaster.forecast(card, events, estimator.estimate(card, events, null, today), today)!!
        assertEquals(d("2027-03-18"), f.lastStatement!!.statementDate)
        assertEquals(DateWindow(d("2027-03-16"), today), f.unbilledWindow)
        assertEquals(rupees(1000), f.unbilledSpend)
    }

    @Test
    fun `a stated statement date is the unbilled cut-off even when the SMS came later`() {
        val card = instrument(CARD, override = 15)
        val events = listOf(
            spend(CARD, "2027-03-16", rupees(400)),
            statement(CARD, "2027-03-17", statementDate = "2027-03-15", total = rupees(0)),
        )
        val today = d("2027-03-20")
        val f = StatementForecaster.forecast(card, events, estimator.estimate(card, events, null, today), today)!!
        assertTrue(f.lastStatement!!.dateStated)
        assertEquals(rupees(400), f.unbilledSpend)
    }

    @Test
    fun `no forecast for bank accounts or without a cycle`() {
        val bank = instrument(BANK, InstrumentKind.BANK_ACCOUNT, last4 = "987")
        val today = d("2026-12-23")
        assertNull(StatementForecaster.forecast(bank, emptyList(), estimator.estimate(bank, emptyList(), null, today), today))
        val card = instrument(CARD)
        assertNull(StatementForecaster.forecast(card, emptyList(), estimator.estimate(card, emptyList(), null, today), today))
    }
}
