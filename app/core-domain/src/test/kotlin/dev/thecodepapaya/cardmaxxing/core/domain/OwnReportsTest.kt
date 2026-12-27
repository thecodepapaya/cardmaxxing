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
import dev.thecodepapaya.cardmaxxing.core.model.Instrument
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentId
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentKind
import dev.thecodepapaya.cardmaxxing.core.model.IssuerKeys
import dev.thecodepapaya.cardmaxxing.core.ports.EventOrigin
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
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

    /** A card found from TDWTRB's messages, whoever else writes about it. */
    private val found = instrument(CARD).copy(issuerId = IssuerKeys.forSender("TDWTRB"))
    /** A card added by hand: its key is its bank's and names no sender. */
    private val byHand = instrument(CARD).copy(issuerId = "tidewater")

    private fun counted(card: Instrument, vararg events: Event): List<Event> {
        val out = OwnReports.notCounted(events.toList(), listOf(card)) { origins[it] }
        assertEquals(out, OwnReports.notCounted(events.reversed(), listOf(card)) { origins[it] }, "the order of the input does not matter")
        return events.filter { it.id !in out }
    }

    @Test
    fun `on a card its listed bank reports, another sender adds no money, whichever type, however often and whatever limit it states`() {
        val bank = spend(CARD, day, rupees(599)).from("NWBANK", listed = true)
        val others = (1..5).flatMap {
            listOf(
                spend(CARD, day, rupees(599), balanceAfter = limit).from("FLYTEL", it), refund(CARD, day, rupees(599)).from("FLYTEL", it),
                payment(CARD, day, rupees(599)).from("FLYTEL", it), fee(CARD, day, rupees(10)).from("FLYTEL", it),
                statement(CARD, day, total = rupees(599)).from("FLYTEL", it), balance(CARD, day, BalanceKind.AVAILABLE_CREDIT_LIMIT, rupees(4)).from("FLYTEL", it),
            )
        }
        for (card in listOf(found, byHand, found.copy(countedSenders = listOf("FLYTEL")))) assertEquals(listOf(bank), counted(card, bank, *others.toTypedArray()))
    }

    @Test
    fun `two listed senders of a bank both count`() {
        val a = spend(CARD, day, rupees(1)).from("NWBANK", listed = true)
        val b = spend(CARD, day, rupees(2)).from("NWBALT", 1, listed = true)
        assertEquals(listOf<Event>(a, b), counted(byHand, a, b))
    }

    @Test
    fun `the sender a card was found from counts, and nothing another sends later changes that`() {
        val bank = (1..2).map { spend(CARD, day, rupees(it.toLong())).from("TDWTRB", 50 + it) }
        val shop = (1..9).map { spend(CARD, day, rupees(it.toLong()), balanceAfter = limit).from("LKSHOR", it) }
        for (n in 0..shop.size) assertEquals(bank, counted(found, *(shop.take(n) + bank).toTypedArray()), "$n of the shop's")
    }

    @Test
    fun `a second header counts once the user says so, and stops when they take it back`() {
        val a = spend(CARD, day, rupees(1)).from("TDWTRB")
        val b = spend(CARD, day, rupees(2)).from("TDWBNK", 1)
        assertEquals(listOf<Event>(a), counted(found, a, b))
        assertEquals(listOf<Event>(a, b), counted(found.copy(countedSenders = listOf("TDWTRB", "TDWBNK")), a, b))
        // A shop's message came first and made the card: the user can hand it to the bank.
        assertEquals(listOf<Event>(b), counted(found.copy(countedSenders = listOf("TDWBNK")), a, b))
        // Whoever the user named has no message on this phone (any more): the first sender, never nobody.
        assertEquals(listOf<Event>(a), counted(found.copy(countedSenders = listOf("GONE")), a, b))
    }

    @Test
    fun `on a card added by hand the first message's sender counts, then the key decides`() {
        val shop = spend(CARD, day, rupees(1)).from("LKSHOR", 1)
        val bank = (1..5).map { spend(CARD, day, rupees(it.toLong())).from("TDWTRB", 1 + it) }
        assertEquals(listOf<Event>(shop), counted(byHand, shop, *bank.toTypedArray()))
        val a = spend(CARD, day, rupees(1)).from("TDWBNK", 1)
        assertEquals(listOf(a), counted(byHand, a, spend(CARD, day, rupees(1)).from("TDWTRB", 1)))
    }

    @Test
    fun `bills follow the same rule, and manual events and events whose message is unknown stay`() {
        val bank = spend(CARD, day, rupees(1)).from("NWBANK", listed = true)
        val bill = statement(CARD, day, total = rupees(900)).from("LKSHOR")
        val typed = spend(CARD, day, rupees(2))
        assertEquals(listOf(bank, typed), counted(byHand, bank, bill, typed))
        assertEquals(listOf(bill, typed), counted(byHand, bill, typed), "alone, it is what the phone knows")
    }

    @Test
    fun `who reports is told per card, and a third party counts nowhere`() {
        val events = listOf(
            spend(CARD, day, rupees(1)).from("LKSHOR"), spend(CARD, day, rupees(1)).from("LKSHOR", 1), spend(CARD, day, rupees(1)).from("TDWTRB", 2),
            spend(CARD2, day, rupees(1)).from("TDWTRB", 3),
        )
        val cards = listOf(found, instrument(CARD2).copy(issuerId = IssuerKeys.forSender("LKSHOR")))
        assertEquals(
            mapOf(
                CARD to listOf(CardReporter("TDWTRB", listed = false, counts = true, messages = 1), CardReporter("LKSHOR", listed = false, counts = false, messages = 2)),
                CARD2 to listOf(CardReporter("TDWTRB", listed = false, counts = true, messages = 1)),
            ),
            OwnReports.reporters(events, cards) { origins[it] },
        )
        assertTrue(OwnReports.countsNowhere("LKSHOR", events, cards) { origins[it] })
        assertFalse(OwnReports.countsNowhere("TDWTRB", events, cards) { origins[it] })
        assertTrue(OwnReports.countsNowhere("NOBODY", events, cards) { origins[it] }, "no payment read and no card known by it: it speaks for no card")
        assertFalse(OwnReports.countsNowhere("LKSHOR", emptyList(), cards) { origins[it] }, "a card is known by it")
        val wallet = instrument(CARD).copy(
            id = InstrumentId("wallet:harbour-pay"), kind = InstrumentKind.WALLET, issuerId = "harbour-pay", last4 = "", productId = null, providerName = "Harbour Pay",
        )
        val paid = spend(wallet.id, day, rupees(1)).from("KITSHP")
        assertTrue(OwnReports.countsNowhere("KITSHP", listOf(paid), listOf(wallet)) { origins[it] }, "a wallet is no card")
        assertFalse(OwnReports.countsNowhere("NOBODY", emptyList(), listOf(found.copy(countedSenders = listOf("NOBODY")))) { origins[it] }, "the user counts it")
    }

    @Test
    fun `hiding a card refuses who it came from, not who still counts on a card that is shown`() {
        fun refused(vararg cards: Instrument, events: List<Event>) = OwnReports.refused(events, cards.toList()) { origins[it] }
        val bank = spend(CARD, day, rupees(1)).from("TDWTRB")
        val shop = spend(CARD, day, rupees(1)).from("LKSHOR", 1)
        val hidden = found.copy(archived = true)
        assertEquals(emptySet<String>(), refused(found, events = listOf(bank, shop)))
        assertEquals(setOf("TDWTRB", "LKSHOR"), refused(hidden, events = listOf(bank, shop)), "both wrote only about the hidden card")
        assertEquals(setOf("TDWTRB"), refused(hidden, events = emptyList()), "known by it, with no message left")

        // The bank's other card is still shown: its messages go on being read.
        val second = instrument(CARD2).copy(issuerId = IssuerKeys.forSender("TDWTRB"))
        val onSecond = spend(CARD2, day, rupees(1)).from("TDWTRB", 2)
        assertEquals(setOf("LKSHOR"), refused(hidden, second, events = listOf(bank, shop, onSecond)))
        // A shop that also wrote about a shown card, where it does not count: it made no hidden card, so it stays.
        val shopOnSecond = spend(CARD2, day, rupees(1)).from("LKSHOR", 3)
        assertEquals(emptySet<String>(), refused(hidden, second, events = listOf(bank, shop, onSecond, shopOnSecond)))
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
    fun `two senders that both count and report one payment still count it once`() {
        val a = spend(CARD, day, rupees(250), balanceAfter = limit, id = "a").from("TDWTRB", 1)
        val b = spend(CARD, day, rupees(250), balanceAfter = limit, id = "b").from("TDWBNK", 3)
        val result = CountedEvents(DefaultUpiDeduplicator(), DefaultCrossSenderDeduplicator()).of(listOf(a, b), listOf(found.copy(countedSenders = listOf("TDWTRB", "TDWBNK")))) { origins[it] }
        assertEquals(listOf<Event>(a), result.kept)
        assertEquals(mapOf(b.id to a.id), result.duplicateOf)
        assertEquals(1, result.readingsFromRemoved.size)
    }

    @Test
    fun `a card the user gave to another bank goes on counting the listed sender it was found from, and no shop`() {
        val bank = spend(CARD, day, rupees(700)).from("NWBANK", listed = true)
        val shop = spend(CARD, day, rupees(700)).from("LKSHOR", 1)
        for (issuer in listOf("meridian", "corner-bank")) {
            assertEquals(listOf<Event>(bank), counted(instrument(CARD).copy(issuerId = issuer, movedFrom = listOf("northwind")), bank, shop))
        }
    }

    @Test
    fun `a listed bank's older header without its suffix counts too, nothing that only looks like it does`() {
        val bank = spend(CARD, day, rupees(700)).from("NWBKIN", 100, listed = true)
        val older = spend(CARD, day, rupees(300)).from("NWBK")
        assertEquals(listOf<Event>(bank, older), counted(byHand, bank, older))
        for (key in listOf("NWB", "WBKIN", "NWBKX", "NWBKINS", "LKSHOR")) assertEquals(listOf<Event>(bank), counted(byHand, bank, spend(CARD, day, rupees(300)).from(key)), key)
        // The listed sender it begins like reports on another card only.
        val other = spend(CARD2, day, rupees(5)).from("TDWTRBIN", listed = true)
        val shop = spend(CARD, day, rupees(300)).from("TDWT")
        assertEquals(setOf(shop.id), OwnReports.notCounted(listOf(bank, other, shop), listOf(byHand, instrument(CARD2))) { origins[it] })
        // A payment both headers told of is still one.
        val twice = spend(CARD, day, rupees(700)).from("NWBK", 104)
        assertEquals(listOf<Event>(bank, older), CountedEvents(DefaultUpiDeduplicator(), DefaultCrossSenderDeduplicator()).of(listOf(bank, twice, older), listOf(byHand)) { origins[it] }.kept)
        // A broker, a shop or a made-up sender that begins like the bank and turns up beside it is not its older header.
        assertEquals(listOf<Event>(bank), counted(byHand, bank, spend(CARD, day, rupees(300)).from("NWBK", 101)))
        assertEquals(listOf<Event>(bank), counted(byHand, bank, spend(CARD, day, rupees(300)).from("NWBK", 100)))
    }
}
