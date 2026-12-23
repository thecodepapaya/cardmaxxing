package app.cccompare.android.ui

import app.cccompare.android.ui.common.Ledger
import app.cccompare.android.ui.preview.FakeData
import app.cccompare.core.model.DateWindow
import app.cccompare.core.model.Paise
import app.cccompare.core.model.Rail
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

    @Test fun openDueIsStatedDueLessPaymentsSince() {
        val due = Ledger.openDue(FakeData.events, FakeData.AURORA, FakeData.TODAY)!!
        assertEquals(d("2026-12-23"), due.dueDate)
        assertEquals(Paise(1_845_000 - 1_000_000), due.remaining)
        assertEquals(Paise(92_300), due.minimumDue)
        assertTrue(due.stated)
        // After the due date passes nothing is open.
        assertNull(Ledger.openDue(FakeData.events, FakeData.AURORA, d("2026-12-24")))
        // No statements: nothing stated.
        assertNull(Ledger.openDue(FakeData.events, FakeData.HARBOR, FakeData.TODAY))
    }

    @Test fun cyclePredictsStatementFromUnbilledPlusCarryOver() {
        val c = Ledger.cycle(FakeData.events, FakeData.AURORA, 5, FakeData.TODAY)
        assertEquals(DateWindow(d("2026-12-06"), d("2027-01-05")), c.window)
        assertEquals(Paise(480_900), c.spend)
        assertEquals(Paise(424_900), c.unbilled)
        assertEquals(Paise(424_900 + 845_000), c.predictedStatement)
        assertTrue(c.carryOverKnown)

        val h = Ledger.cycle(FakeData.events, FakeData.HARBOR, 12, FakeData.TODAY)
        assertEquals(Paise(450_000), h.predictedStatement)
        assertFalse(h.carryOverKnown)
    }
}
