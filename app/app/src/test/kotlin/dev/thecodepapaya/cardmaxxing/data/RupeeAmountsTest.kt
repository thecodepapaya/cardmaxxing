package dev.thecodepapaya.cardmaxxing.data

import dev.thecodepapaya.cardmaxxing.core.domain.DefaultBalanceTracker
import dev.thecodepapaya.cardmaxxing.core.domain.DefaultUpiDeduplicator
import dev.thecodepapaya.cardmaxxing.core.domain.ForeignEstimator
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
import dev.thecodepapaya.cardmaxxing.core.ports.FxRate
import dev.thecodepapaya.cardmaxxing.core.ports.FxRates
import dev.thecodepapaya.cardmaxxing.sms.DerivedViewsRefresher
import dev.thecodepapaya.cardmaxxing.sms.RepositoryDerivedStore
import dev.thecodepapaya.cardmaxxing.sms.T0
import dev.thecodepapaya.cardmaxxing.sms.card
import java.time.LocalDate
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

    private fun refresher(rate: Long, markup: Int?) = DerivedViewsRefresher(
        RepositoryDerivedStore(data), DefaultUpiDeduplicator(), DefaultBalanceTracker(),
        estimator = ForeignEstimator(
            { object : FxRates { override fun latest(currency: String, onOrBefore: LocalDate) = FxRate(rate, onOrBefore).takeIf { currency == "USD" } } },
            { markup?.let { mapOf("nw-aurora" to it) }.orEmpty() },
        ),
    )

    @Test
    fun anEstimateIsMadeOnceAndSurvivesARebuildUnderNewerRates() = runBlocking {
        data.instruments.insert(card.copy(productId = "nw-aurora"))
        events.replaceForRawSms(RawSmsId("raw-1"), listOf(abroad))
        val none = spend("raw-2", Paise.ZERO, ForeignAmount(1_000, "KWD"))
        events.replaceForRawSms(RawSmsId("raw-2"), listOf(none))
        refresher(84_000_000, markup = null).refresh()
        val first = stored(abroad)
        assertEquals("the default fee and GST are in it", Paise(218_673) to RupeeSource.ESTIMATED, first.amount to first.foreign!!.rupees)
        assertTrue(first.foreign!!.estimate!!.markupAssumed)
        assertTrue("no rate for it", stored(none).isUnconverted)

        // The rates change, the catalog learns the card's fee, and every message is read again.
        refresher(90_000_000, markup = 200).refresh()
        events.resetDerived()
        events.replaceForRawSms(RawSmsId("raw-1"), listOf(abroad))
        assertEquals(first, stored(abroad))
        refresher(90_000_000, markup = 200).refresh()
        assertEquals(first, stored(abroad))

        // The user's figure comes before it, and it counts again when that is removed.
        assertTrue(events.setRupees(abroad.id, Paise(215_000), T0))
        assertEquals(Paise(215_000) to RupeeSource.USER, stored(abroad).let { it.amount to it.foreign!!.rupees })
        assertTrue(events.setRupees(abroad.id, null, T0))
        assertEquals(first, events.observeAll().first().single { it.id == abroad.id })

        // A better reading of the message found another currency: the dollar rate does not count for it.
        val dinars = spend("raw-1", Paise.ZERO, ForeignAmount(2_500, "KWD"))
        events.replaceForRawSms(RawSmsId("raw-1"), listOf(dinars))
        assertTrue(stored(dinars).isUnconverted)

        // The bank's own word in the message comes before everything.
        val told = spend("raw-1", Paise(210_455), ForeignAmount(2_500, "USD", RupeeSource.STATED))
        events.replaceForRawSms(RawSmsId("raw-1"), listOf(told))
        assertEquals(told, stored(told))
    }

    @Test
    fun anEstimateIsMadeWhenTheRateArrivesLater() = runBlocking {
        data.instruments.insert(card.copy(productId = "nw-aurora"))
        events.replaceForRawSms(RawSmsId("raw-1"), listOf(abroad))
        DerivedViewsRefresher(RepositoryDerivedStore(data), DefaultUpiDeduplicator(), DefaultBalanceTracker()).refresh()
        assertTrue(stored(abroad).isUnconverted)
        refresher(84_000_000, markup = 0).refresh()
        assertEquals(Paise(210_000), stored(abroad).amount)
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
