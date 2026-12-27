package dev.thecodepapaya.cardmaxxing.core.domain

import dev.thecodepapaya.cardmaxxing.core.domain.TestData.BANK
import dev.thecodepapaya.cardmaxxing.core.domain.TestData.CARD
import dev.thecodepapaya.cardmaxxing.core.domain.TestData.DEBIT
import dev.thecodepapaya.cardmaxxing.core.domain.TestData.at
import dev.thecodepapaya.cardmaxxing.core.domain.TestData.balance
import dev.thecodepapaya.cardmaxxing.core.domain.TestData.fee
import dev.thecodepapaya.cardmaxxing.core.domain.TestData.instrument
import dev.thecodepapaya.cardmaxxing.core.domain.TestData.payment
import dev.thecodepapaya.cardmaxxing.core.domain.TestData.refund
import dev.thecodepapaya.cardmaxxing.core.domain.TestData.rupees
import dev.thecodepapaya.cardmaxxing.core.domain.TestData.spend
import dev.thecodepapaya.cardmaxxing.core.model.BalanceBasis
import dev.thecodepapaya.cardmaxxing.core.model.BalanceKind
import dev.thecodepapaya.cardmaxxing.core.model.BalanceReading
import dev.thecodepapaya.cardmaxxing.core.model.EventId
import dev.thecodepapaya.cardmaxxing.core.model.EventSource
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentKind
import dev.thecodepapaya.cardmaxxing.core.model.ParserVersion
import dev.thecodepapaya.cardmaxxing.core.model.Rail
import dev.thecodepapaya.cardmaxxing.core.model.RawSmsId
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith

@ExtendWith(ResetTestIds::class)
class BalanceTrackerTest {
    private val tracker = DefaultBalanceTracker()

    @Test
    fun `no reading means no estimate`() {
        assertNull(tracker.estimate(BANK, BalanceKind.AVAILABLE_BALANCE, listOf(spend(BANK, "2026-12-01", rupees(5)))))
    }

    @Test
    fun `observed when nothing happened since the reading`() {
        val events = listOf(
            spend(BANK, "2026-12-01", rupees(5)),
            balance(BANK, "2026-12-02", BalanceKind.AVAILABLE_BALANCE, rupees(10000), id = "b1"),
        )
        val e = tracker.estimate(BANK, BalanceKind.AVAILABLE_BALANCE, events)!!
        assertEquals(rupees(10000), e.amount)
        assertEquals(BalanceBasis.OBSERVED, e.basis)
        assertEquals(0, e.eventsApplied)
        assertEquals(at("2026-12-02"), e.anchor.observedAt)
        assertEquals(EventId("b1"), e.anchor.sourceEventId)
    }

    @Test
    fun `bank account estimate runs forward from the anchor`() {
        val events = listOf(
            balance(BANK, "2026-12-02", BalanceKind.AVAILABLE_BALANCE, rupees(10000)),
            spend(BANK, "2026-12-03", rupees(1500), rail = Rail.UPI),
            refund(BANK, "2026-12-04", rupees(200), rail = Rail.UPI, reversal = true),
            payment(BANK, "2026-12-05", rupees(50000)),
            fee(BANK, "2026-12-06", rupees(118)),
        )
        val e = tracker.estimate(BANK, BalanceKind.AVAILABLE_BALANCE, events.shuffled(java.util.Random(7)))!!
        assertEquals(rupees(10000 - 1500 + 200 + 50000 - 118), e.amount)
        assertEquals(BalanceBasis.ESTIMATED, e.basis)
        assertEquals(4, e.eventsApplied)
        assertEquals(at("2026-12-02"), e.anchor.observedAt)
    }

    @Test
    fun `a transaction SMS carrying a balance is the anchor, its own amount not applied again`() {
        val events = listOf(
            balance(BANK, "2026-12-01", BalanceKind.AVAILABLE_BALANCE, rupees(10000)),
            spend(BANK, "2026-12-03", rupees(1500), balanceAfter = BalanceReading(BalanceKind.AVAILABLE_BALANCE, rupees(8400))),
        )
        val e = tracker.estimate(BANK, BalanceKind.AVAILABLE_BALANCE, events)!!
        assertEquals(rupees(8400), e.amount)
        assertEquals(BalanceBasis.OBSERVED, e.basis)
    }

    @Test
    fun `a disagreeing reading quietly becomes the new anchor`() {
        val events = listOf(
            balance(BANK, "2026-12-01", BalanceKind.AVAILABLE_BALANCE, rupees(10000)),
            spend(BANK, "2026-12-02", rupees(1000)),
            // Running total says 9000; the bank says 7000 (an SMS was missed). The bank wins, no alert.
            balance(BANK, "2026-12-03", BalanceKind.AVAILABLE_BALANCE, rupees(7000)),
            spend(BANK, "2026-12-04", rupees(500)),
        )
        val e = tracker.estimate(BANK, BalanceKind.AVAILABLE_BALANCE, events)!!
        assertEquals(rupees(6500), e.amount)
        assertEquals(at("2026-12-03"), e.anchor.observedAt)
        assertEquals(1, e.eventsApplied)
    }

    @Test
    fun `credit card tracks available limit and outstanding in opposite directions`() {
        val events = listOf(
            balance(CARD, "2026-12-01", BalanceKind.AVAILABLE_CREDIT_LIMIT, rupees(80000)),
            balance(CARD, "2026-12-01", BalanceKind.OUTSTANDING, rupees(20000), time = "12:01"),
            spend(CARD, "2026-12-02", rupees(3000)),
            refund(CARD, "2026-12-03", rupees(1000)),
            payment(CARD, "2026-12-04", rupees(20000)),
            fee(CARD, "2026-12-05", rupees(500)),
        )
        val limit = tracker.estimate(CARD, BalanceKind.AVAILABLE_CREDIT_LIMIT, events)!!
        val outstanding = tracker.estimate(CARD, BalanceKind.OUTSTANDING, events)!!
        // The 12:01 outstanding reading is after the limit reading but moves no money, so it is not a delta.
        assertEquals(rupees(80000 - 3000 + 1000 + 20000 - 500), limit.amount)
        assertEquals(4, limit.eventsApplied)
        assertEquals(rupees(20000 + 3000 - 1000 - 20000 + 500), outstanding.amount)
        assertEquals(4, outstanding.eventsApplied)
    }

    @Test
    fun `no floor at zero`() {
        val events = listOf(
            balance(BANK, "2026-12-01", BalanceKind.AVAILABLE_BALANCE, rupees(100)),
            spend(BANK, "2026-12-02", rupees(300)),
        )
        assertEquals(rupees(-200), tracker.estimate(BANK, BalanceKind.AVAILABLE_BALANCE, events)!!.amount)
    }

    @Test
    fun `of one instant the message that arrived last wins, whatever the ids and the order of the list`() {
        fun arrived(time: String) = EventSource.Sms(RawSmsId("0".repeat(64)), ParserVersion(1, 1), at("2026-12-02", time))
        fun limit(r: Long) = BalanceReading(BalanceKind.AVAILABLE_CREDIT_LIMIT, rupees(r))
        val events = listOf(
            spend(CARD, "2026-12-01", rupees(300), id = "c", balanceAfter = limit(9_700)).copy(source = arrived("08:00")),
            spend(CARD, "2026-12-01", rupees(200), id = "a", balanceAfter = limit(9_500)).copy(source = arrived("08:05")),
            // No reading of its own, and the last of all: it is applied on top of the newest reading.
            spend(CARD, "2026-12-01", rupees(50), id = "b").copy(source = arrived("08:10")),
        )
        for (order in listOf(events, events.reversed(), events.shuffled(java.util.Random(3)))) {
            val e = tracker.estimate(CARD, BalanceKind.AVAILABLE_CREDIT_LIMIT, order)!!
            assertEquals(EventId("a"), e.anchor.sourceEventId)
            assertEquals(rupees(9_450), e.amount)
        }
    }

    private fun arrived(time: String) = EventSource.Sms(RawSmsId("0".repeat(64)), ParserVersion(1, 1), at("2026-12-02", time))
    private fun left(r: Long) = BalanceReading(BalanceKind.AVAILABLE_BALANCE, rupees(r))
    private fun estimate(events: List<dev.thecodepapaya.cardmaxxing.core.model.Event>) =
        listOf(events, events.reversed()).map { tracker.estimate(BANK, BalanceKind.AVAILABLE_BALANCE, it)!!.amount }.distinct().single()

    @Test
    fun `messages of one burst are ordered by how their balances chain`() {
        // 1,000 before: -10, +500, +250. The last credit's message arrived first, the debit's last.
        val burst = listOf(
            payment(BANK, "2026-12-02", rupees(250), id = "c", balanceAfter = left(1_740)).copy(source = arrived("08:00:01")),
            payment(BANK, "2026-12-02", rupees(500), id = "b", balanceAfter = left(1_490)).copy(source = arrived("08:00:02")),
            spend(BANK, "2026-12-02", rupees(10), id = "a", balanceAfter = left(990)).copy(source = arrived("08:00:02")),
        )
        assertEquals(rupees(1_740), estimate(burst))
        // A message about something else in between, or one of another account, changes nothing.
        val between = balance(BANK, "2026-12-02", BalanceKind.OUTSTANDING, rupees(5), id = "bb").copy(source = arrived("08:00:02"))
        val elsewhere = payment(CARD, "2026-12-02", rupees(500), id = "x", balanceAfter = left(990)).copy(source = arrived("08:00:02"))
        assertEquals(rupees(1_740), estimate(burst + between + elsewhere))
        // What came later is applied on top of the end of the chain.
        val later = spend(BANK, "2026-12-03", rupees(40)).copy(source = arrived("09:00"))
        assertEquals(rupees(1_700), estimate(burst + later))
    }

    @Test
    fun `a burst that does not join in exactly one chain keeps the order of arrival`() {
        val credit = payment(BANK, "2026-12-02", rupees(250), id = "b", balanceAfter = left(1_240)).copy(source = arrived("08:00:01"))
        val debit = spend(BANK, "2026-12-02", rupees(10), id = "a", balanceAfter = left(990)).copy(source = arrived("08:00:02"))
        assertEquals(rupees(1_240), estimate(listOf(credit, debit)), "they join")
        assertEquals(rupees(995), estimate(listOf(credit, debit.copy(balanceAfter = left(995)))), "a figure that joins nothing")
        assertEquals(rupees(1_230), estimate(listOf(credit, debit.copy(balanceAfter = null))), "one that prints no balance")
        // Back where it began: every message has one before it, so none is first.
        val back = payment(BANK, "2026-12-02", rupees(10), id = "d", balanceAfter = left(1_000)).copy(source = arrived("08:00:01"))
        assertEquals(rupees(990), estimate(listOf(back, debit)), "a circle")
        assertEquals(rupees(990), estimate(listOf(credit, debit.copy(source = arrived("08:01")))), "no burst")
    }

    @Test
    fun `same instant and no arrival orders by id`() {
        val events = listOf(
            balance(BANK, "2026-12-01", BalanceKind.AVAILABLE_BALANCE, rupees(100), id = "b"),
            balance(BANK, "2026-12-01", BalanceKind.AVAILABLE_BALANCE, rupees(200), id = "a"),
        )
        assertEquals(rupees(100), tracker.estimate(BANK, BalanceKind.AVAILABLE_BALANCE, events)!!.amount)
    }

    @Test
    fun `re-emitted readings from deduplicated events are used`() {
        val instruments = listOf(instrument(CARD), instrument(BANK, InstrumentKind.BANK_ACCOUNT, last4 = "9876"))
        val events = listOf(
            spend(BANK, "2026-12-05", rupees(250), rail = Rail.UPI, upiRef = "R1", time = "10:00",
                balanceAfter = BalanceReading(BalanceKind.AVAILABLE_BALANCE, rupees(4750))),
            spend(CARD, "2026-12-05", rupees(250), rail = Rail.UPI, upiRef = "R1", time = "10:01"),
        )
        val r = DefaultUpiDeduplicator().dedupe(events, instruments)
        val e = tracker.estimate(BANK, BalanceKind.AVAILABLE_BALANCE, r.kept + r.readingsFromRemoved)!!
        assertEquals(rupees(4750), e.amount)
        assertEquals(BalanceBasis.OBSERVED, e.basis)
    }

    @Test
    fun `estimateAll gives one estimate per instrument and kind with an anchor`() {
        val instruments = listOf(
            instrument(CARD),
            instrument(BANK, InstrumentKind.BANK_ACCOUNT, last4 = "9876"),
            instrument(DEBIT, InstrumentKind.DEBIT_CARD, last4 = "4321"),
        )
        val events = listOf(
            balance(CARD, "2026-12-01", BalanceKind.OUTSTANDING, rupees(10)),
            balance(CARD, "2026-12-01", BalanceKind.AVAILABLE_CREDIT_LIMIT, rupees(90)),
            balance(BANK, "2026-12-01", BalanceKind.AVAILABLE_BALANCE, rupees(5)),
        )
        val all = tracker.estimateAll(instruments, events)
        assertEquals(
            listOf(CARD to BalanceKind.AVAILABLE_CREDIT_LIMIT, CARD to BalanceKind.OUTSTANDING, BANK to BalanceKind.AVAILABLE_BALANCE),
            all.map { it.anchor.instrumentId to it.anchor.kind },
        )
    }
}
