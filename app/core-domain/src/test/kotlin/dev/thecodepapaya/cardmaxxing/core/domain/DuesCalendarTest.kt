package dev.thecodepapaya.cardmaxxing.core.domain

import dev.thecodepapaya.cardmaxxing.core.domain.TestData.BANK
import dev.thecodepapaya.cardmaxxing.core.domain.TestData.CARD
import dev.thecodepapaya.cardmaxxing.core.domain.TestData.CARD2
import dev.thecodepapaya.cardmaxxing.core.domain.TestData.d
import dev.thecodepapaya.cardmaxxing.core.domain.TestData.instrument
import dev.thecodepapaya.cardmaxxing.core.domain.TestData.issuer
import dev.thecodepapaya.cardmaxxing.core.domain.TestData.payment
import dev.thecodepapaya.cardmaxxing.core.domain.TestData.reminder
import dev.thecodepapaya.cardmaxxing.core.domain.TestData.rupees
import dev.thecodepapaya.cardmaxxing.core.domain.TestData.spend
import dev.thecodepapaya.cardmaxxing.core.domain.TestData.statement
import dev.thecodepapaya.cardmaxxing.core.model.EventId
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentKind
import dev.thecodepapaya.cardmaxxing.core.model.Paise
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith

@ExtendWith(ResetTestIds::class)
class DuesCalendarTest {
    private val estimator = DefaultBillingCycleEstimator()

    @Test
    fun `paid, minimum paid and predicted bills`() {
        val card = instrument(CARD)
        val events = listOf(
            statement(CARD, "2026-11-15", statementDate = "2026-11-15", due = "2026-12-05", total = rupees(10000), minimum = rupees(500)),
            payment(CARD, "2026-12-01", rupees(10000)),
            statement(CARD, "2026-12-15", statementDate = "2026-12-15", due = "2027-01-04", total = rupees(3000), minimum = rupees(200)),
            payment(CARD, "2026-12-20", rupees(200)),
            spend(CARD, "2026-12-21", rupees(450)),
        )
        val today = d("2026-12-23")
        val est = estimator.estimate(card, events, null, today)
        val dues = DuesCalendar.forInstrument(card, events, est, today)
        assertEquals(listOf(d("2026-12-05"), d("2027-01-04"), d("2027-02-04")), dues.map { it.dueDate })
        assertEquals(listOf(DueStatus.PAID, DueStatus.MINIMUM_PAID, DueStatus.PREDICTED), dues.map { it.status })
        assertEquals(rupees(10000), dues[0].paid)
        assertEquals(rupees(200), dues[1].paid)
        assertEquals(d("2027-01-15"), dues[2].statementDate)
        assertEquals(rupees(2800 + 450), dues[2].totalDue)
        assertFalse(dues[2].dueDateStated)
        assertTrue(dues[2].sourceEventIds.isEmpty())
    }

    @Test
    fun `a payment between the statement date and a late SMS with no stated date pays the new bill`() {
        // Statement day 15. The 15 Mar statement SMS states no date and arrives on 17 Mar; the 16 Mar payment is for it.
        val card = instrument(CARD, override = 15)
        val events = listOf(
            statement(CARD, "2027-02-15", due = "2027-03-07", total = rupees(1000), minimum = rupees(100)),
            payment(CARD, "2027-03-01", rupees(1000)),
            payment(CARD, "2027-03-16", rupees(3000)),
            statement(CARD, "2027-03-17", due = "2027-04-04", total = rupees(3000), minimum = rupees(150)),
        )
        val today = d("2027-03-20")
        val dues = DuesCalendar.forInstrument(card, events, estimator.estimate(card, events, issuer(20), today), today)
        val observed = dues.filter { it.status != DueStatus.PREDICTED }
        assertEquals(listOf(d("2027-02-15"), d("2027-03-15")), observed.map { it.statementDate })
        assertEquals(listOf(rupees(1000), rupees(3000)), observed.map { it.paid })
        assertEquals(listOf(DueStatus.PAID, DueStatus.PAID), observed.map { it.status })
    }

    @Test
    fun `overdue when the minimum was not paid by the due date`() {
        val card = instrument(CARD)
        val events = listOf(
            statement(CARD, "2026-10-15", due = "2026-11-04", total = rupees(5000), minimum = rupees(250)),
            payment(CARD, "2026-11-06", rupees(1000)),
        )
        val e = DuesCalendar.forInstrument(card, events, null, d("2026-11-10")).single()
        assertEquals(DueStatus.OVERDUE, e.status)
        assertEquals(rupees(1000), e.paid)
        assertEquals(Paise.ZERO, e.paidByDueDate)
    }

    @Test
    fun `minimum paid on time stays minimum paid after the due date`() {
        val card = instrument(CARD)
        val events = listOf(
            statement(CARD, "2026-10-15", due = "2026-11-04", total = rupees(5000), minimum = rupees(250)),
            payment(CARD, "2026-11-03", rupees(300)),
        )
        assertEquals(DueStatus.MINIMUM_PAID, DuesCalendar.forInstrument(card, events, null, d("2026-11-10")).single().status)
    }

    @Test
    fun `a payment before the statement SMS belongs to the previous bill`() {
        val card = instrument(CARD)
        val events = listOf(
            statement(CARD, "2026-11-15", due = "2026-12-05", total = rupees(100), id = "s1"),
            payment(CARD, "2026-12-15", rupees(100), time = "08:00"),
            statement(CARD, "2026-12-15", due = "2027-01-04", total = rupees(700), id = "s2", time = "09:00"),
            payment(CARD, "2026-12-15", rupees(700), time = "18:00"),
        )
        val dues = DuesCalendar.forInstrument(card, events, null, d("2026-12-23"))
        assertEquals(listOf(DueStatus.PAID, DueStatus.PAID), dues.map { it.status })
        assertEquals(listOf(rupees(100), rupees(700)), dues.map { it.paid })
        assertEquals(Paise.ZERO, dues[0].paidByDueDate)
    }

    @Test
    fun `a reminder fills in a statement that gave no due date or amounts`() {
        val card = instrument(CARD)
        val events = listOf(
            statement(CARD, "2026-12-15", id = "s"),
            reminder(CARD, "2026-12-30", due = "2027-01-04", total = rupees(3000), minimum = rupees(200), id = "r"),
        )
        val e = DuesCalendar.forInstrument(card, events, null, d("2026-12-31")).single()
        assertEquals(d("2027-01-04"), e.dueDate)
        assertTrue(e.dueDateStated)
        assertEquals(rupees(3000), e.totalDue)
        assertEquals(rupees(200), e.minimumDue)
        assertEquals(listOf(EventId("s"), EventId("r")), e.sourceEventIds)
        assertEquals(DueStatus.UPCOMING, e.status)
    }

    @Test
    fun `a reminder whose statement was missed still makes a bill`() {
        val card = instrument(CARD)
        val events = listOf(
            payment(CARD, "2026-12-10", rupees(1)), // before the window: belongs to nothing
            payment(CARD, "2026-12-20", rupees(3000)),
            reminder(CARD, "2026-12-30", due = "2027-01-04", total = rupees(3000)),
        )
        val est = estimator.estimate(card, events, issuer(20), d("2026-12-31"))
        val dues = DuesCalendar.forInstrument(card, events, est, d("2026-12-31"))
        val e = dues.first()
        assertEquals(DueStatus.PAID, e.status)
        assertEquals(rupees(3000), e.paid)
        assertEquals(null, e.statementDate)
    }

    @Test
    fun `nothing due and payment seen without an amount`() {
        val card = instrument(CARD)
        val zero = listOf(statement(CARD, "2026-12-15", due = "2027-01-04", total = Paise.ZERO))
        assertEquals(DueStatus.NOTHING_DUE, DuesCalendar.forInstrument(card, zero, null, d("2026-12-23")).single().status)
        val unknown = listOf(statement(CARD, "2026-12-15", due = "2027-01-04"), payment(CARD, "2026-12-18", rupees(10)))
        assertEquals(DueStatus.PAYMENT_SEEN, DuesCalendar.forInstrument(card, unknown, null, d("2026-12-23")).single().status)
    }

    @Test
    fun `a statement without due date is placed by grace days, or left out without them`() {
        val card = instrument(CARD)
        val events = listOf(statement(CARD, "2026-12-15", total = rupees(10)))
        assertTrue(DuesCalendar.forInstrument(card, events, null, d("2026-12-23")).isEmpty())
        val est = estimator.estimate(card, events, issuer(18), d("2026-12-23"))
        val e = DuesCalendar.forInstrument(card, events, est, d("2026-12-23")).first()
        assertEquals(d("2027-01-02"), e.dueDate)
        assertFalse(e.dueDateStated)
    }

    @Test
    fun `calendar across cards is ordered by due date and skips bank accounts and archived cards`() {
        val instruments = listOf(
            instrument(CARD),
            instrument(CARD2, last4 = "5678"),
            instrument(BANK, InstrumentKind.BANK_ACCOUNT, last4 = "987"),
        )
        val events = listOf(
            statement(CARD, "2026-12-15", due = "2027-01-04", total = rupees(1)),
            statement(CARD2, "2026-12-05", due = "2026-12-25", total = rupees(1)),
        )
        val all = DuesCalendar.build(instruments, events, emptyMap(), d("2026-12-23"))
        assertEquals(listOf(CARD2, CARD), all.map { it.instrumentId })
        val archived = DuesCalendar.build(listOf(instrument(CARD, archived = true)), events, emptyMap(), d("2026-12-23"))
        assertTrue(archived.isEmpty())
    }

    @Test
    fun `status rules`() {
        val due = d("2027-01-04")
        fun s(total: Long?, min: Long?, paid: Long, byDue: Long, today: String) =
            DuesCalendar.status(total?.let(::Paise), min?.let(::Paise), Paise(paid), Paise(byDue), due, d(today))
        assertEquals(DueStatus.UPCOMING, s(100, 10, 0, 0, "2027-01-04"))
        assertEquals(DueStatus.PARTIALLY_PAID, s(100, 10, 5, 5, "2027-01-01"))
        assertEquals(DueStatus.MINIMUM_PAID, s(100, 10, 10, 10, "2027-01-01"))
        assertEquals(DueStatus.PAID, s(100, 10, 100, 0, "2027-02-01"))
        assertEquals(DueStatus.OVERDUE, s(100, 10, 5, 5, "2027-01-05"))
        assertEquals(DueStatus.OVERDUE, s(100, null, 50, 50, "2027-01-05"))
        assertEquals(DueStatus.OVERDUE, s(null, null, 0, 0, "2027-01-05"))
        assertEquals(DueStatus.PAYMENT_SEEN, s(null, null, 1, 0, "2027-01-05"))
        assertEquals(DueStatus.NOTHING_DUE, s(-500, null, 0, 0, "2027-01-05"))
    }
}
