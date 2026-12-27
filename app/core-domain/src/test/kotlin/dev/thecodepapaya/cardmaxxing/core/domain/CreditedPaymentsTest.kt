package dev.thecodepapaya.cardmaxxing.core.domain

import dev.thecodepapaya.cardmaxxing.core.domain.TestData.BANK
import dev.thecodepapaya.cardmaxxing.core.domain.TestData.CARD
import dev.thecodepapaya.cardmaxxing.core.domain.TestData.CARD2
import dev.thecodepapaya.cardmaxxing.core.domain.TestData.at
import dev.thecodepapaya.cardmaxxing.core.domain.TestData.balance
import dev.thecodepapaya.cardmaxxing.core.domain.TestData.instrument
import dev.thecodepapaya.cardmaxxing.core.domain.TestData.payment
import dev.thecodepapaya.cardmaxxing.core.domain.TestData.rupees
import dev.thecodepapaya.cardmaxxing.core.model.BalanceKind
import dev.thecodepapaya.cardmaxxing.core.model.BalanceReading
import dev.thecodepapaya.cardmaxxing.core.model.Event
import dev.thecodepapaya.cardmaxxing.core.model.EventId
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentId
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentKind
import dev.thecodepapaya.cardmaxxing.core.model.PaymentReceived
import dev.thecodepapaya.cardmaxxing.core.model.PaymentStep
import dev.thecodepapaya.cardmaxxing.core.model.PaymentStep.CREDITED
import dev.thecodepapaya.cardmaxxing.core.model.PaymentStep.RECEIVED
import dev.thecodepapaya.cardmaxxing.core.ports.DedupResult
import dev.thecodepapaya.cardmaxxing.core.ports.EventOrigin
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** Invented bank, endings and amounts only. */
class CreditedPaymentsTest {
    private val origins = HashMap<EventId, EventOrigin>()
    private val instruments = listOf(instrument(CARD), instrument(CARD2), instrument(BANK, InstrumentKind.BANK_ACCOUNT, last4 = "9876"))

    private fun told(
        step: PaymentStep?, day: Int, id: String, amount: Long = 2_500, on: InstrumentId = CARD, time: String = "12:00", balanceAfter: BalanceReading? = null,
    ): PaymentReceived {
        val date = "2026-12-%02d".format(day)
        origins[EventId(id)] = EventOrigin("NWBANK", listed = true, receivedAt = at(date, time))
        return payment(on, date, rupees(amount), time, id, balanceAfter).copy(step = step)
    }

    private fun counted(events: List<Event>): DedupResult =
        CountedEvents(DefaultUpiDeduplicator(), DefaultCrossSenderDeduplicator()).of(events, instruments) { origins[it] }

    private fun keptIds(vararg events: Event): Set<String> {
        val kept = counted(events.toList()).kept.mapTo(HashSet()) { it.id.value }
        assertEquals(kept, counted(events.reversed()).kept.mapTo(HashSet()) { it.id.value }, "the order of the list changes nothing")
        return kept
    }

    @Test
    fun `received, then credited two days later is one payment, and the limit has it once`() {
        val limit = balance(CARD, "2026-12-01", BalanceKind.AVAILABLE_CREDIT_LIMIT, rupees(40_000), id = "limit")
        val result = counted(listOf(limit, told(RECEIVED, 4, "z"), told(CREDITED, 6, "a")))
        assertEquals(mapOf(EventId("a") to EventId("z")), result.duplicateOf)
        val now = DefaultBalanceTracker().estimate(CARD, BalanceKind.AVAILABLE_CREDIT_LIMIT, result.kept + result.readingsFromRemoved)!!
        assertEquals(rupees(42_500), now.amount)
    }

    @Test
    fun `a reading on the credited message is not lost`() {
        val reading = BalanceReading(BalanceKind.AVAILABLE_CREDIT_LIMIT, rupees(41_000))
        val result = counted(listOf(told(RECEIVED, 4, "r"), told(CREDITED, 5, "c", balanceAfter = reading)))
        assertEquals(listOf(EventId("c#balance")), result.readingsFromRemoved.map { it.id })
        assertEquals(rupees(41_000), DefaultBalanceTracker().estimate(CARD, BalanceKind.AVAILABLE_CREDIT_LIMIT, result.kept + result.readingsFromRemoved)!!.amount)
    }

    @Test
    fun `two real equal payments stay two`() {
        assertEquals(setOf("r1", "r2"), keptIds(told(RECEIVED, 4, "r1"), told(RECEIVED, 5, "r2")))
        assertEquals(setOf("c1", "c2"), keptIds(told(CREDITED, 4, "c1"), told(CREDITED, 5, "c2")))
        assertEquals(setOf("n1", "n2"), keptIds(told(null, 4, "n1"), told(null, 5, "n2")))
        assertEquals(setOf("r1", "n2"), keptIds(told(RECEIVED, 4, "r1"), told(null, 5, "n2")))
        // Each told twice.
        assertEquals(setOf("r1", "r2"), keptIds(told(RECEIVED, 4, "r1"), told(RECEIVED, 5, "r2"), told(CREDITED, 6, "c1"), told(CREDITED, 7, "c2")))
        // Only the first was told twice.
        assertEquals(setOf("r1", "c2"), keptIds(told(RECEIVED, 4, "r1"), told(CREDITED, 5, "c1"), told(CREDITED, 6, "c2")))
    }

    @Test
    fun `not joined - credited first, more than four days apart, another amount, another card, a bank account`() {
        assertEquals(setOf("c", "r"), keptIds(told(CREDITED, 4, "c"), told(RECEIVED, 5, "r")))
        assertEquals(setOf("r"), keptIds(told(RECEIVED, 4, "r"), told(CREDITED, 8, "c")))
        assertEquals(setOf("r", "c"), keptIds(told(RECEIVED, 4, "r"), told(CREDITED, 8, "c", time = "12:01")))
        assertEquals(setOf("r", "c"), keptIds(told(RECEIVED, 4, "r"), told(CREDITED, 5, "c", amount = 2_501)))
        assertEquals(setOf("r", "c"), keptIds(told(RECEIVED, 4, "r"), told(CREDITED, 5, "c", on = CARD2)))
        assertEquals(setOf("r", "c"), keptIds(told(RECEIVED, 4, "r", on = BANK), told(CREDITED, 5, "c", on = BANK)))
    }
}
