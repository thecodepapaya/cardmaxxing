package dev.thecodepapaya.cardmaxxing.core.benefits

import dev.thecodepapaya.cardmaxxing.core.model.DateWindow
import dev.thecodepapaya.cardmaxxing.core.model.catalog.PeriodType
import java.time.LocalDate
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class PeriodsTest {
    private fun d(s: String) = LocalDate.parse(s)
    private fun w(a: String, b: String) = DateWindow(d(a), d(b))

    @Test
    fun `calendar periods`() {
        assertEquals(w("2024-02-01", "2024-02-29"), Periods.containing(PeriodType.CALENDAR_MONTH, d("2024-02-10"), null, null))
        assertEquals(w("2026-10-01", "2026-12-31"), Periods.containing(PeriodType.CALENDAR_QUARTER, d("2026-12-31"), null, null))
        assertEquals(w("2026-01-01", "2026-03-31"), Periods.containing(PeriodType.CALENDAR_QUARTER, d("2026-01-01"), null, null))
        assertEquals(w("2026-04-01", "2026-06-30"), Periods.containing(PeriodType.CALENDAR_QUARTER, d("2026-05-15"), null, null))
        assertEquals(w("2026-01-01", "2026-12-31"), Periods.containing(PeriodType.CALENDAR_YEAR, d("2026-07-04"), null, null))
    }

    @Test
    fun `previous calendar periods`() {
        val q = Periods.containing(PeriodType.CALENDAR_QUARTER, d("2027-01-05"), null, null)!!
        assertEquals(w("2026-10-01", "2026-12-31"), Periods.previous(PeriodType.CALENDAR_QUARTER, q, null, null))
        val m = Periods.containing(PeriodType.CALENDAR_MONTH, d("2026-03-31"), null, null)!!
        assertEquals(w("2026-02-01", "2026-02-28"), Periods.previous(PeriodType.CALENDAR_MONTH, m, null, null))
    }

    @Test
    fun `statement cycle on and after the statement day`() {
        // On the statement day the cycle ends that day.
        assertEquals(w("2026-11-19", "2026-12-18"), Periods.containing(PeriodType.STATEMENT_CYCLE, d("2026-12-18"), 18, null))
        // The day after, a new cycle starts.
        assertEquals(w("2026-12-19", "2027-01-18"), Periods.containing(PeriodType.STATEMENT_CYCLE, d("2026-12-19"), 18, null))
    }

    @Test
    fun `statement day 31 clamps to short months`() {
        assertEquals(w("2026-12-01", "2026-12-31"), Periods.containing(PeriodType.STATEMENT_CYCLE, d("2026-12-15"), 31, null))
        assertEquals(w("2027-02-01", "2027-02-28"), Periods.containing(PeriodType.STATEMENT_CYCLE, d("2027-02-28"), 31, null))
        assertEquals(w("2028-02-01", "2028-02-29"), Periods.containing(PeriodType.STATEMENT_CYCLE, d("2028-02-29"), 31, null))
        assertEquals(w("2027-03-01", "2027-03-31"), Periods.containing(PeriodType.STATEMENT_CYCLE, d("2027-03-01"), 31, null))
        // Day 30 in February: cycle ends 28 Feb, next one runs 1 Mar to 30 Mar.
        assertEquals(w("2027-03-01", "2027-03-30"), Periods.containing(PeriodType.STATEMENT_CYCLE, d("2027-03-01"), 30, null))
        assertEquals(w("2027-01-31", "2027-02-28"), Periods.containing(PeriodType.STATEMENT_CYCLE, d("2027-02-10"), 30, null))
    }

    @Test
    fun `previous statement cycle`() {
        val cur = Periods.containing(PeriodType.STATEMENT_CYCLE, d("2026-12-23"), 5, null)!!
        assertEquals(w("2026-12-06", "2027-01-05"), cur)
        assertEquals(w("2026-11-06", "2026-12-05"), Periods.previous(PeriodType.STATEMENT_CYCLE, cur, 5, null))
    }

    @Test
    fun `card anniversary year including 29 February`() {
        val since = d("2024-02-29")
        assertEquals(w("2026-02-28", "2027-02-27"), Periods.containing(PeriodType.CARD_ANNIVERSARY_YEAR, d("2026-12-23"), null, since))
        assertEquals(w("2025-02-28", "2026-02-27"), Periods.containing(PeriodType.CARD_ANNIVERSARY_YEAR, d("2026-02-27"), null, since))
        // In a leap year the anniversary is 29 Feb again, and the year before ends on 28 Feb.
        assertEquals(w("2027-02-28", "2028-02-28"), Periods.containing(PeriodType.CARD_ANNIVERSARY_YEAR, d("2028-02-28"), null, since))
        assertEquals(w("2028-02-29", "2029-02-27"), Periods.containing(PeriodType.CARD_ANNIVERSARY_YEAR, d("2028-02-29"), null, since))
        assertEquals(w("2026-03-10", "2027-03-09"), Periods.containing(PeriodType.CARD_ANNIVERSARY_YEAR, d("2027-03-09"), null, d("2019-03-10")))
    }

    @Test
    fun `missing setup gives no period`() {
        assertNull(Periods.containing(PeriodType.STATEMENT_CYCLE, d("2026-12-23"), null, d("2020-01-01")))
        assertNull(Periods.containing(PeriodType.CARD_ANNIVERSARY_YEAR, d("2026-12-23"), 5, null))
    }

    @Test
    fun clamp() {
        assertEquals(d("2027-02-28"), Periods.clamp(2027, 2, 31))
        assertEquals(d("2028-02-29"), Periods.clamp(2028, 2, 30))
        assertEquals(d("2027-04-30"), Periods.clamp(2027, 4, 31))
        assertEquals(d("2027-04-15"), Periods.clamp(2027, 4, 15))
    }
}
