package dev.thecodepapaya.cardmaxxing.pack

import android.app.Application
import androidx.room3.executeSQL
import androidx.room3.withWriteTransaction
import dev.thecodepapaya.cardmaxxing.core.model.template.SmsTemplate
import dev.thecodepapaya.cardmaxxing.core.model.template.TemplateStatus
import dev.thecodepapaya.cardmaxxing.data.DataModule
import dev.thecodepapaya.cardmaxxing.data.TestDatabase
import dev.thecodepapaya.cardmaxxing.net.CatalogKeys
import dev.thecodepapaya.cardmaxxing.net.Fixtures
import dev.thecodepapaya.cardmaxxing.net.MockApiServer
import dev.thecodepapaya.cardmaxxing.net.PackSync
import dev.thecodepapaya.cardmaxxing.net.PackSyncResult
import dev.thecodepapaya.cardmaxxing.sms.T0
import dev.thecodepapaya.cardmaxxing.sms.spendTemplate
import java.time.Clock
import java.time.ZoneOffset
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** data-pack.md section 8: the daily sync, what is stored, and which pack is active after a restart. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class PackSyncTest {
    private val server = MockApiServer()
    private val db = TestDatabase.open(RuntimeEnvironment.getApplication())
    private val data = DataModule(db)
    private var installed = 0
    private val a = spendTemplate(id = "nwb-a-v1")
    private val b = spendTemplate(id = "nwb-b-v1")

    /** The app as one process has it: [bundled] in the app, whatever the database holds. */
    private inner class Phone(bundled: Pack = bundled(10), keys: CatalogKeys = Fixtures.testKeys) {
        val current = CurrentPack(bundled)
        val clock: Clock = Clock.fixed(T0, ZoneOffset.UTC)
        val store = PackStore(data, current, keys, clock)
        val sync = PackSync(server.client(), keys, current, store, data.syncState, { installed++ }, clock)
        val version get() = current.pack.version
    }

    private fun bundled(version: Long, templates: List<SmsTemplate> = listOf(a)) = TestPacks.pack(version, TestPacks.parts(templates = templates))

    @After
    fun close() {
        server.close()
        db.close()
    }

    /** The server's live pack; the parts are served by hash. */
    private fun serve(version: Long, parts: Map<PackPart, ByteArray>) {
        server.requests.clear()
        val signed = TestPacks.signed(version, parts)
        server.on("GET", "/v1/pack/manifest") {
            if (server.requests.last().headers["if-none-match"] == "\"$version\"") MockApiServer.Reply(304) else MockApiServer.Reply(200, signed)
        }
        parts.values.forEach { bytes -> server.on("GET", "/v1/pack/parts/${Pack.sha256(bytes)}") { MockApiServer.Reply(200, bytes) } }
    }

    private fun downloads() = server.requests.count { it.path.startsWith("/v1/pack/parts/") }
    private suspend fun status(id: String) = data.templates.get(id)?.template?.status

    @Test
    fun `only the parts the phone does not have are downloaded, and all of it is stored`() = runBlocking {
        val phone = Phone()
        val parts = TestPacks.parts(templates = listOf(b), withdrawn = setOf(a.id))
        serve(11, parts)

        assertEquals(PackSyncResult.Installed(11), phone.sync.run())

        assertEquals("only the templates differ from the bundled pack", 1, downloads())
        assertEquals("\"10\"", server.requests.first().headers["if-none-match"])
        assertTrue(server.requests.none { "x-app-token" in it.headers })
        assertEquals(11L, phone.version)
        assertEquals(11L, data.syncState.packVersion())
        assertEquals(T0, data.syncState.lastDailySyncAt())
        assertEquals(1, installed)
        assertEquals(TemplateStatus.ACTIVE, status(b.id))
        assertEquals(TemplateStatus.WITHDRAWN, status(a.id))
        for ((part, bytes) in parts) assertArrayEquals(part.id, bytes, data.packs.part(Pack.sha256(bytes)))

        assertEquals(PackSyncResult.UpToDate(11), phone.sync.run())
        assertEquals(1, downloads())
        assertEquals("a restart finds it again", 11L, Phone().also { it.store.load() }.version)
    }

    /** data-pack.md section 4: the only way the server can change a format under a released app, so the app must pass over what is newer. */
    @Test
    fun `a pack with a part and formats this app does not know is installed without them`() = runBlocking {
        val phone = Phone()
        val parts = TestPacks.parts(templates = listOf(b))
        serve(11, parts)
        val unknown = listOf(TestPacks.entry("golf_courses", ByteArray(3))) +
            PackPart.entries.map { TestPacks.entry(it.id, "{\"format\":2}".toByteArray(), format = 2) }
        val signed = TestPacks.sign(
            TestPacks.manifest(11, parts) { m ->
                m + ("parts" to JsonArray(unknown + m.getValue("parts").jsonArray + TestPacks.entry("mcc", ByteArray(9_000_000), format = 3))) + ("more" to JsonPrimitive(1))
            },
        )
        server.on("GET", "/v1/pack/manifest") { MockApiServer.Reply(200, signed) }

        assertEquals(PackSyncResult.Installed(11), phone.sync.run())

        assertEquals("nothing unknown is asked for", listOf("/v1/pack/parts/${Pack.sha256(parts.getValue(PackPart.TEMPLATES))}"), server.requests.map { it.path }.filter { "parts" in it })
        assertTrue(phone.current.pack.entries.values.all { it.format == 1L })
        assertEquals(TemplateStatus.ACTIVE, status(b.id))
        assertEquals("a restart reads it again", 11L, Phone().also { it.store.load() }.version)
    }

    @Test
    fun `a server without a pack, or with an older one, changes nothing`() = runBlocking {
        val phone = Phone()
        assertEquals(PackSyncResult.UpToDate(10), phone.sync.run())
        serve(9, TestPacks.parts(templates = listOf(b)))
        assertEquals(PackSyncResult.UpToDate(10), phone.sync.run())
        assertEquals(0, downloads())
        assertEquals(0, installed)
        assertNull(status(b.id))
        assertEquals("the check itself worked", T0, data.syncState.lastDailySyncAt())
    }

    @Test
    fun `a pack with one bad part is refused whole and the active one stays`() = runBlocking {
        val phone = Phone()
        val noRules = """{"format_version":1,"description":"d","pattern_input":[],"rules":[]}""".toByteArray()
        serve(11, TestPacks.parts(templates = listOf(b), parts = mapOf(PackPart.SCRUB_RULES to noRules)))
        val before = phone.current.pack

        val result = phone.sync.run()

        assertTrue("$result", result is PackSyncResult.Refused && "scrub_rules" in result.reason)
        assertSame("the old rules stay", before, phone.current.pack)
        assertNull(status(b.id))
        assertEquals(emptyList<Long>(), data.packs.versions())
        assertEquals(0, installed)
    }

    /** data-pack.md section 17. */
    @Test
    fun `words that are no words refuse the pack, new ones come with it, and the same ones are not compiled again`() = runBlocking {
        val phone = Phone()
        val text = "Rs 500 zapped on Card XX4321 at ACME STORE"
        fun reads() = phone.current.pack.wording.detector.detect("NWBANK", text).likelyEvent
        serve(11, TestPacks.parts(parts = mapOf(PackPart.PARSE_RULES to TestPacks.parseRulesPart(mapOf("money_out" to listOf("zap+ed"))))))
        val result = phone.sync.run()
        assertTrue("$result", result is PackSyncResult.Refused && "parse_rules" in result.reason)
        assertEquals(10L to false, phone.version to reads())

        val taught = mapOf(PackPart.PARSE_RULES to TestPacks.parseRulesPart(mapOf("money_out" to listOf("zapped"))))
        serve(12, TestPacks.parts(parts = taught))
        assertEquals(PackSyncResult.Installed(12), phone.sync.run())
        assertTrue(reads())

        val wording = phone.current.pack.wording
        serve(13, TestPacks.parts(templates = listOf(b), parts = taught))
        assertEquals(PackSyncResult.Installed(13), phone.sync.run())
        assertSame(wording, phone.current.pack.wording)
    }

    @Test
    fun `other bytes than the signed ones are refused, a server that fails is asked again`() = runBlocking {
        val phone = Phone()
        val parts = TestPacks.parts(templates = listOf(b))
        val templates = parts.getValue(PackPart.TEMPLATES)
        val path = "/v1/pack/parts/${Pack.sha256(templates)}"
        serve(11, parts)
        for (bytes in listOf(templates + 0, templates.copyOf(templates.size - 1), templates.copyOf().also { it[5] = 0 })) {
            server.on("GET", path) { MockApiServer.Reply(200, bytes) }
            assertTrue(phone.sync.run() is PackSyncResult.Refused)
        }
        server.on("GET", path) { MockApiServer.Reply(503) }
        assertTrue(phone.sync.run() is PackSyncResult.Failed)
        server.on("GET", "/v1/pack/manifest") { MockApiServer.Reply(200, Fixtures.bytes("pack/pack.tampered.json")) }
        assertTrue(phone.sync.run() is PackSyncResult.Refused)
        assertEquals(10L, phone.version)
        assertEquals(emptyList<Long>(), data.packs.versions())
    }

    /** A proxy's error page has no size anybody agreed on: it is a server to ask again, never a pack that was refused. */
    @Test
    fun `an error page longer than the file asked for is still a server that fails`() = runBlocking {
        val phone = Phone()
        val parts = TestPacks.parts(templates = listOf(b))
        val page = ByteArray(200_000) { ' '.code.toByte() }
        serve(11, parts)
        server.on("GET", "/v1/pack/parts/${Pack.sha256(parts.getValue(PackPart.TEMPLATES))}") { MockApiServer.Reply(502, page) }
        assertTrue(phone.sync.run() is PackSyncResult.Failed)
        server.on("GET", "/v1/pack/manifest") { MockApiServer.Reply(503, page) }
        assertTrue(phone.sync.run() is PackSyncResult.Failed)
        assertNull("asked again at the next chance", data.syncState.lastDailySyncAt())
        server.on("GET", "/v1/pack/manifest") { MockApiServer.Reply(200, page) }
        assertTrue("too long for a manifest", phone.sync.run() is PackSyncResult.Refused)
        assertEquals(10L, phone.version)
    }

    @Test
    fun `the pack before is kept, older ones and their parts are not`() = runBlocking {
        val phone = Phone()
        val eleven = TestPacks.parts(templates = listOf(b))
        val twelve = TestPacks.parts(templates = listOf(a, b))
        for ((version, parts) in listOf(11L to eleven, 12L to twelve, 13L to TestPacks.parts())) {
            serve(version, parts)
            assertEquals(PackSyncResult.Installed(version), phone.sync.run())
        }
        assertEquals(listOf(13L, 12L), data.packs.versions())
        assertNull(data.packs.part(Pack.sha256(eleven.getValue(PackPart.TEMPLATES))))
    }

    @Test
    fun `a damaged pack falls back to the one before, and does not bring a withdrawn template back`() = runBlocking {
        val phone = Phone()
        serve(11, TestPacks.parts(templates = listOf(a, b)))
        phone.sync.run()
        val twelve = TestPacks.parts(withdrawn = setOf(a.id))
        serve(12, twelve)
        phone.sync.run()
        assertEquals(TemplateStatus.WITHDRAWN, status(a.id))
        val part = twelve.getValue(PackPart.TEMPLATES)
        data.packs.put(12, data.packs.signed(12)!!, mapOf(Pack.sha256(part) to part.copyOf().also { it[0] = 0 }), T0)

        val later = Phone().also { it.store.load() }

        assertEquals(11L, later.version)
        assertEquals(11L, data.syncState.packVersion())
        assertEquals(listOf(11L), data.packs.versions())
        assertEquals(TemplateStatus.WITHDRAWN, status(a.id))
        assertEquals("the newest is downloaded again", PackSyncResult.Installed(12), later.sync.run())
    }

    @Test
    fun `a newer pack in an updated app replaces the stored ones, and an app without their key cannot use them`() = runBlocking {
        serve(11, TestPacks.parts(templates = listOf(b)))
        Phone().sync.run()
        val otherKey = CatalogKeys.of(mapOf("prod-1" to CatalogKeys.TEST_PUBLIC_KEY_BASE64), allowTestKey = true)
        assertEquals("bundled again", 10L, Phone(keys = otherKey).also { it.store.load() }.version)
        assertEquals(emptyList<Long>(), data.packs.versions())

        serve(11, TestPacks.parts(templates = listOf(b)))
        Phone().sync.run()
        val updated = Phone(bundled(20, listOf(a, b))).also { it.store.load() }
        assertEquals(20L, updated.version)
        assertEquals(20L, data.syncState.packVersion())
        assertEquals(emptyList<Long>(), data.packs.versions())
        assertEquals(TemplateStatus.ACTIVE, status(a.id))
    }

    @Test
    fun `the bundled pack's templates are there before any sync, also when only they changed`() = runBlocking {
        Phone().store.load()
        assertEquals(TemplateStatus.ACTIVE, status(a.id))
        data.syncState.setPackApplied(mapOf(PackPart.TEMPLATES.id to bundled(10).sha256(PackPart.TEMPLATES)))
        Phone(bundled(10, listOf(a, b))).store.load()
        assertEquals("a debug build with the same version", TemplateStatus.ACTIVE, status(b.id))
    }

    @Test
    fun `a database that fails while storing leaves everything as it was`() = runBlocking {
        val phone = Phone()
        phone.store.load()
        serve(11, TestPacks.parts(templates = listOf(b)))
        db.withWriteTransaction {
            executeSQL("CREATE TRIGGER full BEFORE INSERT ON pack_parts BEGIN SELECT RAISE(ABORT, 'disk full'); END")
        }
        assertTrue(runCatching { phone.sync.run() }.isFailure)
        assertEquals(10L, phone.version)
        assertEquals(10L, data.syncState.packVersion())
        assertEquals(emptyList<Long>(), data.packs.versions())
        assertNull(data.syncState.lastDailySyncAt())
    }

    @Test
    fun `a part of the largest size is stored and read back`() = runBlocking {
        val big = ByteArray(PackPart.CATALOG.maxBytes) { (it * 31).toByte() }
        data.packs.put(1, ByteArray(1), mapOf("big" to big), T0)
        assertArrayEquals(big, data.packs.part("big"))
        assertNull(data.packs.part("other"))
    }
}
