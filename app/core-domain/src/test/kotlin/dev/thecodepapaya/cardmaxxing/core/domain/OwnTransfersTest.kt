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
    fun `never - a debit on a card, another amount, the same account, money back, another currency, a hidden card`() {
        val none = emptyMap<String, InstrumentId>()
        assertEquals(none, transfers(debit("d", on = CARD2, ref = "1"), credit("c", ref = "1")))
        assertEquals(none, transfers(debit("d", ref = "1"), credit("c", amount = 5_001, ref = "1")))
        assertEquals(none, transfers(debit("d", ref = "1"), credit("c", on = BANK, ref = "1")))
        assertEquals(none, transfers(debit("d", ref = "1"), credit("cashback", ref = "1", step = null)))
        assertEquals(none, transfers(debit("d"), refund(CARD, "2026-12-10", rupees(5_000), id = "r").from("BANK-$CARD")))
        val dollars = ForeignAmount(6_000, "USD", RupeeSource.STATED)
        assertEquals(none, transfers(debit("d").copy(foreign = dollars), credit("c")))
        assertEquals(none, transfers(debit("d"), credit("c").copy(foreign = dollars)))
        assertEquals(none, transfers(debit("d"), credit("c"), cards = instruments.map { if (it.id == CARD) it.copy(archived = true) else it }))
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
}
