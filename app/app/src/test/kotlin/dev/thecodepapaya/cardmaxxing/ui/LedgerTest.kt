package dev.thecodepapaya.cardmaxxing.ui

import dev.thecodepapaya.cardmaxxing.ui.common.Bills
import dev.thecodepapaya.cardmaxxing.ui.common.Ledger
import dev.thecodepapaya.cardmaxxing.ui.preview.FakeData
import dev.thecodepapaya.cardmaxxing.core.domain.DueStatus
import dev.thecodepapaya.cardmaxxing.core.model.BillingCycleMethod
import dev.thecodepapaya.cardmaxxing.core.model.DateWindow
import dev.thecodepapaya.cardmaxxing.core.model.Paise
import dev.thecodepapaya.cardmaxxing.core.model.PaymentReceived
import dev.thecodepapaya.cardmaxxing.core.model.Rail
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LedgerTest {
    private fun d(s: String) = LocalDate.parse(s)

    @Test fun statementCycleFollowsCatalogSchemaPeriods() {
        assertEquals(DateWindow(d("2026-12-06"), d("2027-01-05")), Ledger.statementCycle(d("2026-12-23"), 5))
        assertEquals(DateWindow(d("2026-11-06"), d("2026-12-05")), Ledger.statementCycle(d("2026-12-05"), 5))
        // Day 31 clamps to the month's last day.
        assertEquals(DateWindow(d("2027-02-01"), d("2027-02-28")), Ledger.statementCycle(d("2027-02-10"), 31))
        assertEquals(DateWindow(d("2027-03-01"), d("2027-03-31")), Ledger.statementCycle(d("2027-03-01"), 31))
        assertEquals(DateWindow(d("2024-01-31"), d("2024-02-29")), Ledger.statementCycle(d("2024-02-15"), 30))
    }

    @Test fun totalsCountSpendRefundsAndFeesInWindowOnly() {
        val t = Ledger.totals(FakeData.events, FakeData.AURORA, Ledger.month(FakeData.TODAY), FakeData.TODAY)
        assertEquals(Paise(124_900 + 356_000), t.gross)
        assertEquals(Paise(56_000), t.refunds)
        assertEquals(Paise(424_900), t.net)
        assertEquals(2, t.spendCount)
        assertEquals(mapOf(Rail.CARD to Paise(424_900)), t.byRail)
        // Nothing counts after "today".
        val early = Ledger.totals(FakeData.events, FakeData.AURORA, Ledger.month(FakeData.TODAY), d("2026-12-10"))
        assertEquals(Paise(124_900), early.gross)
    }

    private fun inst(id: dev.thecodepapaya.cardmaxxing.core.model.InstrumentId) = FakeData.instruments.first { it.id == id }
    private fun est(id: dev.thecodepapaya.cardmaxxing.core.model.InstrumentId) = FakeData.cycles.first { it.instrumentId == id }

    @Test fun currentDueIsTheLatestStatedBillLessPayments() {
        val due = Bills.currentDue(inst(FakeData.AURORA), FakeData.events, est(FakeData.AURORA), FakeData.TODAY)!!
        assertEquals(d("2026-12-23"), due.dueDate)
        assertEquals(DueStatus.MINIMUM_PAID, due.status)
        assertEquals(Paise(1_845_000 - 1_000_000), Bills.remaining(due))
        assertEquals(Paise(92_300), due.minimumDue)
        // Minimum paid by the due date: the next day the predicted bill is shown instead.
        val next = Bills.currentDue(inst(FakeData.AURORA), FakeData.events, est(FakeData.AURORA), d("2026-12-24"))!!
        assertEquals(DueStatus.PREDICTED, next.status)
        assertEquals(d("2027-01-23"), next.dueDate)
        // No statements: only the prediction.
        val h = Bills.currentDue(inst(FakeData.HARBOR), FakeData.events, est(FakeData.HARBOR), FakeData.TODAY)!!
        assertEquals(DueStatus.PREDICTED, h.status)
        assertEquals(Paise(450_000), h.totalDue)
    }

    @Test fun anUnpaidOverdueBillStaysVisible() {
        val unpaid = FakeData.events.filterNot { it is PaymentReceived }
        val due = Bills.currentDue(inst(FakeData.AURORA), unpaid, est(FakeData.AURORA), d("2026-12-30"))!!
        assertEquals(DueStatus.OVERDUE, due.status)
        assertEquals(d("2026-12-23"), due.dueDate)
        assertEquals(Paise(1_845_000), Bills.remaining(due))
    }

    @Test fun overrideWinsOverTheEstimateAndKeepsGraceDays() {
        val withOverride = inst(FakeData.AURORA).copy(statementDayOverride = 9)
        val e = Bills.effectiveEstimate(withOverride, est(FakeData.AURORA), 20)!!
        assertEquals(9, e.statementDay)
        assertEquals(BillingCycleMethod.USER_OVERRIDE, e.method)
        assertEquals(18, e.graceDays)
        assertEquals(20, Bills.effectiveEstimate(inst(FakeData.NEW_CARD).copy(statementDayOverride = 1), null, 20)!!.graceDays)
        assertNull(Bills.effectiveEstimate(inst(FakeData.NEW_CARD), null, 20))
    }

    @Test fun onlyHiddenCardsAreLeftOutOfWhatCounts() {
        val events = FakeData.events
        assertEquals(events, Ledger.counted(events, FakeData.instruments))
        val hidden = FakeData.instruments.map { if (it.id == FakeData.HARBOR) it.copy(archived = true) else it }
        assertEquals(events.filterNot { it.instrumentId == FakeData.HARBOR }, Ledger.counted(events, hidden))
        // An event whose card is not in the list is kept: only the user hides one.
        assertEquals(events, Ledger.counted(events, emptyList()))
    }

    @Test fun forecastPredictsStatementFromUnbilledPlusCarryOver() {
        val f = Bills.forecast(inst(FakeData.AURORA), FakeData.events, est(FakeData.AURORA), FakeData.TODAY)!!
        assertEquals(DateWindow(d("2026-12-06"), d("2027-01-05")), f.cycle)
        assertEquals(Paise(480_900), f.unbilledActivity.spend)
        assertEquals(Paise(424_900), f.unbilledActivity.net)
        assertEquals(Paise(424_900 + 845_000), f.predictedAmount)
        assertTrue(f.hasBaseline)

        val h = Bills.forecast(inst(FakeData.HARBOR), FakeData.events, est(FakeData.HARBOR), FakeData.TODAY)!!
        assertEquals(Paise(450_000), h.predictedAmount)
        assertFalse(h.hasBaseline)
    }
}
