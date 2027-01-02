package dev.thecodepapaya.cardmaxxing.core.domain

import dev.thecodepapaya.cardmaxxing.core.domain.TestData.BANK
import dev.thecodepapaya.cardmaxxing.core.domain.TestData.CARD
import dev.thecodepapaya.cardmaxxing.core.domain.TestData.DEBIT
import dev.thecodepapaya.cardmaxxing.core.domain.TestData.balance
import dev.thecodepapaya.cardmaxxing.core.domain.TestData.instrument
import dev.thecodepapaya.cardmaxxing.core.domain.TestData.payment
import dev.thecodepapaya.cardmaxxing.core.domain.TestData.refund
import dev.thecodepapaya.cardmaxxing.core.domain.TestData.rupees
import dev.thecodepapaya.cardmaxxing.core.domain.TestData.spend
import dev.thecodepapaya.cardmaxxing.core.model.BalanceBasis
import dev.thecodepapaya.cardmaxxing.core.model.BalanceEstimate
import dev.thecodepapaya.cardmaxxing.core.model.BalanceKind
import dev.thecodepapaya.cardmaxxing.core.model.BillingCycleMethod
import dev.thecodepapaya.cardmaxxing.core.model.Event
import dev.thecodepapaya.cardmaxxing.core.model.EventId
import dev.thecodepapaya.cardmaxxing.core.model.ForeignAmount
import dev.thecodepapaya.cardmaxxing.core.model.Instrument
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentId
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentKind
import dev.thecodepapaya.cardmaxxing.core.model.OwnTransfer
import dev.thecodepapaya.cardmaxxing.core.model.PaymentReceived
import dev.thecodepapaya.cardmaxxing.core.model.RupeeSource
import dev.thecodepapaya.cardmaxxing.core.model.Spend
import dev.thecodepapaya.cardmaxxing.core.ports.EventOrigin
import java.time.LocalDate
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Wallets (phone-data-model.md 8.2 and 8.7, P95). Every provider, bank and amount is invented. */
class WalletsTest {
    private val wallet = InstrumentId("wallet:harbour-pay")
    private val second = InstrumentId("wallet:brindle")
    private val origins = HashMap<EventId, EventOrigin>()
    private fun walletOf(id: InstrumentId, provider: String, name: String, archived: Boolean = false) =
        instrument(BANK, InstrumentKind.BANK_ACCOUNT, archived = archived).copy(id = id, kind = InstrumentKind.WALLET, issuerId = provider, last4 = "", providerName = name)

    private val instruments = listOf(
        instrument(CARD), instrument(DEBIT, InstrumentKind.DEBIT_CARD, last4 = "4444"), instrument(BANK, InstrumentKind.BANK_ACCOUNT, last4 = "9876"),
        walletOf(wallet, "harbour-pay", "Harbour Pay"), walletOf(second, "brindle", "Brindle Wallet"),
    )

    private fun <E : Event> E.from(sender: String): E = also { origins[it.id] = EventOrigin(sender, listed = true, receivedAt = it.occurredAt) }
    private fun date(day: Int) = "2026-12-%02d".format(day)

    // ------------------------------------------------------------------ balance

    private fun credit(day: Int, amount: Long, expires: Int? = null, on: InstrumentId = wallet) =
        payment(on, date(day), rupees(amount), time = "10:00").copy(expiresOn = expires?.let { LocalDate.of(2026, 12, it) })

    private fun told(day: Int, amount: Long) = balance(wallet, date(day), BalanceKind.AVAILABLE_BALANCE, rupees(amount), time = "09:00")
    private fun paid(day: Int, amount: Long) = spend(wallet, date(day), rupees(amount))

    private fun estimate(today: Int, vararg events: Event): BalanceEstimate {
        fun of(list: List<Event>) = DefaultBalanceTracker().estimate(wallet, BalanceKind.AVAILABLE_BALANCE, list, LocalDate.of(2026, 12, today))!!
        return of(events.toList()).also { assertEquals(it, of(events.reversed())) }
    }

    @Test
    fun `a wallet's balance is the last printed one plus what came after`() {
        val e = estimate(20, told(1, 500), credit(2, 200), paid(3, 50), refund(wallet, date(4), rupees(10)))
        assertEquals(rupees(660), e.amount)
        assertEquals(BalanceBasis.ESTIMATED, e.basis)
        assertEquals(rupees(500), e.anchor.amount)
        assertEquals(rupees(80), estimate(20, told(1, 500), paid(3, 50), told(5, 80)).amount, "the next printed balance corrects everything")
    }

    @Test
    fun `what is left of a credit goes once its last day is over`() {
        val events = arrayOf(told(1, 500), credit(2, 100, expires = 10), paid(5, 30))
        assertEquals(rupees(570), estimate(10, *events).amount, "usable through its last day")
        assertEquals(rupees(500), estimate(11, *events).amount)
        assertEquals(3, estimate(11, *events).eventsApplied)
    }

    @Test
    fun `the credit that ends soonest is spent first, whatever came first`() {
        val events = arrayOf(told(1, 0), credit(2, 100, expires = 20), credit(3, 100, expires = 10), credit(3, 100), paid(5, 150))
        // All of the one to the 10th, and 50 of the one to the 20th.
        assertEquals(rupees(150), estimate(5, *events).amount)
        assertEquals(rupees(150), estimate(15, *events).amount)
        assertEquals(rupees(100), estimate(21, *events).amount)
    }

    @Test
    fun `a payment after a credit ran out does not take from it`() {
        assertEquals(rupees(460), estimate(20, told(1, 500), credit(2, 100, expires = 4), paid(6, 40)).amount)
    }

    @Test
    fun `a printed balance after the credit holds what is left of it, and never more`() {
        assertEquals(rupees(200), estimate(20, credit(2, 100, expires = 10), told(3, 300)).amount)
        // 40 are left in all: at most 40 of the credit can still end.
        assertEquals(rupees(0), estimate(20, credit(2, 100, expires = 10), told(3, 40)).amount)
        assertEquals(rupees(40), estimate(20, credit(2, 100, expires = 10), told(11, 40)).amount, "it had gone before the balance was printed")
        assertEquals(BalanceBasis.OBSERVED, estimate(20, credit(2, 100, expires = 10), told(11, 40)).basis)
    }

    @Test
    fun `a last day before the credit itself is not believed, and without a day nothing goes`() {
        assertEquals(rupees(600), estimate(30, told(1, 500), credit(5, 100, expires = 4)).amount)
        val events = listOf(told(1, 500), credit(2, 100, expires = 3))
        assertEquals(rupees(600), DefaultBalanceTracker().estimate(wallet, BalanceKind.AVAILABLE_BALANCE, events, null)!!.amount)
    }

    // ------------------------------------------------------------------ loads

    private fun debit(id: String, on: InstrumentId = BANK, day: Int = 10, time: String = "12:00", amount: Long = 500, payee: String? = "harbour pay", ref: String? = null, category: String? = null): Spend =
        spend(on, date(day), rupees(amount), time = time, id = id, merchantKey = payee, category = category).copy(reference = ref).from("BANK-$on")

    private fun load(id: String, on: InstrumentId = wallet, day: Int = 10, time: String = "12:01", amount: Long = 500, ref: String? = null, promotional: Boolean = false): PaymentReceived =
        payment(on, date(day), rupees(amount), time, id).copy(reference = ref, promotional = promotional).from("WALLET-$on")

    private fun walletSpend(id: String = "used", on: InstrumentId = wallet) = spend(on, date(28), rupees(20), id = id).from("WALLET-$on")

    private fun counted(events: List<Event>, cards: List<Instrument> = instruments): List<Event> =
        CountedEvents(DefaultUpiDeduplicator(), DefaultCrossSenderDeduplicator()).of(events, cards) { origins[it] }.kept

    /** Each debit that loads a wallet, and which. */
    private fun loads(vararg events: Event, cards: List<Instrument> = instruments): Map<String, InstrumentId> {
        fun of(list: List<Event>) = counted(list, cards).mapNotNull { e ->
            when (e) {
                is OwnTransfer -> e.id.value to e.to
                is Spend -> e.loadedTo?.let { e.id.value to it }
                else -> null
            }
        }.toMap()
        return of(events.toList()).also { assertEquals(it, of(events.reversed()), "the order of the list changes nothing") }
    }

    private val none = emptyMap<String, InstrumentId>()
    private val joined = mapOf("d" to wallet)

    @Test
    fun `money put in a wallet from an account is an own transfer, and from a card stays the card's payment with a mark`() {
        assertEquals(OwnTransfer::class, counted(listOf(debit("d"), load("l"), walletSpend())).single { it.id.value == "d" }::class)
        for (card in listOf(CARD, DEBIT)) {
            val d = debit("d", on = card, category = "wallet_load")
            assertEquals(d.copy(loadedTo = wallet), counted(listOf(d, load("l"), walletSpend())).single { it.id.value == "d" })
        }
    }

    @Test
    fun `a payment in another currency never loads a wallet, whatever its rupees are`() {
        val usd = ForeignAmount(500, "USD", RupeeSource.ESTIMATED)
        assertEquals(none, loads(debit("d", ref = "R1").copy(foreign = usd), load("l", ref = "R1"), walletSpend()))
        assertEquals(none, loads(debit("d", on = CARD, category = "wallet_load").copy(foreign = usd), load("l").copy(foreign = usd), walletSpend()))
    }

    @Test
    fun `what the wallet pays is spent, whoever gave the money`() {
        val kept = counted(listOf(load("gift", promotional = true), walletSpend()))
        assertEquals(listOf("used"), kept.filterIsInstance<Spend>().map { it.id.value })
    }

    @Test
    fun `the debit has to say where the money went`() {
        for (payee in listOf("harbour pay", "HARBOURPAY", "Harbour-Pay Wallet", "PG*HARBOURPAY WALLET", "upi/harbour pay/add")) {
            assertEquals(joined, loads(debit("d", payee = payee), load("l"), walletSpend()), payee)
        }
        for (payee in listOf(null, "harbour", "pay", "harbour paylater", "Harbour Pay Later", "HARBOURPAY LATER", "sharbour pay", "wallet", "test user")) {
            assertEquals(none, loads(debit("d", payee = payee), load("l"), walletSpend()), payee.orEmpty())
        }
        assertEquals(joined, loads(debit("d", payee = "test user", category = "wallet_load"), load("l"), walletSpend()))
        assertEquals(joined, loads(debit("d", payee = null, ref = "700000000001"), load("l", ref = "700000000001"), walletSpend()))
        // A provider whose name ends in "Wallet", named without it.
        assertEquals(mapOf("d" to second), loads(debit("d", payee = "BRINDLE"), load("l", on = second), walletSpend(on = second)))
        assertEquals(joined, loads(debit("d", ref = "700000000001"), load("l", ref = "ZZ12345678"), walletSpend()), "a wallet's own order number is no other payment")
    }

    @Test
    fun `the wallet must have told of a payment`() {
        assertEquals(none, loads(debit("d"), load("l")))
        assertEquals(none, loads(debit("d"), load("l"), walletSpend(on = second)), "another wallet's payment says nothing")
        assertEquals(none, loads(debit("d"), load("l"), refund(wallet, date(12), rupees(5), id = "back").from("WALLET-$wallet")))
    }

    @Test
    fun `same rupees, from ten minutes before to a day after, and each the other's only match`() {
        assertEquals(none, loads(debit("d"), load("l", amount = 505), walletSpend()), "a bonus in the same credit is another amount")
        assertEquals(joined, loads(debit("d"), load("l", time = "11:50"), walletSpend()))
        assertEquals(none, loads(debit("d"), load("l", time = "11:49"), walletSpend()))
        assertEquals(joined, loads(debit("d"), load("l", day = 11, time = "12:00"), walletSpend()))
        assertEquals(none, loads(debit("d"), load("l", day = 11, time = "12:01"), walletSpend()))
        assertEquals(none, loads(debit("d"), debit("d2", on = CARD), load("l"), walletSpend()), "an account and a card both fit")
        assertEquals(none, loads(debit("d"), load("l"), load("l2", time = "12:30"), walletSpend()))
        assertEquals(none, loads(debit("d"), load("l", promotional = true), walletSpend()), "money the provider gave")
    }

    @Test
    fun `two loads of one day are told apart by their references`() {
        val both = arrayOf<Event>(debit("d", ref = "1"), load("l", ref = "1"), debit("d2", time = "15:00", ref = "2"), load("l2", time = "15:01", ref = "2"), walletSpend())
        assertEquals(mapOf("d" to wallet, "d2" to wallet), loads(*both))
        // One reference is enough: the other load is then the only match left.
        assertEquals(mapOf("d" to wallet, "d2" to wallet), loads(debit("d", ref = "1"), load("l", ref = "1"), debit("d2", time = "15:00"), load("l2", time = "15:01"), walletSpend()))
        assertEquals(none, loads(debit("d"), load("l"), debit("d2", time = "15:00"), load("l2", time = "15:01"), walletSpend()), "with none nothing says which is which")
    }

    @Test
    fun `a debit that names a wallet is no load of another one, whatever its category`() {
        val used = arrayOf<Event>(walletSpend(), walletSpend("used2", on = second))
        assertEquals(
            mapOf("d" to wallet, "d2" to second),
            loads(debit("d", category = "wallet_load"), debit("d2", payee = "brindle wallet", category = "wallet_load"), load("l"), load("l2", on = second), *used),
        )
        assertEquals(none, loads(debit("d", category = "wallet_load"), load("l2", on = second), *used))
    }

    @Test
    fun `what a hidden wallet told before still shows its loads, a later load is spend, and its sender is not refused`() {
        val hidden = instruments.map { if (it.id == wallet) it.copy(archived = true) else it }
        assertEquals(joined, loads(debit("d"), load("l"), walletSpend(), cards = hidden))
        assertEquals(joined, loads(debit("d", on = CARD), load("l"), walletSpend(), cards = hidden))
        // Its messages are no longer read: nothing tells of the load of the 20th, and it is not another wallet's either.
        assertEquals(joined, loads(debit("d"), load("l"), debit("late", day = 20, category = "wallet_load"), walletSpend(), cards = hidden))
        assertEquals(none, loads(debit("late", category = "wallet_load"), load("l2", on = second), walletSpend(), walletSpend("used2", on = second), cards = hidden))
        assertEquals(emptySet<String>(), OwnReports.refused(listOf(load("l"), walletSpend()), hidden) { origins[it] })
    }

    @Test
    fun `a card bill of the same rupees and a load are told apart`() {
        val bill = payment(CARD, date(10), rupees(500), "12:02", "got").from("BANK-$CARD")
        assertEquals(joined, loads(debit("d"), load("l"), bill, walletSpend()))
    }

    // ------------------------------------------------------------------ identity

    @Test
    fun `a wallet is never one with a card or an account of any ending, or with another wallet`() {
        val w = instruments.single { it.id == wallet }
        for (ending in listOf("123", "1234", "991234")) {
            assertNull((MaskedEndings.match(listOf(w), ending) as? MaskedEndings.Match.Same)?.instrument)
            assertEquals(MaskedEndings.Match.None, MaskedEndings.match(listOf(instrument(BANK, InstrumentKind.BANK_ACCOUNT, last4 = ending)), ""))
        }
        assertNull(MaskedEndings.samePair(instruments))
        assertTrue(SameCard.candidates(w, instruments).isEmpty())
        assertTrue(instruments.none { w in SameCard.candidates(it, instruments) })
        assertNotEquals(newInstrumentId("harbour-pay", InstrumentKind.WALLET, ""), newInstrumentId("brindle", InstrumentKind.WALLET, ""))
        assertEquals(wallet.value, newInstrumentId("harbour-pay", InstrumentKind.WALLET, ""))
    }

    @Test
    fun `every sender that reports on a wallet counts`() {
        val events = listOf(walletSpend("a"), spend(wallet, date(3), rupees(7), id = "b").also { origins[it.id] = EventOrigin("HRBOTH", false, it.occurredAt) })
        assertEquals(emptySet<EventId>(), OwnReports.notCounted(events, instruments) { origins[it] })
    }

    @Test
    fun `a wallet has no bill`() {
        val w = instruments.single { it.id == wallet }
        assertEquals(BillingCycleMethod.NONE, DefaultBillingCycleEstimator().estimate(w, listOf(walletSpend()), null, LocalDate.of(2026, 12, 20)).method)
    }

    @Test
    fun `an answer about one load leaves the other as it was`() {
        val events = listOf(debit("d", ref = "1"), load("l", ref = "1"), debit("d2", time = "12:05"), load("l2", time = "12:06"), walletSpend())
        val kept = CountedEvents(DefaultUpiDeduplicator(), DefaultCrossSenderDeduplicator()).of(events, instruments, setOf(EventId("d"))) { origins[it] }.kept
        assertEquals(mapOf("d2" to wallet), kept.filterIsInstance<OwnTransfer>().associate { it.id.value to it.to })
    }

    @Test
    fun `money the user said was spent loads no wallet, from an account or a card`() {
        for (on in listOf(BANK, CARD, DEBIT)) for ((payee, ref) in listOf("harbour pay" to null, null to "R1")) {
            val d = debit("d", on = on, payee = payee, ref = ref)
            val events = listOf(d, load("l", ref = ref), walletSpend())
            val kept = CountedEvents(DefaultUpiDeduplicator(), DefaultCrossSenderDeduplicator()).of(events, instruments, setOf(EventId("d"))) { origins[it] }.kept
            assertEquals(d.copy(saidNotTo = wallet), kept.single { it.id.value == "d" })
            assertEquals(joined, loads(*events.toTypedArray()), "without the answer")
        }
    }
}
