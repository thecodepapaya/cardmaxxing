package dev.thecodepapaya.cardmaxxing.data

import dev.thecodepapaya.cardmaxxing.core.model.Event
import dev.thecodepapaya.cardmaxxing.core.model.EventId
import dev.thecodepapaya.cardmaxxing.core.model.EventSource
import dev.thecodepapaya.cardmaxxing.core.model.ForeignAmount
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentId
import dev.thecodepapaya.cardmaxxing.core.model.Paise
import dev.thecodepapaya.cardmaxxing.core.model.ParserVersion
import dev.thecodepapaya.cardmaxxing.core.model.Rail
import dev.thecodepapaya.cardmaxxing.core.model.RawSmsId
import dev.thecodepapaya.cardmaxxing.core.model.RupeeSource
import dev.thecodepapaya.cardmaxxing.core.model.Spend
import dev.thecodepapaya.cardmaxxing.core.model.isUnconverted
import dev.thecodepapaya.cardmaxxing.sms.T0
import dev.thecodepapaya.cardmaxxing.sms.card
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The rupee value the user types for a payment in another currency (phone-data-model.md 8.8). Synthetic data. */
class RupeeAmountsTest {
    private val db = TestDatabase.open()
    private val data = DataModule(db)
    private val events = data.events
    private val card = card("4821").copy(id = InstrumentId("card-1"))
    private val abroad = spend("raw-1", Paise.ZERO, ForeignAmount(2_500, "USD"))

    private fun spend(raw: String, amount: Paise, foreign: ForeignAmount?) = Spend(
        EventId("sms:$raw:0"), InstrumentId("card-1"), T0, EventSource.Sms(RawSmsId(raw), ParserVersion(8, 1)), amount, Rail.CARD,
        "ACME STORE", "acme store", null, null, null, foreign, international = foreign != null,
    )

    private fun stored(e: Event) = runBlocking { events.getAll().single { it.id == e.id } as Spend }

    @After
    fun close() = db.close()

    @Test
    fun aTypedValueCountsEverywhereCanBeChangedAndTakenBack() = runBlocking {
        data.instruments.insert(card)
        events.replaceForRawSms(RawSmsId("raw-1"), listOf(abroad))
        assertTrue(stored(abroad).isUnconverted)

        assertTrue(events.setRupees(abroad.id, Paise(210_000), T0))
        assertTrue(events.setRupees(abroad.id, Paise(210_455), T0))
        val counted = stored(abroad)
        assertEquals(Paise(210_455) to ForeignAmount(2_500, "USD", RupeeSource.USER), counted.amount to counted.foreign)
        assertEquals(listOf(counted), events.observeAll().first())
        assertEquals(listOf(counted), events.forRawSms(RawSmsId("raw-1")))

        // The message is read again: its event is replaced and the user's value stays.
        events.replaceForRawSms(RawSmsId("raw-1"), listOf(abroad.copy(merchantRaw = "ACME")))
        assertEquals(Paise(210_455), stored(abroad).amount)
        events.recategorise { _, _ -> "shopping" }
        assertEquals("the stored event holds what the message said", 2_500L to "USD", db.eventDao().getAll().single().let { it.amount to it.currency })

        assertTrue(events.setRupees(abroad.id, null, T0))
        assertTrue(stored(abroad).isUnconverted)
    }

    @Test
    fun rupeesTheBankStatedAreNeverReplaced() = runBlocking {
        data.instruments.insert(card)
        events.replaceForRawSms(RawSmsId("raw-1"), listOf(abroad))
        assertTrue(events.setRupees(abroad.id, Paise(200_000), T0))
        val told = spend("raw-1", Paise(210_455), ForeignAmount(2_500, "USD", RupeeSource.STATED))
        events.replaceForRawSms(RawSmsId("raw-1"), listOf(told))
        assertEquals(told, stored(told))
        assertFalse(events.setRupees(told.id, Paise(1), T0))
        assertFalse(events.setRupees(EventId("sms:none:0"), Paise(1), T0))
        assertTrue(runCatching { events.setRupees(abroad.id, Paise.ZERO, T0) }.isFailure)
    }
}
