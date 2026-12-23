package dev.thecodepapaya.cardmaxxing.core.domain

import dev.thecodepapaya.cardmaxxing.core.domain.TestData.BANK
import dev.thecodepapaya.cardmaxxing.core.domain.TestData.CARD
import dev.thecodepapaya.cardmaxxing.core.domain.TestData.DEBIT
import dev.thecodepapaya.cardmaxxing.core.domain.TestData.d
import dev.thecodepapaya.cardmaxxing.core.domain.TestData.instrument
import dev.thecodepapaya.cardmaxxing.core.domain.TestData.issuer
import dev.thecodepapaya.cardmaxxing.core.domain.TestData.reminder
import dev.thecodepapaya.cardmaxxing.core.domain.TestData.rupees
import dev.thecodepapaya.cardmaxxing.core.domain.TestData.statement
import dev.thecodepapaya.cardmaxxing.core.model.BillingCycleMethod
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentKind
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith

@ExtendWith(ResetTestIds::class)
class BillingCycleEstimatorTest {
    private val est = DefaultBillingCycleEstimator()
    private val card = instrument(CARD)

    @Test
    fun `bank accounts and debit cards have no cycle`() {
        for (i in listOf(instrument(BANK, InstrumentKind.BANK_ACCOUNT, last4 = "987"), instrument(DEBIT, InstrumentKind.DEBIT_CARD))) {
            val e = est.estimate(i, emptyList(), issuer(20), d("2026-12-23"))
            assertEquals(BillingCycleMethod.NONE, e.method)
            assertNull(e.statementDay)
            assertEquals(0.0, e.confidence)
            assertNull(e.nextStatementDate)
        }
    }

    @Test
    fun `no evidence gives NONE but keeps the issuer grace`() {
        val e = est.estimate(card, emptyList(), issuer(18), d("2026-12-23"))
        assertEquals(BillingCycleMethod.NONE, e.method)
        assertEquals(18, e.graceDays)
        assertNull(e.nextDueDate)
    }

    @Test
    fun `statement day from arrival dates tolerates a day or two of drift`() {
        val events = listOf(
            statement(CARD, "2026-07-15"),
            statement(CARD, "2026-08-16"),
            statement(CARD, "2026-09-15"),
            statement(CARD, "2026-10-17"),
            statement(CARD, "2026-11-15"),
            statement(CARD, "2026-12-16"),
        )
        val e = est.estimate(card, events, issuer(20), d("2026-12-23"))
        assertEquals(BillingCycleMethod.STATEMENT_HISTORY, e.method)
        assertEquals(15, e.statementDay)
        assertEquals(6, e.supportingObservations)
        assertEquals(6, e.totalObservations)
        assertEquals(1.0, e.confidence)
        assertEquals(20, e.graceDays)
        assertEquals(d("2027-01-15"), e.nextStatementDate)
        // Last statement date by the cycle is 15 Dec; 15 Dec + 20 = 4 Jan is still ahead.
        assertEquals(d("2027-01-04"), e.nextDueDate)
    }

    @Test
    fun `stated statement date wins over arrival date`() {
        val events = listOf(
            statement(CARD, "2026-10-12", statementDate = "2026-10-08"),
            statement(CARD, "2026-11-12", statementDate = "2026-11-08"),
            statement(CARD, "2026-12-12", statementDate = "2026-12-08"),
        )
        assertEquals(8, est.estimate(card, events, null, d("2026-12-23")).statementDay)
    }

    @Test
    fun `month-end statement day 31 is recognised through February and 30-day months`() {
        val events = listOf(
            statement(CARD, "2025-01-31"),
            statement(CARD, "2025-02-28"),
            statement(CARD, "2025-03-31"),
            statement(CARD, "2025-04-30"),
        )
        val e = est.estimate(card, events, issuer(20), d("2025-05-10"))
        assertEquals(31, e.statementDay)
        assertEquals(4, e.supportingObservations)
        assertEquals(1.0, e.confidence)
        assertEquals(d("2025-05-31"), e.nextStatementDate)
    }

    @Test
    fun `leap February supports day 30 and the next statement clamps to 29 February`() {
        val events = listOf(
            statement(CARD, "2023-12-30"),
            statement(CARD, "2024-01-30"),
            statement(CARD, "2024-02-29"),
        )
        val e = est.estimate(card, events, issuer(20), d("2024-02-20"))
        // Before 29 Feb is observed (events after today are ignored), the two January-ish statements vote for 30.
        assertEquals(30, e.statementDay)
        assertEquals(2, e.totalObservations)
        assertEquals(d("2024-02-29"), e.nextStatementDate)

        val later = est.estimate(card, events, issuer(20), d("2024-02-29"))
        assertEquals(30, later.statementDay)
        assertEquals(3, later.supportingObservations)
        assertEquals(d("2024-02-29"), later.nextStatementDate)
        assertEquals(d("2024-03-20"), later.nextDueDate)
    }

    @Test
    fun `common-year February with statement day 29 clamps to the 28th`() {
        val events = listOf(statement(CARD, "2025-01-29"), statement(CARD, "2025-02-28"), statement(CARD, "2025-03-29"))
        val e = est.estimate(card, events, null, d("2025-04-01"))
        assertEquals(29, e.statementDay)
        assertEquals(3, e.supportingObservations)
        assertEquals(d("2025-04-29"), e.nextStatementDate)
    }

    @Test
    fun `duplicate statement SMS within three days count once`() {
        val events = listOf(
            statement(CARD, "2026-10-15"),
            statement(CARD, "2026-10-17"),
            statement(CARD, "2026-11-15"),
            statement(CARD, "2026-11-18"),
            statement(CARD, "2026-12-15"),
        )
        val e = est.estimate(card, events, null, d("2026-12-23"))
        assertEquals(3, e.totalObservations)
        assertEquals(3, e.supportingObservations)
    }

    @Test
    fun `confidence rises with the number of observed cycles`() {
        val one = est.estimate(card, listOf(statement(CARD, "2026-12-15")), null, d("2026-12-23"))
        val two = est.estimate(card, listOf(statement(CARD, "2026-11-15"), statement(CARD, "2026-12-15")), null, d("2026-12-23"))
        assertEquals(1.0 / 3.0, one.confidence, 1e-9)
        assertEquals(2.0 / 3.0, two.confidence, 1e-9)
        val outlier = est.estimate(
            card,
            listOf("2026-07-15", "2026-08-15", "2026-09-25", "2026-10-15", "2026-11-15", "2026-12-15").map { statement(CARD, it) },
            null,
            d("2026-12-23"),
        )
        assertEquals(15, outlier.statementDay)
        assertEquals(5.0 / 6.0, outlier.confidence, 1e-9)
    }

    @Test
    fun `only the twelve most recent observations vote`() {
        // 4 old statements on the 5th, then 12 on the 20th: the old ones fall out entirely.
        val old = listOf("2024-01-05", "2024-02-05", "2024-03-05", "2024-04-05")
        val recent = (1..12).map { m -> "2025-%02d-20".format(m) }
        val e = est.estimate(card, (old + recent).map { statement(CARD, it) }, null, d("2025-12-25"))
        assertEquals(20, e.statementDay)
        assertEquals(12, e.totalObservations)
        assertEquals(1.0, e.confidence)
    }

    @Test
    fun `ties go to the smaller total distance, then the smaller day`() {
        // 10 and 14: only day 12 is within two days of both.
        val e = est.estimate(card, listOf(statement(CARD, "2026-11-10"), statement(CARD, "2026-12-14")), null, d("2026-12-23"))
        assertEquals(12, e.statementDay)
        assertEquals(2, e.supportingObservations)
        // 10 and 11: days 9 to 12 are supported by both; 10 and 11 have the smallest distance (1); 10 is smaller.
        val f = est.estimate(card, listOf(statement(CARD, "2026-11-10"), statement(CARD, "2026-12-11")), null, d("2026-12-23"))
        assertEquals(10, f.statementDay)
    }

    @Test
    fun `fallback from due reminders minus issuer grace days`() {
        val events = listOf(
            reminder(CARD, "2026-10-01", due = "2026-10-05"),
            reminder(CARD, "2026-10-02", due = "2026-10-05"),
            reminder(CARD, "2026-10-31", due = "2026-11-04"),
            reminder(CARD, "2026-12-01", due = "2026-12-05"),
        )
        val e = est.estimate(card, events, issuer(20), d("2026-12-23"))
        assertEquals(BillingCycleMethod.DUE_DATE_MINUS_GRACE, e.method)
        assertEquals(15, e.statementDay)
        assertEquals(3, e.totalObservations)
        assertEquals(0.5, e.confidence, 1e-9)
        assertEquals(20, e.graceDays)
        assertEquals(d("2027-01-04"), e.nextDueDate)
    }

    @Test
    fun `fallback needs issuer grace days`() {
        val events = listOf(reminder(CARD, "2026-12-01", due = "2027-01-05"))
        val e = est.estimate(card, events, issuer(null), d("2026-12-23"))
        assertEquals(BillingCycleMethod.NONE, e.method)
        assertEquals(d("2027-01-05"), e.nextDueDate)
    }

    @Test
    fun `manual override always wins`() {
        val events = listOf(statement(CARD, "2026-11-15"), statement(CARD, "2026-12-15"))
        val e = est.estimate(instrument(CARD, override = 3), events, issuer(20), d("2026-12-23"))
        assertEquals(BillingCycleMethod.USER_OVERRIDE, e.method)
        assertEquals(3, e.statementDay)
        assertEquals(1.0, e.confidence)
        assertEquals(0, e.supportingObservations)
        assertEquals(2, e.totalObservations)
        assertEquals(d("2027-01-03"), e.nextStatementDate)
    }

    @Test
    fun `grace days are the most common stated gap, ties to the smaller`() {
        val gaps = listOf(
            statement(CARD, "2026-09-15", statementDate = "2026-09-15", due = "2026-10-05"),
            statement(CARD, "2026-10-15", statementDate = "2026-10-15", due = "2026-11-03"),
            statement(CARD, "2026-11-15", statementDate = "2026-11-15", due = "2026-12-05"),
        )
        assertEquals(20, est.estimate(card, gaps, issuer(15), d("2026-12-01")).graceDays)
        assertEquals(19, est.estimate(card, gaps.take(2), issuer(15), d("2026-12-01")).graceDays)
        // Stated future due date wins for nextDueDate.
        assertEquals(d("2026-12-05"), est.estimate(card, gaps, issuer(15), d("2026-12-01")).nextDueDate)
    }

    @Test
    fun `next due date rolls to the next cycle when the last one has passed`() {
        val events = listOf(
            statement(CARD, "2026-11-15", statementDate = "2026-11-15", due = "2026-12-05", total = rupees(1)),
            statement(CARD, "2026-12-15", statementDate = "2026-12-15", due = "2027-01-04", total = rupees(1)),
        )
        val e = est.estimate(card, events, null, d("2027-01-10"))
        assertEquals(d("2027-01-15"), e.nextStatementDate)
        assertEquals(d("2027-02-04"), e.nextDueDate)
    }

    @Test
    fun `events after today are ignored`() {
        val events = listOf(statement(CARD, "2026-12-15"), statement(CARD, "2027-01-28"))
        val e = est.estimate(card, events, null, d("2026-12-23"))
        assertEquals(1, e.totalObservations)
        assertEquals(15, e.statementDay)
    }
}
