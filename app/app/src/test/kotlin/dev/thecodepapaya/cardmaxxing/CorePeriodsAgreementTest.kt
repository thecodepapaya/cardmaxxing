package dev.thecodepapaya.cardmaxxing

import dev.thecodepapaya.cardmaxxing.core.benefits.Periods
import dev.thecodepapaya.cardmaxxing.core.domain.DomainDates
import dev.thecodepapaya.cardmaxxing.core.model.catalog.PeriodType
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * core-benefits (Periods) and core-domain (DomainDates) each implement catalog-schema.md 4.3 statement cycles and
 * card years. The app shows both side by side (benefit quotas and the spend and dues screens), so they must agree
 * on every day; this checks 2023 to 2029 for every statement day and some awkward card-since dates.
 */
class CorePeriodsAgreementTest {

    private val days = generateSequence(LocalDate.of(2023, 1, 1)) { it.plusDays(1) }
        .takeWhile { !it.isAfter(LocalDate.of(2029, 12, 31)) }
        .toList()

    @Test
    fun statementCyclesAgree() {
        for (day in 1..31) {
            for (d in days) {
                assertEquals("day $day on $d", Periods.containing(PeriodType.STATEMENT_CYCLE, d, day, null), DomainDates.statementCycle(d, day))
            }
        }
    }

    @Test
    fun cardYearsAgree() {
        for (since in listOf("2020-02-29", "2021-01-31", "2021-12-31", "2022-03-01", "2025-06-15").map(LocalDate::parse)) {
            for (d in days) {
                assertEquals("since $since on $d", Periods.containing(PeriodType.CARD_ANNIVERSARY_YEAR, d, null, since), DomainDates.cardYear(d, since))
            }
        }
    }
}
