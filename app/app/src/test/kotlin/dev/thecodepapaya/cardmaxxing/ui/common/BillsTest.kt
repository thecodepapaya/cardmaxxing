package dev.thecodepapaya.cardmaxxing.ui.common

import dev.thecodepapaya.cardmaxxing.core.model.BillingCycleEstimate
import dev.thecodepapaya.cardmaxxing.core.model.BillingCycleMethod
import dev.thecodepapaya.cardmaxxing.core.model.Instrument
import dev.thecodepapaya.cardmaxxing.core.model.IssuerKeys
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
        val e = Bills.effectiveEstimate(card(), null, issuerGraceDays = null, today = today)!!
        assertEquals(12, e.statementDay)
        assertNull(e.graceDays)
        assertNull(Bills.forecast(card(), emptyList(), e, today)!!.dueDate)
    }

    @Test fun thePayByDayGivesAnExpectedBillItsDate() {
        // Next bill 12 Jan; paid by the 2nd: 2 Feb, 21 days later.
        val c = card(payBy = 2)
        val e = Bills.effectiveEstimate(c, null, issuerGraceDays = null, today = today)!!
        assertEquals(21, e.graceDays)
        assertEquals(LocalDate.of(2027, 2, 2), Bills.forecast(c, emptyList(), e, today)!!.dueDate)
        assertEquals(21, Bills.payByGraceDays(c, 12, today))
        // A pay-by day later in the bill's own month is that month's.
        assertEquals(LocalDate.of(2027, 1, 28), Bills.forecast(card(payBy = 28), emptyList(), Bills.effectiveEstimate(card(payBy = 28), null, null, today)!!, today)!!.dueDate)
        // Clamped to its own month: a bill on 30 Jan paid by the 30th is due on 28 Feb.
        assertEquals(29, Bills.payByGraceDays(card(billDay = 30, payBy = 30), 30, LocalDate.of(2027, 1, 15)))
        assertNull(Bills.payByGraceDays(card(), 12, today))
    }

    @Test fun thePayByDayComesBeforeTheIssuersTypicalDaysAndAfterTheCardsOwnBills() {
        val c = card(payBy = 2)
        // Only the issuer's figure is known: the user's day wins.
        assertEquals(21, Bills.effectiveEstimate(c, null, issuerGraceDays = 18, today = today)!!.graceDays)
        assertEquals(21, Bills.effectiveEstimate(c, stored(c, day = 5, grace = 18, observations = 3), issuerGraceDays = 18, today = today)!!.graceDays)
        // The card's own bills said 20 days: that stands.
        assertEquals(20, Bills.effectiveEstimate(c, stored(c, day = 5, grace = 20, observations = 3), issuerGraceDays = 18, today = today)!!.graceDays)
        // No pay-by day: the issuer's typical days, as before.
        assertEquals(18, Bills.effectiveEstimate(card(), null, issuerGraceDays = 18, today = today)!!.graceDays)
    }

    @Test fun aStoredEstimateIsKeptAndOnlyFilledIn() {
        val c = card(billDay = null, payBy = 2)
        val withGrace = stored(c, day = 12, grace = 20, observations = 3)
        assertSame(withGrace, Bills.effectiveEstimate(c, withGrace, null, today))
        // Made before the pay-by day was set: the day fills the gap.
        assertEquals(21, Bills.effectiveEstimate(c, stored(c, day = 12, grace = null, observations = 3), null, today)!!.graceDays)
        // No bill date at all: nothing to count from.
        val none = stored(c, day = null, grace = null)
        assertSame(none, Bills.effectiveEstimate(c, none, null, today))
        assertNull(Bills.effectiveEstimate(c, null, null, today))
    }

    @Test fun withoutTodayThePayByDayIsLeftToTheStoredEstimate() {
        val c = card(payBy = 2)
        assertNull(Bills.effectiveEstimate(c, null, null)!!.graceDays)
        assertEquals(18, Bills.effectiveEstimate(c, null, 18)!!.graceDays)
    }
}
