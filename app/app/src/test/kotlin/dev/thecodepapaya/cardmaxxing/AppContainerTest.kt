package dev.thecodepapaya.cardmaxxing

import android.app.Application
import dev.thecodepapaya.cardmaxxing.core.model.EventId
import dev.thecodepapaya.cardmaxxing.core.model.EventSource
import dev.thecodepapaya.cardmaxxing.core.model.ForeignAmount
import dev.thecodepapaya.cardmaxxing.core.model.Paise
import dev.thecodepapaya.cardmaxxing.core.model.ParserVersion
import dev.thecodepapaya.cardmaxxing.core.model.Rail
import dev.thecodepapaya.cardmaxxing.core.model.RawSmsId
import dev.thecodepapaya.cardmaxxing.core.model.RupeeSource
import dev.thecodepapaya.cardmaxxing.core.model.Spend
import dev.thecodepapaya.cardmaxxing.core.ports.SenderStanding
import dev.thecodepapaya.cardmaxxing.core.ports.SenderVerdict
import dev.thecodepapaya.cardmaxxing.data.TestDatabase
import dev.thecodepapaya.cardmaxxing.pack.CurrentPack
import dev.thecodepapaya.cardmaxxing.pack.PackPart
import dev.thecodepapaya.cardmaxxing.pack.TestPacks
import dev.thecodepapaya.cardmaxxing.sms.card
import dev.thecodepapaya.cardmaxxing.sms.spendTemplate
import java.time.Instant
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class AppContainerTest {
    private var failures = 0
    private var opened = 0
    private val template = spendTemplate(id = "nwb-cc-spend-v9")
    private val packs = CurrentPack(TestPacks.pack(3, TestPacks.parts(templates = listOf(template), banks = mapOf("nwb" to listOf("NWBALT")))))
    private val container = AppContainer(RuntimeEnvironment.getApplication(), packs) {
        if (failures-- > 0) error("keystore busy")
        opened++
        TestDatabase.open(it)
    }

    @Test
    fun `sms works after a first open that failed, and is built once`() {
        failures = 1
        assertNull(container.sms)
        val sms = container.sms
        assertNotNull(sms)
        assertSame(sms, container.sms)
        assertEquals(1, opened)
    }

    @Test
    fun `net works after a first open that failed, and so does the template backend`() {
        failures = 2
        assertNull(container.net)
        val offline = container.templateBackend
        val net = container.net
        assertNotNull(net)
        assertSame(net, container.net)
        assertSame(net!!.templateBackend, container.templateBackend)
        assert(offline !== container.templateBackend)
    }

    @Test
    fun `a value that failed is tried again and a built one is kept`() {
        var calls = 0
        val kept = KeptOnSuccess("test", "it") { if (++calls < 3) error("not yet") else "built $calls" }
        assertNull(kept.getOrNull())
        assertNull(kept.getOrNull())
        assertEquals("built 3", kept.getOrNull())
        assertEquals("built 3", kept.getOrNull())
    }

    @Test
    fun `the sync is null while the database does not open, not an error`() {
        failures = 1
        assertNull(container.packSync())
        assertNotNull(container.packSync())
    }

    @Test
    fun `the sms graph reads messages of the pack's banks from the start`() = runBlocking {
        val sms = container.sms!!
        assertEquals("nothing is read before it is asked for", emptySet<String>(), sms.senders.knownKeys())
        sms.senders.refresh()
        assertEquals(SenderVerdict.Known("NWBALT", SenderStanding.BANK_LIST, "nwb"), sms.senders.filter.classify("AD-NWBALT-S"))
        assertEquals(SenderVerdict.Unknown("TDWTRB", 'S'), sms.senders.filter.classify("AD-TDWTRB-S"))
    }

    @Test
    fun `a pack with new exchange rates estimates the payments that have none`() = runBlocking {
        // As after an earlier start: everything this pack sets off is done.
        container.data.syncState.setPackApplied(PackPart.entries.associate { it.id to packs.pack.sha256(it) })
        container.warmUp()
        val events = container.data.events
        val card = card("4821")
        container.data.instruments.insert(card)
        val abroad = Spend(
            EventId("sms:raw-1:0"), card.id, Instant.parse("2026-12-24T06:30:00Z"), EventSource.Sms(RawSmsId("raw-1"), ParserVersion(9, 1)),
            Paise.ZERO, Rail.CARD, "STREAMBOX.COM", "streambox.com", "entertainment", null, null, foreign = ForeignAmount(2_500, "USD"), international = true,
        )
        events.replaceForRawSms(RawSmsId("raw-1"), listOf(abroad))
        suspend fun value() = (events.getAll().single() as Spend).let { it.amount to it.foreign!!.rupees }
        container.warmUp()
        assertEquals("the same pack sets nothing off", Paise.ZERO to null, value())

        val rates = """{"currencies":["USD"],"days":[{"date":"2026-12-24","rates":[84000000]}],"format":1,"source":"ecb"}"""
        packs.switchTo(TestPacks.pack(4, TestPacks.parts(templates = listOf(template), parts = mapOf(PackPart.FX_RATES to rates.toByteArray()))))
        container.warmUp()
        assertEquals("with the default fee and GST", Paise(218_673) to RupeeSource.ESTIMATED, value())
    }
}
