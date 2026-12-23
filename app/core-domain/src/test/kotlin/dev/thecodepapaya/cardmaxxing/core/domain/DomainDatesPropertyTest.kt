package dev.thecodepapaya.cardmaxxing.core.domain

import java.time.LocalDate
import java.time.temporal.ChronoUnit
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Statement-day and anniversary arithmetic as properties over every day of 2023 to 2029 and every statement day:
 * the cycle helpers agree with each other, and cycles and card years tile the calendar with no gap or overlap.
 */
class DomainDatesPropertyTest {

    private fun days(): Sequence<LocalDate> =
        generateSequence(LocalDate.of(2023, 1, 1)) { it.plusDays(1) }.takeWhile { !it.isAfter(LocalDate.of(2029, 12, 31)) }

    private fun isStatementDate(d: LocalDate, day: Int) = d.dayOfMonth == minOf(day, d.lengthOfMonth())

    @Test
    fun `next and last statement dates bracket every day`() {
        for (day in 1..31) {
            for (d in days()) {
                val next = DomainDates.nextStatementDate(d, day)
                val last = DomainDates.lastStatementDateOnOrBefore(d, day)
                val label = "day $day on $d"
                assertTrue(isStatementDate(next, day) && isStatementDate(last, day), label)
                assertFalse(next.isBefore(d), label)
                assertFalse(last.isAfter(d), label)
                // Nothing in between is a statement date.
                var x = last.plusDays(1)
                while (x.isBefore(next)) {
                    assertFalse(isStatementDate(x, day), "$label: $x")
                    x = x.plusDays(1)
                }
                if (isStatementDate(d, day)) {
                    assertEquals(d, next, label)
                    assertEquals(d, last, label)
                }
                val cycle = DomainDates.statementCycle(d, day)
                assertEquals(next, cycle.end, label)
                assertEquals(DomainDates.lastStatementDateOnOrBefore(cycle.start.minusDays(1), day).plusDays(1), cycle.start, label)
            }
        }
    }

    @Test
    fun `statement cycles tile the calendar`() {
        for (day in 1..31) {
            var prev = DomainDates.statementCycle(LocalDate.of(2023, 1, 1), day)
            for (d in days()) {
                val w = DomainDates.statementCycle(d, day)
                assertTrue(!d.isBefore(w.start) && !d.isAfter(w.end), "day $day on $d: $w")
                if (w != prev) {
                    assertEquals(prev.end.plusDays(1), w.start, "day $day on $d")
                    prev = w
                }
                assertTrue(ChronoUnit.DAYS.between(w.start, w.end) + 1 in 28..31, "day $day on $d: $w")
            }
        }
    }

    @Test
    fun `card years tile the calendar and start on the clamped anniversary`() {
        for (since in listOf("2020-02-29", "2021-01-31", "2021-12-31", "2022-01-01", "2016-02-28").map(LocalDate::parse)) {
            var prev = DomainDates.cardYear(LocalDate.of(2023, 1, 1), since)
            for (d in days()) {
                val w = DomainDates.cardYear(d, since)
                assertTrue(!d.isBefore(w.start) && !d.isAfter(w.end), "since $since on $d: $w")
                if (w != prev) {
                    assertEquals(prev.end.plusDays(1), w.start, "since $since on $d")
                    assertEquals(d, w.start)
                    prev = w
                }
                assertEquals(DomainDates.anniversaryIn(w.start.year, since), w.start)
                val next = DomainDates.nextAnniversary(d, since)
                assertFalse(next.isBefore(d))
                assertTrue(next == w.start || next == w.end.plusDays(1), "since $since on $d: next $next, year $w")
            }
        }
    }

    @Test
    fun `29 February anniversaries`() {
        val since = LocalDate.of(2024, 2, 29)
        assertEquals(LocalDate.of(2027, 2, 28), DomainDates.anniversaryIn(2027, since))
        assertEquals(LocalDate.of(2028, 2, 29), DomainDates.anniversaryIn(2028, since))
        assertEquals(LocalDate.of(2028, 2, 29), DomainDates.nextAnniversary(LocalDate.of(2027, 3, 1), since))
        assertEquals(LocalDate.of(2027, 2, 28), DomainDates.nextAnniversary(LocalDate.of(2027, 2, 28), since))
    }

    @Test
    fun `statement day outside 1 to 31 is refused`() {
        for (bad in listOf(0, 32)) {
            assertThrows(IllegalArgumentException::class.java) { DomainDates.statementCycle(LocalDate.of(2026, 1, 1), bad) }
        }
    }
}
