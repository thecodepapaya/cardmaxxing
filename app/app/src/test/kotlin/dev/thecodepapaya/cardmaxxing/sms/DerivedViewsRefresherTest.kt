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
}
