package dev.thecodepapaya.cardmaxxing.core.benefits

import dev.thecodepapaya.cardmaxxing.core.model.DateWindow
import dev.thecodepapaya.cardmaxxing.core.model.catalog.PeriodType
import java.time.LocalDate
import java.time.YearMonth

/**
 * Benefit periods, exactly as catalog-schema.md section 4.3 defines them. All dates are India dates.
 * Pure functions: no clock, no time zone handling (callers convert instants with indiaDate()).
 */
object Periods {
    /** `day` or the last day of that month, whichever is smaller. */
    fun clamp(year: Int, month: Int, day: Int): LocalDate {
        val ym = YearMonth.of(year, month)
        return ym.atDay(minOf(day, ym.lengthOfMonth()))
    }

    private fun clamp(ym: YearMonth, day: Int): LocalDate = clamp(ym.year, ym.monthValue, day)

    /**
     * The period of [type] containing [date].
     * [statementDay] is needed for STATEMENT_CYCLE and [cardSince] for CARD_ANNIVERSARY_YEAR; when the needed one is
     * missing the result is null (the rule then needs setup).
     */
    fun containing(type: PeriodType, date: LocalDate, statementDay: Int?, cardSince: LocalDate?): DateWindow? =
        when (type) {
            PeriodType.CALENDAR_MONTH -> {
                val ym = YearMonth.from(date)
                DateWindow(ym.atDay(1), ym.atEndOfMonth())
            }

            PeriodType.CALENDAR_QUARTER -> {
                val firstMonth = ((date.monthValue - 1) / 3) * 3 + 1
                val start = LocalDate.of(date.year, firstMonth, 1)
                DateWindow(start, YearMonth.from(start.plusMonths(2)).atEndOfMonth())
            }

            PeriodType.CALENDAR_YEAR -> DateWindow(LocalDate.of(date.year, 1, 1), LocalDate.of(date.year, 12, 31))

            PeriodType.STATEMENT_CYCLE -> statementDay?.let { statementCycle(date, it) }

            PeriodType.CARD_ANNIVERSARY_YEAR -> cardSince?.let { anniversaryYear(date, it) }
        }

    /** The period immediately before [current]: the one containing the day before it starts. */
    fun previous(type: PeriodType, current: DateWindow, statementDay: Int?, cardSince: LocalDate?): DateWindow? =
        containing(type, current.start.minusDays(1), statementDay, cardSince)

    /** The [months] full calendar months before the month of [date]. */
    fun previousMonths(date: LocalDate, months: Int): DateWindow {
        val thisMonth = date.withDayOfMonth(1)
        return DateWindow(thisMonth.minusMonths(months.toLong()), thisMonth.minusDays(1))
    }

    private fun statementCycle(x: LocalDate, statementDay: Int): DateWindow {
        require(statementDay in 1..31) { "statement day must be 1..31, was $statementDay" }
        val ym = YearMonth.from(x)
        val s = clamp(ym, statementDay)
        return if (!x.isAfter(s)) {
            DateWindow(clamp(ym.minusMonths(1), statementDay).plusDays(1), s)
        } else {
            DateWindow(s.plusDays(1), clamp(ym.plusMonths(1), statementDay))
        }
    }

    private fun anniversaryYear(x: LocalDate, since: LocalDate): DateWindow {
        val a = clamp(x.year, since.monthValue, since.dayOfMonth)
        val startYear = if (!x.isBefore(a)) x.year else x.year - 1
        val start = clamp(startYear, since.monthValue, since.dayOfMonth)
        val nextAnniversary = clamp(startYear + 1, since.monthValue, since.dayOfMonth)
        return DateWindow(start, nextAnniversary.minusDays(1))
    }
}
