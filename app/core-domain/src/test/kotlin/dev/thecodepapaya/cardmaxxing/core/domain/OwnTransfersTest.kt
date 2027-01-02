package dev.thecodepapaya.cardmaxxing.core.domain

import dev.thecodepapaya.cardmaxxing.core.domain.TestData.BANK
import dev.thecodepapaya.cardmaxxing.core.domain.TestData.CARD
import dev.thecodepapaya.cardmaxxing.core.domain.TestData.CARD2
import dev.thecodepapaya.cardmaxxing.core.domain.TestData.at
import dev.thecodepapaya.cardmaxxing.core.domain.TestData.balance
import dev.thecodepapaya.cardmaxxing.core.domain.TestData.instrument
import dev.thecodepapaya.cardmaxxing.core.domain.TestData.payment
import dev.thecodepapaya.cardmaxxing.core.domain.TestData.refund
import dev.thecodepapaya.cardmaxxing.core.domain.TestData.rupees
import dev.thecodepapaya.cardmaxxing.core.domain.TestData.spend
import dev.thecodepapaya.cardmaxxing.core.model.Abroad
import dev.thecodepapaya.cardmaxxing.core.model.BalanceKind
import dev.thecodepapaya.cardmaxxing.core.model.BalanceReading
import dev.thecodepapaya.cardmaxxing.core.model.DateWindow
import dev.thecodepapaya.cardmaxxing.core.model.Event
import dev.thecodepapaya.cardmaxxing.core.model.EventId
import dev.thecodepapaya.cardmaxxing.core.model.ForeignAmount
import dev.thecodepapaya.cardmaxxing.core.model.Instrument
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentId
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentKind
import dev.thecodepapaya.cardmaxxing.core.model.OwnTransfer
import dev.thecodepapaya.cardmaxxing.core.model.Paise
import dev.thecodepapaya.cardmaxxing.core.model.PaymentReceived
import dev.thecodepapaya.cardmaxxing.core.model.PaymentStep
import dev.thecodepapaya.cardmaxxing.core.model.Rail
import dev.thecodepapaya.cardmaxxing.core.model.RupeeSource
import dev.thecodepapaya.cardmaxxing.core.model.Spend
import dev.thecodepapaya.cardmaxxing.core.ports.DedupResult
import dev.thecodepapaya.cardmaxxing.core.ports.EventOrigin
import java.time.LocalDate
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** Invented banks, endings, references and amounts only. */
class OwnTransfersTest {
    private val other = InstrumentId("acct-2")
    private val origins = HashMap<EventId, EventOrigin>()
    private val instruments = listOf(
        instrument(CARD), instrument(CARD2), instrument(BANK, InstrumentKind.BANK_ACCOUNT, last4 = "9876"),
        instrument(other, InstrumentKind.BANK_ACCOUNT, last4 = "5432"),
    )

    private fun <E : Event> E.from(sender: String): E = also { origins[it.id] = EventOrigin(sender, listed = true, receivedAt = it.occurredAt) }

    private fun debit(
        id: String, day: Int = 10, time: String = "12:00", amount: Long = 5_000, on: InstrumentId = BANK, ref: String? = null,
        rail: Rail = Rail.UPI, category: String? = null, balanceAfter: BalanceReading? = null,
    ): Spend = spend(on, "2026-12-%02d".format(day), rupees(amount), rail, time, id, category = category, balanceAfter = balanceAfter)
        .copy(reference = ref).from("BANK-$on")

    private fun credit(
        id: String, day: Int = 10, time: String = "12:01", amount: Long = 5_000, on: InstrumentId = CARD, ref: String? = null,
        step: PaymentStep? = PaymentStep.RECEIVED,
    ): PaymentReceived = payment(on, "2026-12-%02d".format(day), rupees(amount), time, id).copy(step = step, reference = ref).from("BANK-$on")

    private fun counted(events: List<Event>, cards: List<Instrument> = instruments): DedupResult =
        CountedEvents(DefaultUpiDeduplicator(), DefaultCrossSenderDeduplicator()).of(events, cards) { origins[it] }

    /** The debits that are own transfers, and where each went. */
    private fun transfers(vararg events: Event, cards: List<Instrument> = instruments): Map<String, InstrumentId> {
        fun of(list: List<Event>) = counted(list, cards).kept.filterIsInstance<OwnTransfer>().associate { it.id.value to it.to }
        return of(events.toList()).also { assertEquals(it, of(events.reversed()), "the order of the list changes nothing") }
    }

    private fun spent(events: List<Event>, on: InstrumentId = BANK): Paise =
        DefaultSpendAggregator().summarize(events, on, DateWindow(LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 31)), LocalDate.of(2026, 12, 31)).net

    private fun balanceOf(result: DedupResult, on: InstrumentId, kind: BalanceKind): Paise =
        DefaultBalanceTracker().estimate(on, kind, result.kept + result.readingsFromRemoved)!!.amount

    @Test
    fun `a card bill paid from an account is no spend, and both balances are right`() {
        val result = counted(
            listOf(
                balance(BANK, "2026-12-01", BalanceKind.AVAILABLE_BALANCE, rupees(20_000)),
                balance(CARD, "2026-12-01", BalanceKind.AVAILABLE_CREDIT_LIMIT, rupees(40_000)),
                debit("bill"), credit("got"), debit("shop", day = 12, amount = 300),
            ),
        )
        assertEquals(rupees(300), spent(result.kept))
        assertEquals(rupees(14_700), balanceOf(result, BANK, BalanceKind.AVAILABLE_BALANCE))
        assertEquals(rupees(45_000), balanceOf(result, CARD, BalanceKind.AVAILABLE_CREDIT_LIMIT))
        assertEquals(listOf(CARD), result.kept.filterIsInstance<OwnTransfer>().map { it.to })
        assertEquals(emptyMap<EventId, EventId>(), result.duplicateOf, "both messages count")
    }

    @Test
    fun `the balance the debit's message states is kept`() {
        val result = counted(listOf(debit("d", balanceAfter = BalanceReading(BalanceKind.AVAILABLE_BALANCE, rupees(7_000))), credit("c")))
        assertEquals(rupees(7_000), balanceOf(result, BANK, BalanceKind.AVAILABLE_BALANCE))
    }

    @Test
    fun `a transfer between two own accounts needs the same reference, whenever it arrives`() {
        assertEquals(mapOf("d" to other), transfers(debit("d", ref = "ZZTB0000012"), credit("c", day = 13, on = other, ref = " zztb0000012", step = null)))
        assertEquals(emptyMap<String, InstrumentId>(), transfers(debit("d"), credit("c", on = other, step = null)), "a friend's equal amount looks the same")
        assertEquals(emptyMap<String, InstrumentId>(), transfers(debit("d", ref = "700000000001"), credit("c", on = other, ref = "700000000002", step = null)))
    }

    @Test
    fun `the card's message comes from ten minutes before to a day after`() {
        assertEquals(mapOf("d" to CARD), transfers(debit("d"), credit("c", day = 11, time = "12:00")))
        assertEquals(emptyMap<String, InstrumentId>(), transfers(debit("d"), credit("c", day = 11, time = "12:01")))
        assertEquals(mapOf("d" to CARD), transfers(debit("d"), credit("c", time = "11:50")))
        assertEquals(emptyMap<String, InstrumentId>(), transfers(debit("d"), credit("c", time = "11:49")))
    }

    @Test
    fun `two candidates on either side - none is joined`() {
        // A friend was paid the same amount as the card bill on the same day: nothing says which is which.
        assertEquals(emptyMap<String, InstrumentId>(), transfers(debit("friend", time = "09:00"), debit("bill"), credit("c")))
        assertEquals(emptyMap<String, InstrumentId>(), transfers(debit("d"), credit("c1"), credit("c2", time = "12:05", on = CARD2)))
        assertEquals(emptyMap<String, InstrumentId>(), transfers(debit("d1", ref = "77"), debit("d2", ref = "77", on = other), credit("c", ref = "77")))
        // A reference settles one of them, and the other then has no match.
        assertEquals(mapOf("bill" to CARD), transfers(debit("friend", time = "09:00", ref = "1"), debit("bill", ref = "2"), credit("c", ref = "2")))
    }

    @Test
    fun `a payment to someone else is told apart by a reference, a cash withdrawal or a known shop`() {
        assertEquals(emptyMap<String, InstrumentId>(), transfers(debit("d", ref = "1"), credit("c", ref = "2")))
        assertEquals(emptyMap<String, InstrumentId>(), transfers(debit("d", rail = Rail.ATM), credit("c")))
        assertEquals(emptyMap<String, InstrumentId>(), transfers(debit("d", category = "groceries"), credit("c")))
        // What cannot be told apart: only one side has a reference, and the card got the same amount from elsewhere within a day.
        assertEquals(mapOf("d" to CARD), transfers(debit("d", ref = "1"), credit("c")))
    }

    @Test
    fun `a payment that failed, came back and was made again is counted once, whatever is joined`() {
        val back = refund(BANK, "2026-12-10", rupees(5_000), id = "back").from("BANK-$BANK")
        // Again on the same day: two debits fit, so none is joined, and the refund takes one of them off.
        assertEquals(rupees(5_000), spent(counted(listOf(debit("failed"), back, debit("again", time = "15:00"), credit("c", time = "15:01"))).kept))
        // Again three days later: only the second debit fits.
        val later = counted(listOf(debit("failed"), back, debit("again", day = 13), credit("c", day = 13))).kept
        assertEquals(listOf("again"), later.filterIsInstance<OwnTransfer>().map { it.id.value })
        assertEquals(rupees(0), spent(later))
    }

    @Test
    fun `the rupee posting of a purchase abroad is that purchase, not a card bill of the same amount`() {
        val posting = debit("posting", time = "18:00", amount = 2_100).copy(international = true)
        val got = credit("c", time = "18:01", amount = 2_100)
        assertEquals(mapOf("posting" to CARD), transfers(posting, got), "alone it looks like one")
        val alert = debit("alert", amount = 0).copy(foreign = ForeignAmount(2_500, "USD"))
        assertEquals(emptyMap<String, InstrumentId>(), transfers(alert, posting, got))
    }

    @Test
    fun `a salary or a friend's money is not what the account paid, however equal`() {
        assertEquals(emptyMap<String, InstrumentId>(), transfers(debit("d", ref = "700000000001"), credit("salary", on = other, ref = "ZZTB0000012", step = null)))
        assertEquals(emptyMap<String, InstrumentId>(), transfers(debit("d", ref = "700000000001"), credit("friend", on = other, step = null)))
    }

    @Test
    fun `never - a debit on a card, another amount, the same account, money back, another currency`() {
        val none = emptyMap<String, InstrumentId>()
        assertEquals(none, transfers(debit("d", on = CARD2, ref = "1"), credit("c", ref = "1")))
        assertEquals(none, transfers(debit("d", ref = "1"), credit("c", amount = 5_001, ref = "1")))
        assertEquals(none, transfers(debit("d", ref = "1"), credit("c", on = BANK, ref = "1")))
        assertEquals(none, transfers(debit("d", ref = "1"), credit("cashback", ref = "1", step = null)))
        assertEquals(none, transfers(debit("d"), refund(CARD, "2026-12-10", rupees(5_000), id = "r").from("BANK-$CARD")))
        val dollars = ForeignAmount(6_000, "USD", RupeeSource.STATED)
        assertEquals(none, transfers(debit("d").copy(foreign = dollars), credit("c")))
        assertEquals(none, transfers(debit("d"), credit("c").copy(foreign = dollars)))
    }

    private fun hiding(id: InstrumentId) = instruments.map { if (it.id == id) it.copy(archived = true) else it }

    @Test
    fun `money paid to a hidden card or account is a transfer by the same evidence as to any other, and else a spend`() {
        val none = emptyMap<String, InstrumentId>()
        // An account: the same reference, never the amount alone.
        val (debit, credit) = debit("d", ref = "ZZTB0000012") to credit("c", on = other, ref = "ZZTB0000012", step = null)
        assertEquals(mapOf("d" to other), transfers(debit, credit, cards = hiding(other)))
        assertEquals(none, transfers(debit("d"), credit("c", on = other, step = null), cards = hiding(other)), "never by amount alone")
        assertEquals(none, transfers(debit, cards = hiding(other)), "nothing told on the other side")
        // A card: the same reference, or its bank's message within the day.
        assertEquals(mapOf("d" to CARD), transfers(debit("d", ref = "R7"), credit("c", day = 14, ref = "R7"), cards = hiding(CARD)))
        assertEquals(mapOf("d" to CARD), transfers(debit("d"), credit("c"), cards = hiding(CARD)))
        assertEquals(none, transfers(debit("d"), cards = hiding(CARD)))
        assertEquals(none, transfers(debit("d"), credit("c", day = 12), cards = hiding(CARD)), "too late")
        assertEquals(none, transfers(debit("d", ref = "1"), credit("c", ref = "2"), cards = hiding(CARD)))
        assertEquals(none, transfers(debit("d"), credit("cashback", step = null), cards = hiding(CARD)))
        assertEquals(none, transfers(debit("d"), credit("c1"), credit("c2", time = "12:05", on = CARD2), cards = hiding(CARD)), "either card's, so neither's")
    }

    @Test
    fun `a bill a hidden account paid is not taken for an equal payment of another account`() {
        assertEquals(mapOf("paid" to CARD), transfers(debit("paid", on = other), credit("c"), cards = hiding(other)))
        val byReference = arrayOf<Event>(debit("d"), debit("paid", on = other, ref = "R7"), credit("c", ref = "R7"))
        assertEquals(mapOf("paid" to CARD), transfers(*byReference, cards = hiding(other)))
        assertEquals(rupees(5_000), spent(counted(byReference.toList(), hiding(other)).kept), "what the shown account paid is spend")
        assertEquals(emptyMap<String, InstrumentId>(), transfers(debit("d"), debit("same", on = other), credit("c"), cards = hiding(other)), "either's, so neither's")
    }

    @Test
    fun `hiding changes no match`() {
        val events = arrayOf<Event>(
            debit("bill"), credit("got"), debit("move", amount = 900, ref = "R1"), credit("moved", amount = 900, on = other, ref = "R1", step = null),
            debit("back", amount = 700, on = other, ref = "R2"), credit("came", amount = 700, on = BANK, ref = "R2", step = null),
        )
        val shown = transfers(*events)
        assertEquals(mapOf("bill" to CARD, "move" to other, "back" to BANK), shown)
        for (i in instruments) assertEquals(shown, transfers(*events, cards = hiding(i.id)), i.id.value)
    }

    @Test
    fun `a debit in rupees is never joined to the same figure in another currency`() {
        val away = instruments.map { if (it.id == CARD) it.copy(issuerId = "sender:CORALISAE", abroad = Abroad("AED", "Coralis AE")) else it }
        val dirhams = credit("c").copy(amount = Paise.ZERO, foreign = ForeignAmount(rupees(5_000).value, "AED"))
        assertEquals(emptyMap<String, InstrumentId>(), transfers(debit("d"), dirhams, cards = away))
        assertEquals(emptyMap<String, InstrumentId>(), transfers(debit("d", ref = "R7"), dirhams.copy(reference = "R7"), cards = away))
    }

    @Test
    fun `a payment to a hidden card the user said is a spend is one`() {
        fun of(said: Set<EventId>) = CountedEvents(DefaultUpiDeduplicator(), DefaultCrossSenderDeduplicator()).of(listOf(debit("d"), credit("c")), hiding(CARD), said) { origins[it] }.kept
        val said = of(setOf(EventId("d")))
        assertEquals(rupees(5_000), spent(said))
        assertEquals(CARD, said.filterIsInstance<Spend>().single().saidNotTo)
        assertEquals(CARD, of(emptySet()).filterIsInstance<OwnTransfer>().single().to)
    }

    @Test
    fun `money moved to or from an account of another country is a transfer by the same evidence, and has no rupees from there`() {
        fun away(ids: Set<InstrumentId>) = instruments.map { if (it.id in ids) it.copy(issuerId = "sender:CORALISAE", abroad = Abroad("AED", "Coralis AE")) else it }
        assertEquals(mapOf("d" to other), transfers(debit("d", ref = "ZZTB0000012"), credit("c", on = other, ref = "ZZTB0000012", step = null), cards = away(setOf(other))))
        val dirhams = ForeignAmount(5_000, "AED", RupeeSource.ESTIMATED)
        val list = listOf(debit("d").copy(foreign = dirhams), credit("c").copy(foreign = dirhams))
        val moved = counted(list, away(setOf(BANK, CARD))).kept.filterIsInstance<OwnTransfer>().single()
        assertEquals(rupees(0) to ForeignAmount(5_000, "AED"), moved.amount to moved.foreign)
    }

    @Test
    fun `only the card's own bank says that it was paid`() {
        val shop = credit("shop")
        origins[shop.id] = origins.getValue(shop.id).copy(senderKey = "ZZSHOP", listed = false)
        assertEquals(emptyMap<String, InstrumentId>(), transfers(debit("d"), shop, credit("own", day = 20, amount = 70)))
    }

    @Test
    fun `a payment its bank tells twice is one match`() {
        assertEquals(mapOf("d" to CARD), transfers(debit("d"), credit("c1"), credit("c2", day = 11, time = "10:00", step = PaymentStep.CREDITED)))
    }

    @Test
    fun `a card bill paid in another currency is one movement when both messages state the same sum of it`() {
        fun abroad(hundredths: Long, currency: String = "USD", rupees: RupeeSource? = RupeeSource.ESTIMATED) = ForeignAmount(hundredths, currency, rupees)
        val debit = debit("d", amount = 42_000).copy(foreign = abroad(50_000))
        val got = credit("c", amount = 42_100).copy(foreign = abroad(50_000))
        assertEquals(mapOf("d" to CARD), transfers(debit, got), "two estimates of one sum may differ")
        val moved = counted(listOf(debit, got)).kept.filterIsInstance<OwnTransfer>().single()
        assertEquals(rupees(42_000) to debit.foreign, moved.amount to moved.foreign)
        val none = emptyMap<String, InstrumentId>()
        assertEquals(none, transfers(debit, credit("c", amount = 42_000).copy(foreign = abroad(50_001))))
        assertEquals(none, transfers(debit, credit("c", amount = 42_000).copy(foreign = abroad(50_000, "EUR"))))
        assertEquals(none, transfers(debit, credit("c", amount = 42_000)))
        assertEquals(none, transfers(debit.copy(foreign = abroad(50_000, rupees = null)), got), "with no rupees it is in no total, and shown so")
    }

    private fun counted(events: List<Event>, said: Set<String>): DedupResult =
        CountedEvents(DefaultUpiDeduplicator(), DefaultCrossSenderDeduplicator()).of(events, instruments, said.mapTo(HashSet()) { EventId(it) }) { origins[it] }

    @Test
    fun `a debit the user said is a spend is one, whatever would join it, and is a transfer again without the answer`() {
        val cases = listOf(
            "by time and amount" to listOf(debit("d"), credit("c")),
            "by reference, to a card" to listOf(debit("d", ref = "R7"), credit("c", day = 14, ref = "R7")),
            "by reference, to an account" to listOf(debit("d", ref = "R8"), credit("c", on = other, ref = "R8", step = null)),
        )
        for ((name, events) in cases) {
            val to = (events[1] as PaymentReceived).instrumentId
            for (list in listOf(events, events.reversed())) {
                val said = counted(list, setOf("d"))
                assertEquals((events[0] as Spend).copy(saidNotTo = to), said.kept.single { it.id.value == "d" }, name)
                assertEquals(rupees(5_000), spent(said.kept), name)
                val without = counted(list, emptySet())
                assertEquals(to, (without.kept.single { it.id.value == "d" } as OwnTransfer).to, name)
                assertEquals(rupees(0), spent(without.kept), name)
            }
        }
    }

    @Test
    fun `the answer moves no balance`() {
        val events = listOf(balance(BANK, "2026-12-01", BalanceKind.AVAILABLE_BALANCE, rupees(20_000)), debit("d"), credit("c"))
        for (said in listOf(emptySet(), setOf("d"))) assertEquals(rupees(15_000), balanceOf(counted(events, said), BANK, BalanceKind.AVAILABLE_BALANCE))
    }

    @Test
    fun `an answer frees the credit for the debit it belongs to`() {
        val events = listOf(debit("friend", time = "09:00"), debit("bill"), credit("c"))
        val kept = counted(events, setOf("friend")).kept
        assertEquals(listOf("bill"), kept.filterIsInstance<OwnTransfer>().map { it.id.value })
        // Without the answer neither would be joined, so there is nothing to go back to.
        assertEquals(events[0], kept.single { it.id.value == "friend" })
    }

    @Test
    fun `a transfer names who the debit says was paid`() {
        val named = debit("d").copy(merchantRaw = "SAMPLE PAINTERS")
        assertEquals("SAMPLE PAINTERS", counted(listOf(named, credit("c"))).kept.filterIsInstance<OwnTransfer>().single().paidTo)
        assertEquals(null, counted(listOf(debit("d").copy(merchantRaw = null), credit("c"))).kept.filterIsInstance<OwnTransfer>().single().paidTo)
    }

    @Test
    fun `an answer never makes a transfer of another payment that only has the same amount`() {
        // The references say that the credit is the first debit's, whatever the user calls it.
        val (paid, rent, got) = Triple(debit("paid", ref = "R7"), debit("rent", time = "12:05"), credit("c", ref = "R7"))
        val without = counted(listOf(paid, rent, got), emptySet()).kept
        assertEquals(listOf("paid"), without.filterIsInstance<OwnTransfer>().map { it.id.value })
        val said = counted(listOf(paid, rent, got), setOf("paid")).kept
        assertEquals(emptyList<Event>(), said.filterIsInstance<OwnTransfer>())
        assertEquals(CARD, said.filterIsInstance<Spend>().single { it.id.value == "paid" }.saidNotTo)
        // Another debit with that very reference may still be the one.
        val twin = debit("twin", time = "15:00", ref = "R7")
        assertEquals(listOf("twin"), counted(listOf(paid, rent, got, twin), setOf("paid")).kept.filterIsInstance<OwnTransfer>().map { it.id.value })
    }

    @Test
    fun `an answer never parts another payment from its own credit`() {
        val events = listOf(debit("d1", ref = "R1"), credit("c1", ref = "R1"), debit("d2", time = "12:05"), credit("c2", time = "12:06"))
        for (said in listOf(emptySet(), setOf("d1"))) {
            assertEquals(CARD, counted(events, said).kept.filterIsInstance<OwnTransfer>().single { it.id.value == "d2" }.to)
        }
    }

    @Test
    fun `an answer holds for a transfer in another currency`() {
        val usd = ForeignAmount(5_000, "USD", RupeeSource.ESTIMATED)
        val paid = debit("d").copy(foreign = usd)
        val events = listOf(paid, credit("c").copy(foreign = usd))
        assertEquals(usd, counted(events, emptySet()).kept.filterIsInstance<OwnTransfer>().single().foreign)
        assertEquals(paid.copy(saidNotTo = CARD), counted(events, setOf("d")).kept.single { it.id.value == "d" })
    }

    @Test
    fun `an answer about a payment nothing would join changes nothing`() {
        val events = listOf(debit("d"), debit("shop", day = 20, amount = 70))
        assertEquals(events, counted(events, setOf("d", "gone")).kept)
    }

    @Test
    fun `an answer on a message that became a duplicate holds for the one that counts`() {
        val first = debit("d1").copy(upiRef = "700000000009")
        val second = debit("d2", time = "12:02").copy(upiRef = "700000000009")
        val result = counted(listOf(first, second, credit("c")), setOf("d2"))
        assertEquals(mapOf(EventId("d2") to EventId("d1")), result.duplicateOf)
        assertEquals(CARD, (result.kept.single { it.id.value == "d1" } as Spend).saidNotTo)
    }
}
