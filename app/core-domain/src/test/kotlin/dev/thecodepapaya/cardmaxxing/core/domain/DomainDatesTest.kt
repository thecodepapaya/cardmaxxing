package dev.thecodepapaya.cardmaxxing.core.domain

import dev.thecodepapaya.cardmaxxing.core.domain.TestData.d
import dev.thecodepapaya.cardmaxxing.core.model.DateWindow
import dev.thecodepapaya.cardmaxxing.core.model.catalog.PeriodType
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith

@ExtendWith(ResetTestIds::class)
class DomainDatesTest {

    @Test
    fun `clamp uses the month's last day`() {
        assertEquals(d("2025-02-28"), DomainDates.clamp(2025, 2, 31))
        assertEquals(d("2024-02-29"), DomainDates.clamp(2024, 2, 31))
        assertEquals(d("2024-02-29"), DomainDates.clamp(2024, 2, 29))
        assertEquals(d("2025-04-30"), DomainDates.clamp(2025, 4, 31))
        assertEquals(d("2025-04-15"), DomainDates.clamp(2025, 4, 15))
    }

    @Test
    fun `statement cycle with day 31 across February in a leap year`() {
        assertEquals(DateWindow(d("2024-02-01"), d("2024-02-29")), DomainDates.statementCycle(d("2024-02-10"), 31))
        assertEquals(DateWindow(d("2024-03-01"), d("2024-03-31")), DomainDates.statementCycle(d("2024-03-01"), 31))
        assertEquals(DateWindow(d("2024-02-01"), d("2024-02-29")), DomainDates.statementCycle(d("2024-02-29"), 31))
    }

    @Test
    fun `statement cycle with day 30 in a common February`() {
        // s = 28 Feb; 1 Mar is after it, so the cycle runs 1 Mar to 30 Mar.
        assertEquals(DateWindow(d("2025-03-01"), d("2025-03-30")), DomainDates.statementCycle(d("2025-03-01"), 30))
        assertEquals(DateWindow(d("2025-01-31"), d("2025-02-28")), DomainDates.statementCycle(d("2025-02-28"), 30))
    }

    @Test
    fun `statement day itself ends the cycle`() {
        assertEquals(DateWindow(d("2026-11-16"), d("2026-12-15")), DomainDates.statementCycle(d("2026-12-15"), 15))
        assertEquals(DateWindow(d("2026-12-16"), d("2027-01-15")), DomainDates.statementCycle(d("2026-12-16"), 15))
        assertEquals(d("2026-12-15"), DomainDates.lastStatementDateOnOrBefore(d("2026-12-15"), 15))
        assertEquals(d("2026-11-15"), DomainDates.lastStatementDateOnOrBefore(d("2026-12-14"), 15))
    }

    @Test
    fun `cycle crosses the year end`() {
        assertEquals(DateWindow(d("2026-12-21"), d("2027-01-20")), DomainDates.statementCycle(d("2026-12-23"), 20))
    }

    @Test
    fun `anniversary of 29 February`() {
        val since = d("2024-02-29")
        assertEquals(d("2025-02-28"), DomainDates.nextAnniversary(d("2025-01-10"), since))
        assertEquals(d("2028-02-29"), DomainDates.nextAnniversary(d("2027-03-01"), since))
        assertEquals(DateWindow(d("2025-02-28"), d("2026-02-27")), DomainDates.cardYear(d("2025-06-01"), since))
        assertEquals(DateWindow(d("2027-02-28"), d("2028-02-28")), DomainDates.cardYear(d("2028-02-28"), since))
        assertEquals(DateWindow(d("2028-02-29"), d("2029-02-27")), DomainDates.cardYear(d("2028-02-29"), since))
    }

    @Test
    fun `calendar and statement periods`() {
        assertEquals(DateWindow(d("2026-10-01"), d("2026-12-31")), Periods.current(PeriodType.CALENDAR_QUARTER, d("2026-12-23")))
        assertEquals(DateWindow(d("2026-07-01"), d("2026-09-30")), Periods.previous(PeriodType.CALENDAR_QUARTER, d("2026-12-23")))
        assertEquals(DateWindow(d("2024-02-01"), d("2024-02-29")), Periods.current(PeriodType.CALENDAR_MONTH, d("2024-02-15")))
        assertEquals(DateWindow(d("2026-01-01"), d("2026-12-31")), Periods.current(PeriodType.CALENDAR_YEAR, d("2026-12-23")))
        assertEquals(DateWindow(d("2026-11-21"), d("2026-12-20")), Periods.previous(PeriodType.STATEMENT_CYCLE, d("2026-12-23"), statementDay = 20))
        assertNull(Periods.current(PeriodType.STATEMENT_CYCLE, d("2026-12-23")))
        assertNull(Periods.current(PeriodType.CARD_ANNIVERSARY_YEAR, d("2026-12-23")))
    }
}
