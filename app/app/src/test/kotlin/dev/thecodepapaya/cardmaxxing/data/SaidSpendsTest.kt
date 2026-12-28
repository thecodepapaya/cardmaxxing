package dev.thecodepapaya.cardmaxxing.data

import dev.thecodepapaya.cardmaxxing.core.model.EventId
import dev.thecodepapaya.cardmaxxing.core.model.EventSource
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentId
import dev.thecodepapaya.cardmaxxing.core.model.Paise
import dev.thecodepapaya.cardmaxxing.core.model.ParserVersion
import dev.thecodepapaya.cardmaxxing.core.model.PaymentReceived
import dev.thecodepapaya.cardmaxxing.core.model.Rail
import dev.thecodepapaya.cardmaxxing.core.model.RawSmsId
import dev.thecodepapaya.cardmaxxing.core.model.Spend
import dev.thecodepapaya.cardmaxxing.sms.T0
import dev.thecodepapaya.cardmaxxing.sms.card
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The user's "This was a spend" (phone-data-model.md 8.2, P98). Synthetic data. */
class SaidSpendsTest {
    private val db = TestDatabase.open()
    private val data = DataModule(db)
    private val events = data.events

    private fun source(raw: String) = EventSource.Sms(RawSmsId(raw), ParserVersion(8, 1))
    private fun spend(raw: String) = Spend(
        EventId("sms:$raw:0"), InstrumentId("card-1"), T0, source(raw), Paise(50_000), Rail.UPI, "TEST USER", "test user", null, null, null,
    )

    private fun said() = runBlocking { events.observeSaidSpends().first() }

    @After
    fun close() = db.close()

    @Test
    fun anAnswerIsKeptWhenEventsAreMadeAgainAndCanBeTakenBack() = runBlocking {
        data.instruments.insert(card("4821").copy(id = InstrumentId("card-1")))
        val paid = spend("raw-1")
        events.replaceForRawSms(RawSmsId("raw-1"), listOf(paid))
        assertTrue(events.setSaidSpend(paid.id, true, T0))
        assertTrue("twice is once", events.setSaidSpend(paid.id, true, T0.plusSeconds(5)))
        assertEquals(setOf(paid.id), said())

        events.resetDerived()
        assertEquals(setOf(paid.id), said())
        events.replaceForRawSms(RawSmsId("raw-1"), listOf(paid))
        assertEquals("the stored event is as its message told it", listOf(paid), events.getAll())

        assertTrue(events.setSaidSpend(paid.id, false, T0))
        assertEquals(emptySet<EventId>(), said())
    }

    @Test
    fun takingItBackAlsoForgetsTheAnswerOnACopyOfThePayment() = runBlocking {
        data.instruments.insert(card("4821").copy(id = InstrumentId("card-1")))
        val (kept, copy) = spend("raw-1") to spend("raw-2")
        events.replaceForRawSms(RawSmsId("raw-1"), listOf(kept))
        events.replaceForRawSms(RawSmsId("raw-2"), listOf(copy))
        assertTrue(events.setSaidSpend(copy.id, true, T0))
        events.markDuplicates(mapOf(copy.id to kept.id))
        assertTrue(events.setSaidSpend(kept.id, false, T0))
        assertEquals(emptySet<EventId>(), said())
    }

    @Test
    fun onlyASpendCanBeSaidToBeOne() = runBlocking {
        data.instruments.insert(card("4821").copy(id = InstrumentId("card-1")))
        val got = PaymentReceived(EventId("sms:raw-1:0"), InstrumentId("card-1"), T0, source("raw-1"), Paise(50_000), Rail.UPI, null)
        events.replaceForRawSms(RawSmsId("raw-1"), listOf(got))
        assertFalse(events.setSaidSpend(got.id, true, T0))
        assertFalse(events.setSaidSpend(EventId("sms:none:0"), true, T0))
        assertEquals(emptySet<EventId>(), said())
    }
}
