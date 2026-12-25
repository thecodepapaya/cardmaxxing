package dev.thecodepapaya.cardmaxxing.core.domain

import dev.thecodepapaya.cardmaxxing.core.domain.TestData.BANK
import dev.thecodepapaya.cardmaxxing.core.domain.TestData.CARD
import dev.thecodepapaya.cardmaxxing.core.domain.TestData.CARD2
import dev.thecodepapaya.cardmaxxing.core.domain.TestData.at
import dev.thecodepapaya.cardmaxxing.core.domain.TestData.balance
import dev.thecodepapaya.cardmaxxing.core.domain.TestData.fee
import dev.thecodepapaya.cardmaxxing.core.domain.TestData.instrument
import dev.thecodepapaya.cardmaxxing.core.domain.TestData.payment
import dev.thecodepapaya.cardmaxxing.core.domain.TestData.refund
import dev.thecodepapaya.cardmaxxing.core.domain.TestData.rupees
import dev.thecodepapaya.cardmaxxing.core.domain.TestData.spend
import dev.thecodepapaya.cardmaxxing.core.domain.TestData.statement
import dev.thecodepapaya.cardmaxxing.core.model.BalanceKind
import dev.thecodepapaya.cardmaxxing.core.model.BalanceReading
import dev.thecodepapaya.cardmaxxing.core.model.Event
import dev.thecodepapaya.cardmaxxing.core.model.EventId
import dev.thecodepapaya.cardmaxxing.core.ports.EventOrigin
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith

/** Sender keys are invented: NWBANK is a listed bank, TDWTRB and TDWBNK an unlisted bank's, LKSHOR and FLYTEL a shop's and a telecom's. */
@ExtendWith(ResetTestIds::class)
class OwnReportsTest {
    private val origins = HashMap<EventId, EventOrigin>()
    private val day = "2026-12-05"
    private val limit = BalanceReading(BalanceKind.AVAILABLE_CREDIT_LIMIT, rupees(90_000))

    private fun <E : Event> E.from(sender: String, minute: Int = 0, listed: Boolean = false): E {
        origins[id] = EventOrigin(sender, listed, at(day, "10:00").plusSeconds(minute * 60L))
        return this
    }

    private fun counted(vararg events: Event): List<Event> {
        val out = OwnReports.notCounted(events.toList()) { origins[it] }
        assertEquals(out, OwnReports.notCounted(events.reversed()) { origins[it] }, "the order of the input does not matter")
        return events.filter { it.id !in out }
    }

    @Test
    fun `on a card its listed bank reports, another sender adds no money, whichever type and however often`() {
        val bank = spend(CARD, day, rupees(599)).from("NWBANK", listed = true)
        val others = (1..5).flatMap {
            listOf(
                spend(CARD, day, rupees(599)).from("FLYTEL", it), refund(CARD, day, rupees(599)).from("FLYTEL", it),
                payment(CARD, day, rupees(599)).from("FLYTEL", it), fee(CARD, day, rupees(10)).from("FLYTEL", it),
            )
        }
        assertEquals(listOf(bank), counted(bank, *others.toTypedArray()))
    }

    @Test
    fun `a sender that stated the available limit or balance on the card counts, before and after it did`() {
        val listed = spend(CARD, day, rupees(1)).from("NWBANK", listed = true)
        val before = spend(CARD, day, rupees(2)).from("TDWTRB", 1)
        val proof = spend(CARD, day, rupees(3), balanceAfter = limit).from("TDWTRB", 2)
        val account = balance(BANK, day, BalanceKind.AVAILABLE_BALANCE, rupees(4)).from("TDWBNK", 3)
        val sameAccount = payment(BANK, day, rupees(5)).from("TDWBNK", 4)
        val all = arrayOf(listed, before, proof, account, sameAccount)
        assertEquals(all.toList(), counted(*all))
    }

    @Test
    fun `proof on one card says nothing about another, and an amount owed proves nothing`() {
        val proof = spend(CARD, day, rupees(3), balanceAfter = limit).from("TDWTRB")
        val bank = spend(CARD2, day, rupees(1)).from("NWBANK", listed = true)
        val other = spend(CARD2, day, rupees(2), balanceAfter = BalanceReading(BalanceKind.OUTSTANDING, rupees(9))).from("TDWTRB")
        assertEquals(listOf<Event>(proof, bank), counted(proof, bank, other))
    }

    @Test
    fun `with no trusted sender the one with the most events counts, then the earliest, then the key`() {
        val bank = (1..3).map { spend(CARD, day, rupees(it.toLong())).from("TDWTRB", 5 + it) }
        val shop = (1..2).map { spend(CARD, day, rupees(it.toLong())).from("LKSHOR", it) }
        assertEquals(bank, counted(*(shop + bank).toTypedArray()))
        assertEquals(shop.take(1), counted(shop[0], bank[0]))
        val a = spend(CARD, day, rupees(1)).from("TDWBNK", 1)
        val b = spend(CARD, day, rupees(1)).from("TDWTRB", 1)
        assertEquals(listOf(a), counted(a, b))
    }

    @Test
    fun `bills, manual events and events whose message is unknown stay`() {
        val bank = spend(CARD, day, rupees(1)).from("NWBANK", listed = true)
        val bill = statement(CARD, day, total = rupees(900)).from("LKSHOR")
        val byHand = spend(CARD, day, rupees(2))
        assertEquals(listOf(bank, bill, byHand), counted(bank, bill, byHand))
    }

    @Test
    fun `an event that does not count never stands in for the bank's own when duplicates are removed`() {
        // The shop's message came first and has the same UPI reference: the bank's is still the one that counts.
        val shop = spend(CARD, day, rupees(250), upiRef = "512300004567", time = "09:59", id = "a").from("LKSHOR", 0)
        val bank = spend(CARD, day, rupees(250), upiRef = "512300004567", id = "b").from("NWBANK", 1, listed = true)
        val result = CountedEvents(DefaultUpiDeduplicator(), DefaultCrossSenderDeduplicator())
            .of(listOf(shop, bank), listOf(instrument(CARD))) { origins[it] }
        assertEquals(listOf<Event>(bank), result.kept)
        assertTrue(result.duplicateOf.isEmpty() && result.readingsFromRemoved.isEmpty())
    }

    @Test
    fun `two proven senders reporting one payment still count it once`() {
        val a = spend(CARD, day, rupees(250), balanceAfter = limit, id = "a").from("TDWTRB", 1)
        val b = spend(CARD, day, rupees(250), balanceAfter = limit, id = "b").from("TDWBNK", 3)
        val result = CountedEvents(DefaultUpiDeduplicator(), DefaultCrossSenderDeduplicator()).of(listOf(a, b), listOf(instrument(CARD))) { origins[it] }
        assertEquals(listOf<Event>(a), result.kept)
        assertEquals(mapOf(b.id to a.id), result.duplicateOf)
        assertEquals(1, result.readingsFromRemoved.size)
    }
}
