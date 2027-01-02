package dev.thecodepapaya.cardmaxxing

import android.Manifest
import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import androidx.work.Configuration
import androidx.work.CoroutineWorker
import androidx.work.WorkManager
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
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
import dev.thecodepapaya.cardmaxxing.sms.SmsWork
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowContentResolver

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

    @Test
    fun `other rules than the inbox was read by queue the import, and the same ones or no import yet do not`() = runBlocking {
        val app = RuntimeEnvironment.getApplication()
        // Its work is only queued here: a worker that never ends.
        val idle = object : WorkerFactory() {
            override fun createWorker(context: Context, name: String, params: WorkerParameters) = object : CoroutineWorker(context, params) {
                override suspend fun doWork(): Result = awaitCancellation()
            }
        }
        WorkManager.initialize(app, Configuration.Builder().setWorkerFactory(idle).build())
        shadowOf(app).grantPermissions(Manifest.permission.READ_SMS)
        ShadowContentResolver.registerProviderInternal("sms", EmptyInbox())
        fun queued() = WorkManager.getInstance(app).getWorkInfosForUniqueWork(SmsWork.BACKFILL_WORK).get().size
        container.warmUp()
        assertEquals("onboarding starts the first import, not this", 0, queued())

        val sms = container.sms!!
        sms.runBackfill({ false }, {}, {}).let { assertEquals(true, it.finished) }
        container.warmUp()
        assertEquals("everything was read by these rules", 0, queued())

        packs.switchTo(TestPacks.pack(4, TestPacks.parts(templates = listOf(template), banks = mapOf("nwb" to listOf("NWBALT", "NWBNEW")), shops = listOf("ACMEST"))))
        container.warmUp()
        assertEquals("the operators' list changes weekly and reads nothing again by itself", 0, queued())

        packs.switchTo(TestPacks.pack(5, TestPacks.parts(templates = listOf(template, spendTemplate(id = "nwb-cc-spend-v10")))))
        container.warmUp()
        assertEquals(1, queued())
        container.warmUp()
        assertEquals("one job, however often it is asked for", 1, queued())
    }
}

/** The phone's SMS provider with no message in it. */
internal class EmptyInbox : ContentProvider() {
    override fun onCreate() = true
    override fun query(uri: Uri, projection: Array<String>?, selection: String?, args: Array<String>?, sort: String?): Cursor =
        MatrixCursor(arrayOf("_id", "address", "body", "date", "date_sent"))
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, args: Array<String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<String>?) = 0
}
