package dev.thecodepapaya.cardmaxxing

import android.app.Application
import dev.thecodepapaya.cardmaxxing.data.TestDatabase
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
    private val container = AppContainer(RuntimeEnvironment.getApplication()) {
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
    fun `the sync coordinator is null while the database does not open, not an error`() {
        failures = 1
        assertNull(container.syncCoordinator())
        assertNotNull(container.syncCoordinator())
    }

    @Test
    fun `an installed catalog is announced once it is stored`() = kotlinx.coroutines.runBlocking {
        val order = mutableListOf<String>()
        val stored = object : dev.thecodepapaya.cardmaxxing.net.CatalogStore {
            override suspend fun installedVersion(): Long? = 7
            override suspend fun install(
                bytes: ByteArray,
                envelope: dev.thecodepapaya.cardmaxxing.core.model.catalog.SignatureEnvelope,
                snapshot: dev.thecodepapaya.cardmaxxing.core.model.catalog.CatalogSnapshot,
                installedAt: java.time.Instant,
            ) {
                order += "stored"
            }
        }
        val store = DirectoryCatalogStore(stored) { order += "announced" }
        assertEquals(7L, store.installedVersion())
        assertEquals(emptyList<String>(), order)
        val snapshot = dev.thecodepapaya.cardmaxxing.ui.preview.FakeData.catalog
        store.install(ByteArray(0), dev.thecodepapaya.cardmaxxing.core.model.catalog.SignatureEnvelope(1, "ed25519", "k", 7, 0, "", ""), snapshot, java.time.Instant.EPOCH)
        assertEquals(listOf("stored", "announced"), order)
    }

    @Test
    fun `the sms graph reads messages with no catalog installed`() = kotlinx.coroutines.runBlocking {
        val sms = container.sms!!
        assertEquals(false, sms.hasCardList())
        // Only the banks' headers the app ships (D104), wired from the packaged file.
        val shipped = dev.thecodepapaya.cardmaxxing.core.parsing.detect.BankSenderList.bundled.issuers
        assertEquals(shipped.keys, sms.senders.knownKeys())
        val (key, bank) = shipped.entries.first()
        assertEquals(
            dev.thecodepapaya.cardmaxxing.core.ports.SenderVerdict.Known(key, dev.thecodepapaya.cardmaxxing.core.ports.SenderStanding.BANK_LIST, bank),
            sms.senders.filter.classify("AD-$key-S"),
        )
        assertEquals(
            dev.thecodepapaya.cardmaxxing.core.ports.SenderVerdict.Unknown("TDWTRB", 'S'),
            sms.senders.filter.classify("AD-TDWTRB-S"),
        )
    }
}
