package dev.thecodepapaya.cardmaxxing.core.domain

import dev.thecodepapaya.cardmaxxing.core.domain.TestData.BANK
import dev.thecodepapaya.cardmaxxing.core.domain.TestData.CARD
import dev.thecodepapaya.cardmaxxing.core.domain.TestData.CARD2
import dev.thecodepapaya.cardmaxxing.core.domain.TestData.at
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
import dev.thecodepapaya.cardmaxxing.core.model.EventSource
import dev.thecodepapaya.cardmaxxing.core.model.ForeignAmount
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentId
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentKind
import dev.thecodepapaya.cardmaxxing.core.model.ParserVersion
import dev.thecodepapaya.cardmaxxing.core.model.Rail
import dev.thecodepapaya.cardmaxxing.core.model.RawSmsId
import dev.thecodepapaya.cardmaxxing.core.model.RupeeSource
import dev.thecodepapaya.cardmaxxing.core.model.Spend
import dev.thecodepapaya.cardmaxxing.core.ports.DedupResult
import dev.thecodepapaya.cardmaxxing.core.ports.EventOrigin
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith

private val WALLET = InstrumentId("wallet:harbour-pay")

/** What one sender says twice (P96). Invented senders, endings, references and amounts only. */
@ExtendWith(ResetTestIds::class)
class RepeatedReportsTest {
    private val day = "2026-12-10"
    private val origins = HashMap<EventId, EventOrigin>()
    private val wallet = instrument(CARD).copy(id = WALLET, kind = InstrumentKind.WALLET, issuerId = "harbour-pay", last4 = "", productId = null, providerName = "Harbour Pay")
    private val instruments = listOf(instrument(CARD), instrument(CARD2), instrument(BANK, InstrumentKind.BANK_ACCOUNT, last4 = "5566"), wallet)

    private fun <E : Event> E.arrived(second: Long, sender: String = "NWBKIN", listed: Boolean = true): E =
        also { origins[it.id] = EventOrigin(sender, listed, at(day).plusSeconds(second)) }

    private fun counted(vararg events: Event): DedupResult {
        val c = CountedEvents(DefaultUpiDeduplicator(), DefaultCrossSenderDeduplicator())
        val out = c.of(events.toList(), instruments) { origins[it] }
        val back = c.of(events.reversed(), instruments) { origins[it] }
        assertEquals(out.kept.toSet() to out.duplicateOf, back.kept.toSet() to back.duplicateOf, "the order of the input does not matter")
        return out
    }

    private fun kept(vararg events: Event) = counted(*events).kept.map { it.id.value }.toSet()

    // ------------------------------------------------------------------------------------- one message delivered twice

    private fun back(id: String, amount: Long = 366, on: InstrumentId = CARD, time: String = "10:00") = refund(on, day, rupees(amount), time = time, id = id)

    @Test
    fun `a message delivered twice within ten seconds is one event, the first`() {
        val out = counted(back("b").arrived(0), back("a").arrived(1))
        assertEquals(setOf("b") to mapOf(EventId("a") to EventId("b")), out.kept.map { it.id.value }.toSet() to out.duplicateOf)
        assertEquals(setOf("a"), kept(back("a").arrived(0), back("b").arrived(10)))
        assertEquals(setOf("a"), kept(back("a").arrived(0), back("b").arrived(1), back("c").arrived(2)))
        assertEquals(setOf("s"), kept(statement(CARD, day, total = rupees(900), id = "s").arrived(0), statement(CARD, day, total = rupees(900), id = "t").arrived(3)))
    }

    @Test
    fun `with no time printed each stands at its arrival, and they are still one`() {
        fun untimed(id: String, second: Long) = back(id).copy(occurredAt = at(day).plusSeconds(second)).arrived(second)
        assertEquals(setOf("a"), kept(untimed("a", 0), untimed("b", 2)))
        assertEquals(setOf("a", "b"), kept(untimed("a", 0), untimed("b", 11)))
    }

    @Test
    fun `two payments stay two when anything read from them differs, or more than ten seconds do`() {
        val two = setOf("a", "b")
        assertEquals(two, kept(back("a").arrived(0), back("b").arrived(11)))
        assertEquals(two, kept(back("a").arrived(0), back("b", amount = 367).arrived(1)))
        assertEquals(two, kept(back("a").arrived(0), back("b", on = CARD2).arrived(1)))
        assertEquals(two, kept(back("a").arrived(0), back("b", time = "10:01").arrived(1)), "each printed its own time")
        assertEquals(two, kept(back("a").arrived(0), back("b").arrived(1, sender = "NWBALT")), "two listed senders")
        fun paid(id: String, ref: String? = null, left: Long? = null) =
            spend(CARD, day, rupees(20), id = id, balanceAfter = left?.let { BalanceReading(BalanceKind.AVAILABLE_CREDIT_LIMIT, rupees(it)) }).copy(reference = ref)
        assertEquals(two, kept(paid("a", ref = "700000000001").arrived(0), paid("b", ref = "700000000002").arrived(1)))
        assertEquals(two, kept(paid("a", left = 900).arrived(0), paid("b", left = 880).arrived(1)))
        assertEquals(two, kept(paid("a").arrived(0), back("b", amount = 20).arrived(1)), "a payment and its refund")
        assertEquals(setOf("p", "q"), kept(paid("p"), paid("q")), "entered by hand")
    }

    @Test
    fun `two messages that read alike but are not the same text are two payments`() {
        fun moved(id: String, second: Long, text: String) = payment(BANK, day, rupees(500), id = id)
            .copy(source = EventSource.Sms(RawSmsId(id), ParserVersion(11, 1), textHash = text.hashCode())).arrived(second)
        val first = "TT payment to 011-xxx***-566 USD 500.00+ Your available balance is USD 900.00"
        assertEquals(setOf("a", "b"), kept(moved("a", 0, first), moved("b", 2, first.replace("USD 900", "USD 1,400"))), "only the unread balance differs")
        assertEquals(setOf("a"), kept(moved("a", 0, first), moved("b", 2, first)))
    }

    @Test
    fun `rupees the user typed for one of the two change nothing`() {
        val usd = ForeignAmount(2_500, "USD", RupeeSource.ESTIMATED)
        val a = spend(CARD, day, rupees(2_100), id = "a", foreign = usd).arrived(0)
        val b = spend(CARD, day, rupees(2_150), id = "b", foreign = usd.copy(rupees = RupeeSource.USER)).arrived(1)
        assertEquals(setOf("a"), kept(a, b))
    }

    // ------------------------------------------------------------------------------------- on a wallet

    private fun paid(id: String, second: Long, amount: Long = 349, order: Boolean = false, sender: String = "KITSHP", text: Int = 1): Spend = spend(
        WALLET, day, rupees(amount), Rail.OTHER, id = id, category = "dining", merchantKey = "kite cafe",
    ).copy(confirmsDebit = order, occurredAt = at(day).plusSeconds(second), source = EventSource.Sms(RawSmsId(id), ParserVersion(1, 1), at(day).plusSeconds(second), text)).arrived(second, sender)

    @Test
    fun `a wallet's payment delivered twice is one, and equal payments minutes apart are two`() {
        assertEquals(setOf("a"), kept(paid("a", 0), paid("b", 4)))
        assertEquals(setOf("a", "b"), kept(paid("a", 0), paid("b", 180)))
        assertEquals(setOf("a", "b"), kept(paid("a", 0), paid("b", 4, text = 2)), "another text, such as another balance")
    }

    @Test
    fun `an order the wallet paid is counted once, however it is told`() {
        assertEquals(setOf("o"), kept(paid("o", 0, order = true)), "told only by the order")
        assertEquals(setOf("p"), kept(paid("p", 0), paid("o", 60, order = true, sender = "KITORD")))
        assertEquals(setOf("p"), kept(paid("o", 0, order = true), paid("p", 30)))
        assertEquals(setOf("p", "q"), kept(paid("p", 0), paid("o", 20, order = true), paid("q", 120), paid("r", 140, order = true)))
        assertEquals(setOf("p", "o"), kept(paid("p", 0), paid("o", 601, order = true)))
        assertEquals(setOf("p", "o"), kept(paid("p", 0), paid("o", 60, amount = 350, order = true)))
    }

    // ------------------------------------------------------------------------------------- a transfer confirmed

    private fun debit(
        id: String, minute: Long = 0, amount: Long = 5_000, ref: String? = "NWBKH0000012", rail: Rail = Rail.BANK_TRANSFER, on: InstrumentId = BANK,
        category: String? = null, sender: String = "NWBKIN", confirms: Boolean = false, left: Long? = null,
    ): Spend = spend(
        on, day, rupees(amount), rail, id = id, category = category, merchantKey = null, balanceAfter = left?.let { BalanceReading(BalanceKind.AVAILABLE_BALANCE, rupees(it)) },
    ).copy(reference = ref, confirmsDebit = confirms).arrived(minute * 60, sender)

    private fun confirmed(id: String, minute: Long, amount: Long = 5_000, ref: String? = "NWBKN0000099", on: InstrumentId = BANK, sender: String = "NWBKIN", left: Long? = null) =
        debit(id, minute, amount, ref, on = on, sender = sender, confirms = true, left = left)

    @Test
    fun `a transfer the bank confirms hours later, under another reference, is one payment`() {
        val out = counted(debit("d"), confirmed("c", 240))
        assertEquals(setOf("d") to mapOf(EventId("c") to EventId("d")), out.kept.map { it.id.value }.toSet() to out.duplicateOf)
        assertEquals(setOf("d"), kept(debit("d"), confirmed("c", 24 * 60)))
        assertEquals(setOf("d"), kept(debit("d", 10), confirmed("c", 0)), "the two can cross")
    }

    @Test
    fun `the balance a confirmation states is not lost`() {
        val out = counted(debit("d"), confirmed("c", 30, left = 700))
        assertEquals(listOf(EventId("c#balance")), out.readingsFromRemoved.map { it.id })
    }

    @Test
    fun `each confirmation takes one debit, and the one with its own reference first`() {
        assertEquals(setOf("d1", "d2"), kept(debit("d1"), debit("d2", 5), confirmed("c1", 60), confirmed("c2", 61)))
        assertEquals(setOf("d1", "d2"), kept(debit("d1"), debit("d2", 5), confirmed("c1", 60)))
        assertEquals(setOf("d1", "c2"), kept(debit("d1"), confirmed("c1", 60), confirmed("c2", 61)))
        assertEquals(EventId("d1"), counted(debit("d1", ref = "ZZ1"), debit("d2", 5, ref = "ZZ2"), confirmed("c", 60, ref = "zz1")).duplicateOf[EventId("c")])
    }

    @Test
    fun `equal transfers a day apart, each confirmed late, stay two and no more`() {
        val out = kept(debit("d1"), confirmed("c1", 23 * 60 + 50), debit("d2", 23 * 60 + 55), confirmed("c2", 24 * 60 + 30))
        assertEquals(setOf("d1", "d2"), out)
    }

    @Test
    fun `a confirmation is itself the payment when nothing told of it before`() {
        val both = setOf("d", "c")
        assertEquals(setOf("c"), kept(confirmed("c", 0)))
        assertEquals(both, kept(debit("d"), confirmed("c", 24 * 60 + 1)))
        assertEquals(both, kept(debit("d", 11), confirmed("c", 0)))
        assertEquals(both, kept(debit("d"), confirmed("c", 60, amount = 5_001)))
        assertEquals(both, kept(debit("d", rail = Rail.ATM), confirmed("c", 60)), "cash is no transfer")
        assertEquals(both, kept(debit("d", rail = Rail.UPI), confirmed("c", 60)))
        assertEquals(both, kept(debit("d", rail = Rail.OTHER, category = "groceries"), confirmed("c", 60)), "a shop's")
        assertEquals(both, kept(debit("d", sender = "TDWTIN"), confirmed("c", 60)), "another bank")
        assertEquals(both, kept(debit("d"), debit("c", 60, rail = Rail.UPI, confirms = true)), "a UPI payment told as \"credited to\"")
        assertEquals(both, kept(debit("d"), debit("c", 60)), "two transfers, neither confirms the other")
    }
}
