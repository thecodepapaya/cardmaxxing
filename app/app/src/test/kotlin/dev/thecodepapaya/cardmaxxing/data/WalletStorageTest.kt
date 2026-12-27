package dev.thecodepapaya.cardmaxxing.data

import dev.thecodepapaya.cardmaxxing.core.domain.DefaultBalanceTracker
import dev.thecodepapaya.cardmaxxing.core.domain.DefaultCrossSenderDeduplicator
import dev.thecodepapaya.cardmaxxing.core.domain.DefaultUpiDeduplicator
import dev.thecodepapaya.cardmaxxing.core.model.BalanceAnchor
import dev.thecodepapaya.cardmaxxing.core.model.BalanceKind
import dev.thecodepapaya.cardmaxxing.core.model.BalanceReading
import dev.thecodepapaya.cardmaxxing.core.model.Event
import dev.thecodepapaya.cardmaxxing.core.model.EventId
import dev.thecodepapaya.cardmaxxing.core.model.EventSource
import dev.thecodepapaya.cardmaxxing.core.model.Instrument
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentId
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentKind
import dev.thecodepapaya.cardmaxxing.core.model.Paise
import dev.thecodepapaya.cardmaxxing.core.model.ParserVersion
import dev.thecodepapaya.cardmaxxing.core.model.PaymentReceived
import dev.thecodepapaya.cardmaxxing.core.model.Rail
import dev.thecodepapaya.cardmaxxing.core.model.RawSmsId
import dev.thecodepapaya.cardmaxxing.core.model.Spend
import dev.thecodepapaya.cardmaxxing.data.repository.RekeyResult
import dev.thecodepapaya.cardmaxxing.sms.Arrival
import dev.thecodepapaya.cardmaxxing.sms.DerivedStore
import dev.thecodepapaya.cardmaxxing.sms.DerivedViewsRefresher
import java.time.Instant
import java.time.LocalDate
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** Wallets on the real schema (phone-data-model.md 8.7 and 10, P95). Invented providers and banks. */
class WalletStorageTest {
    private val db = TestDatabase.open()
    private val data = DataModule(db)
    private val t0 = Instant.parse("2026-12-20T09:15:00Z")
    private val pv = ParserVersion(1, 11)

    @After
    fun close() = db.close()

    private fun wallet(provider: String = "harbour-pay", name: String = "Harbour Pay") = Instrument(
        InstrumentId("wallet:$provider"), InstrumentKind.WALLET, provider, "", null, null, t0, RawSmsId("raw-$provider"), null, null, false, providerName = name,
    )

    private fun other(id: String, kind: InstrumentKind, last4: String, issuer: String = "harbour-pay") =
        Instrument(InstrumentId(id), kind, issuer, last4, null, null, t0, RawSmsId("raw-$id"), null, null, false)

    private fun sms(raw: String) = EventSource.Sms(RawSmsId(raw), pv)

    @Test
    fun aWalletIsStoredWithItsProviderAndFoundByItAlone() = runBlocking {
        data.instruments.insert(wallet())
        data.instruments.insert(wallet("brindle", "Brindle Money"))
        assertEquals(wallet(), data.instruments.find("harbour-pay", InstrumentKind.WALLET, ""))
        assertThrows(Exception::class.java) { runBlocking { data.instruments.insert(wallet().copy(id = InstrumentId("again"))) } }
        assertEquals(2, data.instruments.getAll().size)
    }

    /** Even when the wallet's provider and the bank share an id, and whatever the ending. */
    @Test
    fun aWalletNeverMergesWithACardOrAnAccount() = runBlocking {
        data.instruments.insert(wallet())
        listOf(other("a", InstrumentKind.BANK_ACCOUNT, "123"), other("b", InstrumentKind.CREDIT_CARD, "9123"), other("c", InstrumentKind.DEBIT_CARD, "9123")).forEach { data.instruments.insert(it) }
        data.instruments.insert(other("d", InstrumentKind.BANK_ACCOUNT, "7123", issuer = "sender:ZZTEST"))
        val merger = data.instrumentMerger
        merger.settleEndings()
        assertTrue(merger.rekey(InstrumentId("d"), "harbour-pay") is RekeyResult.Merged)
        assertEquals(wallet(), data.instruments.get(wallet().id))
        assertEquals(4, data.instruments.getAll().size)
        assertThrows(IllegalArgumentException::class.java) { runBlocking { merger.rekey(wallet().id, "northwind") } }
        assertThrows(IllegalArgumentException::class.java) { runBlocking { merger.lengthen(wallet().id, "1234") } }
        assertThrows(IllegalArgumentException::class.java) { runBlocking { data.instruments.setProduct(wallet().id, "some-card") } }
        Unit
    }

    @Test
    fun aMarkedLoadIsNeverWrittenAndARebuildKeepsNothingOfIt() = runBlocking {
        data.instruments.insert(wallet())
        data.instruments.insert(other("cc", InstrumentKind.CREDIT_CARD, "4321", issuer = "northwind"))
        val load = Spend(EventId("sms:r1:0"), InstrumentId("cc"), t0, sms("r1"), Paise(50_000), Rail.CARD, "HARBOUR PAY", "harbour pay", null, null, null)
        val got = PaymentReceived(
            EventId("sms:r2:0"), wallet().id, t0.plusSeconds(30), sms("r2"), Paise(50_000), Rail.OTHER,
            BalanceReading(BalanceKind.AVAILABLE_BALANCE, Paise(60_000)), expiresOn = LocalDate.of(2027, 1, 3),
        )
        val used = Spend(EventId("sms:r3:0"), wallet().id, t0.plusSeconds(90), sms("r3"), Paise(10_000), Rail.OTHER, null, null, null, null, null)
        data.events.replaceForRawSms(RawSmsId("r1"), listOf(load.copy(loadedTo = wallet().id)))
        data.events.replaceForRawSms(RawSmsId("r2"), listOf(got))
        data.events.replaceForRawSms(RawSmsId("r3"), listOf(used))
        assertEquals("what is worked out is not stored", setOf(load, got, used), data.events.getAll().toSet())

        val store = object : DerivedStore {
            override suspend fun instruments() = data.instruments.getAll()
            override suspend fun allEvents(): List<Event> = data.events.getAll()
            override suspend fun arrivals(ids: List<RawSmsId>) = ids.associateWith { Arrival("ZZTEST", t0) }
            override suspend fun markDuplicates(duplicateOf: Map<EventId, EventId>) = Unit
            override suspend fun replaceAnchors(anchors: List<BalanceAnchor>) = data.derivedCaches.replaceAnchors(anchors)
        }
        val refresher = DerivedViewsRefresher(store, DefaultUpiDeduplicator(), DefaultBalanceTracker(), DefaultCrossSenderDeduplicator())
        refresher.refresh()
        assertEquals(Paise(60_000), data.derivedCaches.anchors().single().amount)

        // Read again by a newer parser: the wallet's messages say something else now, and one says nothing.
        data.events.replaceForRawSms(RawSmsId("r2"), emptyList())
        data.events.replaceForRawSms(RawSmsId("r3"), emptyList())
        refresher.refresh()
        assertTrue(data.derivedCaches.anchors().isEmpty())
        assertEquals(load, data.events.getAll().single())
        data.instruments.deleteIfUnused(wallet().id)
        assertNull(data.instruments.get(wallet().id))
    }
}
