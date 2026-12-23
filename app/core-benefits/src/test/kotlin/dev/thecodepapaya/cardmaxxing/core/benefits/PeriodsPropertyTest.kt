package dev.thecodepapaya.cardmaxxing.core.benefits

import dev.thecodepapaya.cardmaxxing.core.model.DateWindow
import dev.thecodepapaya.cardmaxxing.core.model.catalog.PeriodType
import java.time.LocalDate
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * catalog-schema.md 4.3 periods as properties over every day of 2023 to 2029 (two leap years, every month end):
 * each period type cuts the timeline into back-to-back windows with no gap and no overlap, and `previous` is the
 * window just before. A gap would lose a spend from every quota; an overlap would count it twice.
 */
class PeriodsPropertyTest {

    private val first = LocalDate.of(2023, 1, 1)
    private val last = LocalDate.of(2029, 12, 31)

    private fun window(type: PeriodType, d: LocalDate, statementDay: Int? = null, since: LocalDate? = null): DateWindow =
        checkNotNull(Periods.containing(type, d, statementDay, since)) { "$type $d has no period" }

    /** Walks every day and checks the partition properties for one parameterisation. */
    private fun checkPartition(type: PeriodType, statementDay: Int? = null, since: LocalDate? = null, lengths: IntRange) {
        var d = first
        var current = window(type, d, statementDay, since)
        while (!d.isAfter(last)) {
            val w = window(type, d, statementDay, since)
            val label = "$type day=$statementDay since=$since on $d"
            assertTrue(!d.isBefore(w.start) && !d.isAfter(w.end), "$label: $w does not contain the date")
            if (w != current) {
                // A new window starts exactly the day after the previous one ended.
                assertEquals(current.end.plusDays(1), w.start, label)
                assertEquals(d, w.start, label)
                assertEquals(current, Periods.previous(type, w, statementDay, since), label)
                current = w
            }
            val len = java.time.temporal.ChronoUnit.DAYS.between(w.start, w.end) + 1
            assertTrue(len in lengths.first.toLong()..lengths.last.toLong(), "$label: $w is $len days")
            d = d.plusDays(1)
        }
    }

    @Test
    fun `calendar months, quarters and years partition the timeline`() {
        checkPartition(PeriodType.CALENDAR_MONTH, lengths = 28..31)
        checkPartition(PeriodType.CALENDAR_QUARTER, lengths = 90..92)
        checkPartition(PeriodType.CALENDAR_YEAR, lengths = 365..366)
    }

    @Test
    fun `statement cycles partition the timeline for every statement day`() {
        for (day in 1..31) checkPartition(PeriodType.STATEMENT_CYCLE, statementDay = day, lengths = 28..31)
    }

    @Test
    fun `statement cycles end on the statement day, clamped to the month end`() {
        for (day in 1..31) {
            var d = first
            while (!d.isAfter(last)) {
                val end = window(PeriodType.STATEMENT_CYCLE, d, day).end
                assertEquals(minOf(day, end.lengthOfMonth()), end.dayOfMonth, "day $day on $d")
                d = d.plusDays(1)
            }
        }
    }

    @Test
    fun `card years partition the timeline for awkward card-since dates`() {
        val sinceDates = listOf("2020-02-29", "2021-01-31", "2021-12-31", "2022-01-01", "2019-03-01", "2018-02-28", "2024-08-30")
        for (s in sinceDates.map(LocalDate::parse)) {
            checkPartition(PeriodType.CARD_ANNIVERSARY_YEAR, since = s, lengths = 365..367)
            // Each card year starts on the anniversary, clamped in February.
            var d = first
            while (!d.isAfter(last)) {
                val start = window(PeriodType.CARD_ANNIVERSARY_YEAR, d, since = s).start
                assertEquals(s.monthValue, start.monthValue, "since $s on $d")
                assertEquals(minOf(s.dayOfMonth, start.lengthOfMonth()), start.dayOfMonth, "since $s on $d")
                d = d.plusDays(1)
            }
        }
    }

    @Test
    fun `an out of range statement day is refused, not guessed`() {
        for (bad in listOf(0, 32, -1)) {
            assertThrows(IllegalArgumentException::class.java) { Periods.containing(PeriodType.STATEMENT_CYCLE, first, bad, null) }
        }
    }
}
