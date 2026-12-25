package dev.thecodepapaya.cardmaxxing.sms

import dev.thecodepapaya.cardmaxxing.core.domain.DefaultBalanceTracker
import dev.thecodepapaya.cardmaxxing.core.domain.DefaultUpiDeduplicator
import dev.thecodepapaya.cardmaxxing.core.model.BalanceKind
import dev.thecodepapaya.cardmaxxing.core.model.BalanceReading
import dev.thecodepapaya.cardmaxxing.core.model.EventId
import dev.thecodepapaya.cardmaxxing.core.model.EventSource
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentKind
import dev.thecodepapaya.cardmaxxing.core.model.Paise
import dev.thecodepapaya.cardmaxxing.core.model.ParserVersion
import dev.thecodepapaya.cardmaxxing.core.model.Rail
import dev.thecodepapaya.cardmaxxing.core.model.RawSmsId
import dev.thecodepapaya.cardmaxxing.core.model.Spend
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DerivedViewsRefresherTest {

    private fun upiSpend(id: String, instrument: dev.thecodepapaya.cardmaxxing.core.model.Instrument, balance: Long?) = Spend(
        id = EventId("sms:$id:0"),
        instrumentId = instrument.id,
        occurredAt = T0.plusSeconds(id.length.toLong()),
        source = EventSource.Sms(RawSmsId(id), ParserVersion(1, 11)),
        amount = Paise(64050),
        rail = Rail.UPI,
        merchantRaw = "BLUE KETTLE CAFE",
        merchantKey = "blue kettle cafe",
        category = null,
        upiRef = "600112345678",
        balanceAfter = balance?.let { BalanceReading(BalanceKind.AVAILABLE_BALANCE, Paise(it)) },
    )

    @Test
    fun `upi duplicates are marked and their balance readings still anchor the balance`() = runTest {
        val creditCard = card("4821")
        val account = card("345", InstrumentKind.BANK_ACCOUNT)
        val onCard = upiSpend("a", creditCard, null)
        val onAccount = upiSpend("bb", account, 1_000_000)
        val store = MemoryDerivedStore(listOf(creditCard, account), listOf(onAccount, onCard))

        DerivedViewsRefresher(store, DefaultUpiDeduplicator(), DefaultBalanceTracker()).refresh()

        // UPI on a credit card is card spend: the bank-account copy is the duplicate.
        assertEquals(mapOf(onAccount.id to onCard.id), store.duplicates)
        assertEquals(1, store.anchors.size)
        val anchor = store.anchors.single()
        assertEquals(account.id, anchor.instrumentId)
        assertEquals(BalanceKind.AVAILABLE_BALANCE, anchor.kind)
        assertEquals(Paise(1_000_000), anchor.amount)
    }

    @Test
    fun `no events gives no anchors`() = runTest {
        val store = MemoryDerivedStore(listOf(card()), emptyList())
        DerivedViewsRefresher(store, DefaultUpiDeduplicator(), DefaultBalanceTracker()).refresh()
        assertEquals(emptyMap<EventId, EventId>(), store.duplicates)
        assertEquals(0, store.anchors.size)
    }

    private fun cardSpend(id: String, instrument: dev.thecodepapaya.cardmaxxing.core.model.Instrument, balance: Long? = null) =
        upiSpend(id, instrument, balance).copy(rail = Rail.CARD, upiRef = null)

    private fun refresher(store: MemoryDerivedStore, listed: Set<String>) = DerivedViewsRefresher(
        store, DefaultUpiDeduplicator(), DefaultBalanceTracker(),
        crossSender = dev.thecodepapaya.cardmaxxing.core.domain.DefaultCrossSenderDeduplicator(),
        listedSenders = { listed },
    )

    @Test
    fun `a payment a shop also reported adds nothing, not even its balance reading, on a listed bank's card`() = runTest {
        val creditCard = card("4821")
        val fromShop = cardSpend("shop", creditCard, balance = 4_000_000)
        val fromBank = cardSpend("bank", creditCard)
        val store = MemoryDerivedStore(listOf(creditCard), listOf(fromShop, fromBank))
        store.arrivals = mapOf(
            RawSmsId("shop") to Arrival("ACMEST", T0),
            RawSmsId("bank") to Arrival(SENDER_KEY, T0.plusSeconds(120)),
        )

        refresher(store, listed = setOf(SENDER_KEY)).refresh()

        assertEquals(emptyMap<EventId, EventId>(), store.duplicates)
        assertTrue(store.anchors.isEmpty())
    }

    @Test
    fun `a payment two counted senders reported is marked, and both balance readings are used`() = runTest {
        val creditCard = card("4821").copy(countedSenders = listOf("TDWTRB", "TDWALT"))
        val first = cardSpend("one", creditCard, balance = 4_000_000)
        val second = cardSpend("two", creditCard)
        val store = MemoryDerivedStore(listOf(creditCard), listOf(first, second))
        store.arrivals = mapOf(RawSmsId("one") to Arrival("TDWTRB", T0), RawSmsId("two") to Arrival("TDWALT", T0.plusSeconds(120)))

        refresher(store, listed = emptySet()).refresh()

        assertEquals(mapOf(second.id to first.id), store.duplicates)
        assertEquals(Paise(4_000_000), store.anchors.single().amount)
    }

    @Test
    fun `a sender that counts on no card, or was never read, is nobody's bank unless a card is known by it`() = runTest {
        val creditCard = card("4821")
        val store = MemoryDerivedStore(listOf(creditCard), listOf(cardSpend("shop", creditCard), cardSpend("bank", creditCard)))
        store.arrivals = mapOf(RawSmsId("shop") to Arrival("ACMEST", T0), RawSmsId("bank") to Arrival(SENDER_KEY, T0.plusSeconds(120)))
        val r = refresher(store, listed = setOf(SENDER_KEY))
        assertEquals(listOf(true, false, true), listOf("ACMEST", SENDER_KEY, "NEWBNK").map { r.reportsNoCard(it) })

        // A rebuild starts with no events: the card still says whose it is.
        val found = MemoryDerivedStore(listOf(card("4821", issuer = "sender:NEWBNK").copy(countedSenders = listOf("NEWTWO"))), emptyList())
        assertEquals(listOf(false, false, true), listOf("NEWBNK", "NEWTWO", "ACMEST").map { refresher(found, listed = emptySet()).reportsNoCard(it) })
    }

    @Test
    fun `two listed senders, messages far apart, and the same sender twice are all left alone`() = runTest {
        val creditCard = card("4821")
        val a = cardSpend("a", creditCard)
        val b = cardSpend("bb", creditCard)
        val store = MemoryDerivedStore(listOf(creditCard), listOf(a, b))

        store.arrivals = mapOf(RawSmsId("a") to Arrival(SENDER_KEY, T0), RawSmsId("bb") to Arrival("TDWTRB", T0.plusSeconds(60)))
        refresher(store, listed = setOf(SENDER_KEY, "TDWTRB")).refresh()
        assertEquals(emptyMap<EventId, EventId>(), store.duplicates)

        store.arrivals = mapOf(RawSmsId("a") to Arrival(SENDER_KEY, T0), RawSmsId("bb") to Arrival("ACMEST", T0.plusSeconds(3_600)))
        refresher(store, listed = setOf(SENDER_KEY)).refresh()
        assertEquals(emptyMap<EventId, EventId>(), store.duplicates)

        store.arrivals = mapOf(RawSmsId("a") to Arrival("ACMEST", T0), RawSmsId("bb") to Arrival("ACMEST", T0.plusSeconds(60)))
        refresher(store, listed = emptySet()).refresh()
        assertEquals(emptyMap<EventId, EventId>(), store.duplicates)
    }
}
