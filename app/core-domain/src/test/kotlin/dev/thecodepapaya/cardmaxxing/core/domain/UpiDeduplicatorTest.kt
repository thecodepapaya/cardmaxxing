package dev.thecodepapaya.cardmaxxing.core.domain

import dev.thecodepapaya.cardmaxxing.core.domain.TestData.BANK
import dev.thecodepapaya.cardmaxxing.core.domain.TestData.CARD
import dev.thecodepapaya.cardmaxxing.core.domain.TestData.DEBIT
import dev.thecodepapaya.cardmaxxing.core.domain.TestData.instrument
import dev.thecodepapaya.cardmaxxing.core.domain.TestData.refund
import dev.thecodepapaya.cardmaxxing.core.domain.TestData.rupees
import dev.thecodepapaya.cardmaxxing.core.domain.TestData.spend
import dev.thecodepapaya.cardmaxxing.core.model.BalanceKind
import dev.thecodepapaya.cardmaxxing.core.model.BalanceReading
import dev.thecodepapaya.cardmaxxing.core.model.BalanceUpdate
import dev.thecodepapaya.cardmaxxing.core.model.EventId
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentKind
import dev.thecodepapaya.cardmaxxing.core.model.Rail
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith

@ExtendWith(ResetTestIds::class)
class UpiDeduplicatorTest {
    private val dedupe = DefaultUpiDeduplicator()
    private val instruments = listOf(
        instrument(CARD),
        instrument(BANK, InstrumentKind.BANK_ACCOUNT, last4 = "9876"),
        instrument(DEBIT, InstrumentKind.DEBIT_CARD, last4 = "4321"),
    )

    @Test
    fun `credit card event is kept even when it arrives later`() {
        val bankSide = spend(BANK, "2026-12-05", rupees(250), rail = Rail.UPI, upiRef = "600000000001", time = "10:00", id = "a",
            balanceAfter = BalanceReading(BalanceKind.AVAILABLE_BALANCE, rupees(9750)))
        val cardSide = spend(CARD, "2026-12-05", rupees(250), rail = Rail.UPI, upiRef = "600000000001", time = "10:02", id = "b")
        val r = dedupe.dedupe(listOf(bankSide, cardSide), instruments)
        assertEquals(listOf(cardSide), r.kept)
        assertEquals(mapOf(EventId("a") to EventId("b")), r.duplicateOf)
        val reemitted = r.readingsFromRemoved.single() as BalanceUpdate
        assertEquals(EventId("a#balance"), reemitted.id)
        assertEquals(BANK, reemitted.instrumentId)
        assertEquals(bankSide.occurredAt, reemitted.occurredAt)
        assertEquals(BalanceReading(BalanceKind.AVAILABLE_BALANCE, rupees(9750)), reemitted.reading)
    }

    @Test
    fun `without a credit card the earliest is kept, input order preserved`() {
        val other = spend(BANK, "2026-12-04", rupees(5), id = "z")
        val late = spend(BANK, "2026-12-05", rupees(250), rail = Rail.UPI, upiRef = " 600000000001 ", time = "10:05", id = "a")
        val early = spend(DEBIT, "2026-12-05", rupees(250), rail = Rail.UPI, upiRef = "600000000001", time = "10:00", id = "b")
        val r = dedupe.dedupe(listOf(late, other, early), instruments)
        assertEquals(listOf(other, early), r.kept)
        assertEquals(mapOf(EventId("a") to EventId("b")), r.duplicateOf)
        assertTrue(r.readingsFromRemoved.isEmpty())
    }

    @Test
    fun `equal times break ties on id`() {
        val x = spend(BANK, "2026-12-05", rupees(1), upiRef = "R1", id = "y")
        val y = spend(BANK, "2026-12-05", rupees(1), upiRef = "R1", id = "x")
        assertEquals(listOf(y), dedupe.dedupe(listOf(x, y), instruments).kept)
    }

    @Test
    fun `different type, amount or missing ref are not duplicates`() {
        val events = listOf(
            spend(BANK, "2026-12-05", rupees(250), rail = Rail.UPI, upiRef = "R1"),
            refund(BANK, "2026-12-06", rupees(250), rail = Rail.UPI, upiRef = "R1"),
            spend(BANK, "2026-12-05", rupees(251), rail = Rail.UPI, upiRef = "R1"),
            spend(BANK, "2026-12-05", rupees(250), rail = Rail.UPI, upiRef = null),
            spend(BANK, "2026-12-05", rupees(250), rail = Rail.UPI, upiRef = null),
            spend(BANK, "2026-12-05", rupees(250), rail = Rail.UPI, upiRef = ""),
        )
        val r = dedupe.dedupe(events, instruments)
        assertEquals(events, r.kept)
        assertTrue(r.duplicateOf.isEmpty())
    }

    @Test
    fun `three SMS for one payment keep one`() {
        val events = listOf(
            spend(BANK, "2026-12-05", rupees(99), upiRef = "R9", time = "10:00", id = "1"),
            spend(BANK, "2026-12-05", rupees(99), upiRef = "R9", time = "10:01", id = "2"),
            spend(DEBIT, "2026-12-05", rupees(99), upiRef = "R9", time = "10:02", id = "3"),
        )
        val r = dedupe.dedupe(events, instruments)
        assertEquals(listOf(events[0]), r.kept)
        assertEquals(mapOf(EventId("2") to EventId("1"), EventId("3") to EventId("1")), r.duplicateOf)
    }

    @Test
    fun `a copy on a hidden instrument is kept only when there is no other`() {
        val hiddenCard = listOf(instrument(CARD).copy(archived = true)) + instruments.drop(1)
        val cardSide = spend(CARD, "2026-12-05", rupees(250), rail = Rail.UPI, upiRef = "R1", time = "10:00", id = "a")
        val bankSide = spend(BANK, "2026-12-05", rupees(250), rail = Rail.UPI, upiRef = "R1", time = "10:02", id = "b")
        assertEquals(listOf(cardSide), dedupe.dedupe(listOf(cardSide, bankSide), instruments).kept)
        val r = dedupe.dedupe(listOf(cardSide, bankSide), hiddenCard)
        assertEquals(listOf(bankSide), r.kept)
        assertEquals(mapOf(EventId("a") to EventId("b")), r.duplicateOf)
        // Every copy hidden: still one payment, by the usual order.
        val allHidden = instruments.map { it.copy(archived = true) }
        assertEquals(listOf(cardSide), dedupe.dedupe(listOf(cardSide, bankSide), allHidden).kept)
    }
}
