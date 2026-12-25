package dev.thecodepapaya.cardmaxxing.ui.common

import dev.thecodepapaya.cardmaxxing.core.domain.DomainDates
import dev.thecodepapaya.cardmaxxing.core.domain.DueStatus
import dev.thecodepapaya.cardmaxxing.core.model.BillingCycleEstimate
import dev.thecodepapaya.cardmaxxing.core.model.BillingCycleMethod
import dev.thecodepapaya.cardmaxxing.core.model.Event
import dev.thecodepapaya.cardmaxxing.core.model.EventId
import dev.thecodepapaya.cardmaxxing.core.model.EventSource
import dev.thecodepapaya.cardmaxxing.core.model.Instrument
import dev.thecodepapaya.cardmaxxing.core.model.IssuerKeys
import dev.thecodepapaya.cardmaxxing.core.model.Paise
import dev.thecodepapaya.cardmaxxing.core.model.Rail
import dev.thecodepapaya.cardmaxxing.core.model.Spend
import dev.thecodepapaya.cardmaxxing.core.model.StatementGenerated
import dev.thecodepapaya.cardmaxxing.core.model.serialization.INDIA
import dev.thecodepapaya.cardmaxxing.ui.preview.FakeData
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

/**
 * The grace days behind an expected bill's pay-by date (phone-data-model 8.3, rule 8): the card's own statements, then
 * the user's pay-by day, then the issuer's typical days, and nothing assumed for a bank the list does not know.
 */
class BillsTest {
    private val today = LocalDate.of(2026, 12, 23)

    /** A credit card of a bank the list does not have, with no bill seen yet. */
    private fun card(billDay: Int? = 12, payBy: Int? = null): Instrument =
        FakeData.instruments.first { it.id == FakeData.NEW_CARD }
            .copy(issuerId = IssuerKeys.forTypedBank("Tidewater"), bankName = "Tidewater", unlisted = true, statementDayOverride = billDay, dueDayOverride = payBy)

    private fun stored(card: Instrument, day: Int?, grace: Int?, observations: Int = 0) = BillingCycleEstimate(
        instrumentId = card.id, statementDay = day, method = if (day == null) BillingCycleMethod.NONE else BillingCycleMethod.STATEMENT_HISTORY,
        confidence = 0.8, supportingObservations = observations, totalObservations = observations, graceDays = grace,
        nextStatementDate = null, nextDueDate = null,
    )

    @Test fun noPayByDayAndNoListedBankMeansNoDateIsAssumed() {
        val e = Bills.effectiveEstimate(card(), null, issuerGraceDays = null)!!
        assertEquals(12, e.statementDay)
        assertNull(e.graceDays)
        assertNull(Bills.forecast(card(), emptyList(), e, today)!!.dueDate)
    }

    private fun statement(id: String, on: LocalDate, statementDate: LocalDate? = on, due: LocalDate? = null, total: Long? = 100_000) = StatementGenerated(
        id = EventId(id), instrumentId = card().id, occurredAt = on.atTime(12, 0).atZone(INDIA).toInstant(), source = EventSource.Manual,
        statementDate = statementDate, dueDate = due, totalDue = total?.let(::Paise), minimumDue = null,
    )

    private fun spend(id: String, on: LocalDate) = Spend(
        id = EventId(id), instrumentId = card().id, occurredAt = on.atTime(12, 0).atZone(INDIA).toInstant(), source = EventSource.Manual,
        amount = Paise(50_000), rail = Rail.OTHER, merchantRaw = "GREENLEAF", merchantKey = "greenleaf", category = null, upiRef = null, balanceAfter = null,
    )

    /** What every screen shows: the bill with its due date. */
    private fun due(c: Instrument, events: List<Event>, on: LocalDate, estimate: BillingCycleEstimate? = null, issuerGraceDays: Int? = null) =
        Bills.currentDue(c, events, Bills.effectiveEstimate(c, estimate, issuerGraceDays), on)

    @Test fun aBillIsDueOnThePayByDayAfterItselfNotAfterTheNextOne() {
        // The bill of 12 Feb, seen on 20 Feb, paid by the 2nd: 2 March. Counted from the next bill it was 5 March.
        val bill = due(card(payBy = 2), listOf(statement("s", d(2, 12))), d(2, 20))!!
        assertEquals(d(2, 12), bill.statementDate)
        assertEquals(d(3, 2), bill.dueDate)
        assertEquals(DueStatus.UPCOMING, bill.status)
        // The status follows the right date: not late on the day itself, late the day after.
        assertEquals(DueStatus.UPCOMING, due(card(payBy = 2), listOf(statement("s", d(2, 12))), d(3, 2))!!.status)
        assertEquals(DueStatus.OVERDUE, due(card(payBy = 2), listOf(statement("s", d(2, 12))), d(3, 3))!!.status)
    }

    @Test fun theExpectedBillHasThePayByDayAfterIt() {
        val c = card(payBy = 2)
        val e = Bills.effectiveEstimate(c, null, issuerGraceDays = null)
        assertEquals(LocalDate.of(2027, 2, 2), Bills.forecast(c, emptyList(), e, today)!!.dueDate)
        // A pay-by day later in the bill's own month is that month's.
        val later = card(payBy = 28)
        assertEquals(LocalDate.of(2027, 1, 28), Bills.forecast(later, emptyList(), Bills.effectiveEstimate(later, null, null), today)!!.dueDate)
        val expected = due(c, listOf(spend("x", d(2, 5))), d(2, 8))!!
        assertEquals(DueStatus.PREDICTED, expected.status)
        assertEquals(d(2, 12), expected.statementDate)
        assertEquals(d(3, 2), expected.dueDate)
    }

    @Test fun everyBillOfEveryMonthIsDueOnThePayByDay() {
        for (payBy in 1..31) for (billDay in listOf(1, 12, 28, 30, 31)) {
            var on = d(1, 3)
            while (on.year == 2027) {
                val billed = DomainDates.lastStatementDateOnOrBefore(on, billDay)
                val bill = due(card(billDay = billDay, payBy = payBy), listOf(statement("s", billed)), on)
                val want = generateSequence(billed.plusDays(1)) { it.plusDays(1) }.first { it.dayOfMonth == minOf(payBy, it.lengthOfMonth()) }
                assertEquals("bill $billed, pay by $payBy, on $on", want, bill?.dueDate)
                on = on.plusDays(9)
            }
        }
    }

    @Test fun aShortMonthUsesItsLastDay() {
        assertEquals(LocalDate.of(2027, 2, 28), Bills.payByDate(LocalDate.of(2027, 1, 30), 30))
        assertEquals(LocalDate.of(2028, 2, 29), Bills.payByDate(LocalDate.of(2028, 1, 31), 31))
        assertEquals(LocalDate.of(2027, 3, 31), Bills.payByDate(LocalDate.of(2027, 2, 28), 31))
    }

    @Test fun aSeenBillIsDatedEvenWithNoBillDay() {
        val c = card(billDay = null, payBy = 2)
        assertEquals(d(3, 2), due(c, listOf(statement("s", d(2, 12))), d(2, 20), stored(c, day = null, grace = null))!!.dueDate)
        assertEquals(d(3, 2), due(c, listOf(statement("s", d(2, 12))), d(2, 20))!!.dueDate)
    }

    @Test fun thePayByDayComesAfterWhatTheBankSaidAndBeforeTheIssuersTypicalDays() {
        val c = card(payBy = 2)
        // The bank stated this bill's date.
        assertEquals(d(3, 4), due(c, listOf(statement("s", d(2, 12), due = d(3, 4))), d(2, 20), issuerGraceDays = 18)!!.dueDate)
        // It stated an earlier one, 20 days: this card's bills have their own days, and those stand.
        val events = listOf(statement("s1", d(1, 12), due = d(2, 1)), statement("s2", d(2, 12)))
        assertEquals(d(3, 4), due(c, events, d(2, 20), stored(c, day = 12, grace = 20, observations = 2), issuerGraceDays = 18)!!.dueDate)
        // Only the issuer's figure is known: the user's day wins.
        assertEquals(d(3, 2), due(c, listOf(statement("s", d(2, 12))), d(2, 20), issuerGraceDays = 18)!!.dueDate)
        assertEquals(d(3, 2), due(c, listOf(statement("s", d(2, 12))), d(2, 20), stored(c, day = 12, grace = 28, observations = 1))!!.dueDate)
        // No pay-by day: the issuer's typical days.
        assertEquals(d(3, 2), due(card(), listOf(statement("s", d(2, 12))), d(2, 20), issuerGraceDays = 18)!!.dueDate)
        assertEquals(18, Bills.effectiveEstimate(card(), null, issuerGraceDays = 18)!!.graceDays)
    }

    @Test fun nothingToBillIsNoExpectedBill() {
        assertNull(due(card(payBy = 2), emptyList(), today))
        assertNull(due(card(), emptyList(), today, issuerGraceDays = 18))
        assertEquals(Paise(50_000), due(card(payBy = 2), listOf(spend("x", today)), today)!!.totalDue)
    }

    @Test fun aStoredEstimateIsKept() {
        val c = card(billDay = null, payBy = 2)
        val withGrace = stored(c, day = 12, grace = 20, observations = 3)
        assertSame(withGrace, Bills.effectiveEstimate(c, withGrace, null))
        assertNull(Bills.effectiveEstimate(c, null, null))
    }

    /** A date in 2027, when February has 28 days. */
    private fun d(month: Int, day: Int) = LocalDate.of(2027, month, day)
}
