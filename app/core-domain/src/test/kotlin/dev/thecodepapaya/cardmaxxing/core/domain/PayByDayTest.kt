package dev.thecodepapaya.cardmaxxing.core.domain

import dev.thecodepapaya.cardmaxxing.core.domain.TestData.CARD
import dev.thecodepapaya.cardmaxxing.core.domain.TestData.d
import dev.thecodepapaya.cardmaxxing.core.domain.TestData.instrument
import dev.thecodepapaya.cardmaxxing.core.domain.TestData.issuer
import dev.thecodepapaya.cardmaxxing.core.domain.TestData.reminder
import dev.thecodepapaya.cardmaxxing.core.domain.TestData.statement
import dev.thecodepapaya.cardmaxxing.core.model.BillingCycleMethod
import java.time.LocalDate
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith

/** phone-data-model 8.3 item 8: the user's pay-by day, for cards whose bank the catalog does not know (P36). */
@ExtendWith(ResetTestIds::class)
class PayByDayTest {
    private val est = DefaultBillingCycleEstimator()

    private fun card(statementDay: Int? = null, payBy: Int? = null) =
        instrument(CARD, override = statementDay).copy(dueDayOverride = payBy)

    @Test
    fun `no issuer and no pay-by day gives no grace days and no due date`() {
        val e = est.estimate(card(statementDay = 15), emptyList(), null, d("2026-12-20"))
        assertEquals(BillingCycleMethod.USER_OVERRIDE, e.method)
        assertEquals(d("2027-01-15"), e.nextStatementDate)
        assertNull(e.graceDays)
        assertNull(e.nextDueDate)

        val fromHistory = est.estimate(
            card(),
            listOf(statement(CARD, "2026-10-15"), statement(CARD, "2026-11-15"), statement(CARD, "2026-12-15")),
            null,
            d("2026-12-20"),
        )
        assertEquals(15, fromHistory.statementDay)
        assertNull(fromHistory.graceDays)
        assertNull(fromHistory.nextDueDate)
    }

    @Test
    fun `pay-by day later in the statement's month`() {
        // Statement on the 5th, pay by the 25th: 20 days.
        val e = est.estimate(card(statementDay = 5, payBy = 25), emptyList(), null, d("2026-12-10"))
        assertEquals(20, e.graceDays)
        assertEquals(d("2026-12-25"), e.nextDueDate)
    }

    @Test
    fun `pay-by day on or before the statement day falls in the next month`() {
        // Statement 15 Dec, pay by the 5th: 5 Jan, 21 days (December has 31).
        val e = est.estimate(card(statementDay = 15, payBy = 5), emptyList(), null, d("2026-12-20"))
        assertEquals(21, e.graceDays)
        assertEquals(d("2027-01-05"), e.nextDueDate)

        // Statement 15 Nov: 5 Dec, 20 days (November has 30).
        val nov = est.estimate(card(statementDay = 15, payBy = 5), emptyList(), null, d("2026-11-20"))
        assertEquals(20, nov.graceDays)
        assertEquals(d("2026-12-05"), nov.nextDueDate)

        // The same day for both: a full month later.
        val same = est.estimate(card(statementDay = 15, payBy = 15), emptyList(), null, d("2026-12-20"))
        assertEquals(31, same.graceDays)
        assertEquals(d("2027-01-15"), same.nextDueDate)
    }

    @Test
    fun `once the last bill's pay-by date has passed, the next statement's is used`() {
        // Statement day 5, pay by the 25th. On 26 Dec the 25 Dec date is gone: next is 5 Jan + 20 = 25 Jan.
        val e = est.estimate(card(statementDay = 5, payBy = 25), emptyList(), null, d("2026-12-26"))
        assertEquals(d("2027-01-25"), e.nextDueDate)
        assertEquals(20, e.graceDays)
        // On the day itself it still counts.
        assertEquals(d("2026-12-25"), est.estimate(card(statementDay = 5, payBy = 25), emptyList(), null, d("2026-12-25")).nextDueDate)
    }

    @Test
    fun `month ends clamp both days`() {
        // Pay by the 31st, statement on the 10th: February's last day.
        val feb = est.estimate(card(statementDay = 10, payBy = 31), emptyList(), null, d("2027-02-12"))
        assertEquals(d("2027-02-28"), feb.nextDueDate)
        assertEquals(18, feb.graceDays)

        // Statement day 31 clamps to 28 Feb; pay by the 5th is 5 Mar.
        val stmt31 = est.estimate(card(statementDay = 31, payBy = 5), emptyList(), null, d("2027-03-01"))
        assertEquals(d("2027-03-05"), stmt31.nextDueDate)
        assertEquals(5, stmt31.graceDays)

        // Statement 30 Jan, pay by the 30th: February has no 30th, so its last day, not a day in March.
        val jan30 = est.estimate(card(statementDay = 30, payBy = 30), emptyList(), null, d("2027-01-31"))
        assertEquals(d("2027-02-28"), jan30.nextDueDate)
        assertEquals(29, jan30.graceDays)

        // Leap year: 29 Feb exists.
        val leap = est.estimate(card(statementDay = 30, payBy = 30), emptyList(), null, d("2028-01-31"))
        assertEquals(d("2028-02-29"), leap.nextDueDate)

        // Both clamp to 28 Feb, so the pay-by date is the 31st of the next month.
        val both = est.estimate(card(statementDay = 29, payBy = 31), emptyList(), null, d("2027-03-01"))
        assertEquals(d("2027-03-31"), both.nextDueDate)
        assertEquals(31, both.graceDays)
    }

    @Test
    fun `the card's own statements win over the pay-by day`() {
        val events = listOf(
            statement(CARD, "2026-10-15", statementDate = "2026-10-15", due = "2026-11-02"),
            statement(CARD, "2026-11-15", statementDate = "2026-11-15", due = "2026-12-03"),
            statement(CARD, "2026-12-15"),
        )
        val e = est.estimate(card(payBy = 28), events, issuer(25), d("2026-12-20"))
        assertEquals(18, e.graceDays)
        assertEquals(d("2027-01-02"), e.nextDueDate)
    }

    @Test
    fun `the pay-by day wins over the issuer's typical grace days`() {
        val events = listOf(statement(CARD, "2026-10-15"), statement(CARD, "2026-11-15"), statement(CARD, "2026-12-15"))
        val withPayBy = est.estimate(card(payBy = 28), events, issuer(20), d("2026-12-20"))
        assertEquals(13, withPayBy.graceDays)
        assertEquals(d("2026-12-28"), withPayBy.nextDueDate)

        val without = est.estimate(card(), events, issuer(20), d("2026-12-20"))
        assertEquals(20, without.graceDays)
        assertEquals(d("2027-01-04"), without.nextDueDate)
    }

    @Test
    fun `a stated due date still wins over the pay-by day`() {
        val events = listOf(statement(CARD, "2026-12-15"), reminder(CARD, "2026-12-18", due = "2027-01-03"))
        val e = est.estimate(card(payBy = 28), events, null, d("2026-12-20"))
        assertEquals(d("2027-01-03"), e.nextDueDate)
        assertEquals(13, e.graceDays)
    }

    @Test
    fun `without a statement day the pay-by day gives nothing`() {
        val e = est.estimate(card(payBy = 20), emptyList(), null, d("2026-12-20"))
        assertEquals(BillingCycleMethod.NONE, e.method)
        assertNull(e.graceDays)
        assertNull(e.nextDueDate)
        // The issuer's figure is still reported, as before, and the fallback still finds the statement day with it.
        assertEquals(18, est.estimate(card(payBy = 20), emptyList(), issuer(18), d("2026-12-20")).graceDays)
        val fallback = est.estimate(
            card(payBy = 4),
            listOf(reminder(CARD, "2026-10-28", due = "2026-11-04"), reminder(CARD, "2026-11-28", due = "2026-12-04")),
            issuer(20),
            d("2026-12-20"),
        )
        assertEquals(BillingCycleMethod.DUE_DATE_MINUS_GRACE, fallback.method)
        assertEquals(14, fallback.statementDay)
        assertEquals(d("2027-01-04"), fallback.nextDueDate)
        assertEquals(21, fallback.graceDays)
    }

    /** Every statement date of 2027 and 2028 and every pay-by day: the date is the next one with that day of month. */
    @Test
    fun `pay-by date is always the first matching day after the statement`() {
        var s = LocalDate.of(2027, 1, 1)
        while (s.year < 2029) {
            for (p in 1..31) {
                val due = DefaultBillingCycleEstimator.payByDate(s, p)
                val label = "statement $s pay by $p"
                assertTrue(due.isAfter(s), label)
                assertTrue(daysBetween(s, due) in 1..31, label)
                assertEquals(minOf(p, due.lengthOfMonth()), due.dayOfMonth, label)
                var x = s.plusDays(1)
                while (x.isBefore(due)) {
                    assertTrue(x.dayOfMonth != minOf(p, x.lengthOfMonth()), "$label: $x comes first")
                    x = x.plusDays(1)
                }
            }
            s = s.plusDays(1)
        }
    }
}
