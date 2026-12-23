package app.cccompare.core.domain

import app.cccompare.core.domain.TestData.BANK
import app.cccompare.core.domain.TestData.CARD
import app.cccompare.core.domain.TestData.CARD2
import app.cccompare.core.domain.TestData.DEBIT
import app.cccompare.core.domain.TestData.at
import app.cccompare.core.domain.TestData.balance
import app.cccompare.core.domain.TestData.d
import app.cccompare.core.domain.TestData.fee
import app.cccompare.core.domain.TestData.instrument
import app.cccompare.core.domain.TestData.rupees
import app.cccompare.core.domain.TestData.spend
import app.cccompare.core.domain.TestData.statement
import app.cccompare.core.model.BalanceKind
import app.cccompare.core.model.BillingCycleEstimate
import app.cccompare.core.model.BillingCycleMethod
import app.cccompare.core.model.FeeKind
import app.cccompare.core.model.InstrumentId
import app.cccompare.core.model.InstrumentKind
import app.cccompare.core.model.Paise
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith

@ExtendWith(ResetTestIds::class)
class CycleInsightsTest {

    private fun est(id: InstrumentId, day: Int?, grace: Int?, method: BillingCycleMethod = BillingCycleMethod.STATEMENT_HISTORY) =
        BillingCycleEstimate(id, day, method, 1.0, 3, 3, grace, null, null)

    // ------------------------------------------------------------ interest-free

    @Test
    fun `card whose statement just passed gives the longest interest-free period`() {
        val instruments = listOf(instrument(CARD), instrument(CARD2, last4 = "5678"), instrument(DEBIT, InstrumentKind.DEBIT_CARD))
        val estimates = mapOf(CARD to est(CARD, 15, 20), CARD2 to est(CARD2, 5, 18), DEBIT to est(DEBIT, 1, 20))
        val ranked = InterestFreeAdvisor.rank(instruments, estimates, d("2026-12-23"))
        assertEquals(listOf(CARD, CARD2), ranked.map { it.instrumentId })
        assertEquals(d("2027-01-15"), ranked[0].statementDate)
        assertEquals(d("2027-02-04"), ranked[0].dueDate)
        assertEquals(43, ranked[0].days)
        assertEquals(31, ranked[1].days)

        assertEquals(50, InterestFreeAdvisor.best(instruments, estimates, d("2026-12-16"))!!.days)
        // On the statement day itself the purchase lands on today's statement.
        val onDay = InterestFreeAdvisor.rank(instruments.take(1), estimates, d("2026-12-15")).single()
        assertEquals(20, onDay.days)
    }

    @Test
    fun `interest-free period around a leap-year month end`() {
        val i = listOf(instrument(CARD))
        val e = mapOf(CARD to est(CARD, 31, 20))
        assertEquals(20, InterestFreeAdvisor.best(i, e, d("2024-02-29"))!!.days)
        val next = InterestFreeAdvisor.best(i, e, d("2024-03-01"))!!
        assertEquals(d("2024-03-31"), next.statementDate)
        assertEquals(50, next.days)
    }

    @Test
    fun `cards without a usable cycle, archived cards and ties`() {
        val instruments = listOf(instrument(CARD2, last4 = "5678"), instrument(CARD), instrument(InstrumentId("z"), archived = true))
        val tie = mapOf(CARD to est(CARD, 15, 20), CARD2 to est(CARD2, 15, 20), InstrumentId("z") to est(InstrumentId("z"), 16, 30))
        assertEquals(listOf(CARD, CARD2), InterestFreeAdvisor.rank(instruments, tie, d("2026-12-23")).map { it.instrumentId })
        val missing = mapOf(CARD to est(CARD, 15, null), CARD2 to est(CARD2, null, 20, BillingCycleMethod.NONE))
        assertTrue(InterestFreeAdvisor.rank(instruments, missing, d("2026-12-23")).isEmpty())
        assertNull(InterestFreeAdvisor.best(instruments, emptyMap(), d("2026-12-23")))
    }

    // ------------------------------------------------------------ utilisation

    @Test
    fun `credit limit is available limit plus outstanding at that moment`() {
        val events = listOf(
            balance(CARD, "2026-12-01", BalanceKind.OUTSTANDING, rupees(25000)),
            spend(CARD, "2026-12-05", rupees(5000)),
            balance(CARD, "2026-12-10", BalanceKind.AVAILABLE_CREDIT_LIMIT, rupees(70000)),
            spend(CARD, "2026-12-12", rupees(9000)), // after the reading: changes neither side of the sum
        )
        val limit = CreditUtilisation.inferCreditLimit(CARD, events)!!
        assertEquals(rupees(100000), limit.limit)
        assertEquals(at("2026-12-10"), limit.observedAt)
        assertFalse(limit.outstandingObserved)
        assertNull(CreditUtilisation.inferCreditLimit(CARD, events.drop(1).drop(1)))
        assertNull(CreditUtilisation.inferCreditLimit(CARD, events.take(2)))
    }

    @Test
    fun `utilisation at each statement and at the forecast`() {
        val card = instrument(CARD, override = 15)
        val events = listOf(
            statement(CARD, "2026-11-15", total = rupees(30000)),
            statement(CARD, "2026-12-15", total = rupees(12345)),
            statement(CARD, "2026-10-15"), // no amount: no utilisation
            spend(CARD, "2026-12-20", rupees(1000)),
        )
        val u = CreditUtilisation.atStatements(CARD, events, rupees(100000), d("2026-12-23"))
        assertEquals(listOf(3000L, 1234L), u.map { it.basisPoints })
        assertEquals(listOf(d("2026-11-15"), d("2026-12-15")), u.map { it.statementDate })
        assertFalse(u[0].predicted)

        val today = d("2026-12-23")
        val f = StatementForecaster.forecast(card, events, DefaultBillingCycleEstimator().estimate(card, events, null, today), today)!!
        val p = CreditUtilisation.predicted(f, rupees(100000))!!
        assertTrue(p.predicted)
        assertEquals(1334L, p.basisPoints)
        assertNull(CreditUtilisation.predicted(f, Paise.ZERO))
    }

    // ------------------------------------------------------------ anniversary

    @Test
    fun `card since set by the user wins`() {
        val a = AnniversaryEstimator.estimate(instrument(CARD, cardSince = d("2023-06-10")), listOf(fee(CARD, "2026-03-01", rupees(500))), d("2026-12-23"))
        assertEquals(AnniversaryMethod.CARD_SINCE, a.method)
        assertEquals(d("2027-06-10"), a.nextAnniversary)
        assertEquals(d("2026-06-10"), a.currentCardYearStart)
    }

    @Test
    fun `anniversary inferred from annual fee SMS`() {
        val events = listOf(
            fee(CARD, "2025-03-10", rupees(500)),
            fee(CARD, "2026-03-12", rupees(500)),
            fee(CARD, "2026-05-01", rupees(700), FeeKind.LATE_PAYMENT),
            fee(CARD, "2027-03-12", rupees(500)), // after today
        )
        val a = AnniversaryEstimator.estimate(instrument(CARD), events, d("2026-12-23"))
        assertEquals(AnniversaryMethod.ANNUAL_FEE, a.method)
        assertEquals(d("2024-03-12"), a.cardSince)
        assertEquals(d("2027-03-12"), a.nextAnniversary)
        assertEquals(d("2026-03-12"), a.currentCardYearStart)
        assertEquals(2, a.annualFeeEvents.size)
    }

    @Test
    fun `29 February annual fee keeps a leap-day anniversary`() {
        val a = AnniversaryEstimator.estimate(instrument(CARD), listOf(fee(CARD, "2024-02-29", rupees(500))), d("2025-01-01"))
        assertEquals(d("2020-02-29"), a.cardSince)
        assertEquals(d("2025-02-28"), a.nextAnniversary)
        assertEquals(d("2024-02-29"), a.currentCardYearStart)
        val b = AnniversaryEstimator.estimate(instrument(CARD), listOf(fee(CARD, "2024-02-29", rupees(500))), d("2027-03-01"))
        assertEquals(d("2028-02-29"), b.nextAnniversary)
    }

    @Test
    fun `no anniversary without evidence or for a bank account`() {
        assertEquals(AnniversaryMethod.NONE, AnniversaryEstimator.estimate(instrument(CARD), emptyList(), d("2026-12-23")).method)
        val bank = instrument(BANK, InstrumentKind.BANK_ACCOUNT, last4 = "987")
        val a = AnniversaryEstimator.estimate(bank, listOf(fee(BANK, "2026-03-01", rupees(500))), d("2026-12-23"))
        assertEquals(AnniversaryMethod.NONE, a.method)
        assertNull(a.nextAnniversary)
    }
}
