package dev.thecodepapaya.cardmaxxing.net

import dev.thecodepapaya.cardmaxxing.core.model.serialization.CoreJson
import dev.thecodepapaya.cardmaxxing.core.model.template.SmsTemplate
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TemplateSyncerTest {

    private val server = MockApiServer()
    private val store = FakeTemplateStore()
    private val now = Instant.parse("2026-12-23T10:00:00Z")
    private val syncer = TemplateSyncer(HttpTemplateBackend(server.client()), store, Clock.fixed(now, ZoneOffset.UTC))

    @After
    fun tearDown() = server.close()

    private fun template(json: String): SmsTemplate = CoreJson.decodeFromString(SmsTemplate.serializer(), json)

    @Test
    fun firstLaunchDownloadsEverythingFromZero() {
        server.on("GET", "/v1/templates") { MockApiServer.Reply.json(200, Templates.page(4, 4, false, Templates.json("tst-a", 2), Templates.json("tst-b", 4))) }
        val r = runBlocking { syncer.sync() } as TemplateSyncResult.Applied
        assertTrue(server.requests.single().query!!.startsWith("since_version=0&"))
        assertEquals(4L, r.datasetVersion)
        assertEquals(4L, store.version)
        assertEquals(setOf("tst-a", "tst-b"), store.records.keys)
        assertEquals(now, store.firstSeen["tst-a"])
    }

    @Test
    fun storesOnlyNewerRecordsAndKeepsStoredOnImmutableConflict() {
        store.version = 10
        store.records["tst-old"] = template(Templates.json("tst-old", 12))
        store.records["tst-same"] = template(Templates.json("tst-same", 8))
        store.records["tst-conflict"] = template(Templates.json("tst-conflict", 9))
        server.on("GET", "/v1/templates") {
            MockApiServer.Reply.json(
                200,
                Templates.page(
                    14, 14, false,
                    Templates.json("tst-old", 11), // not newer than stored 12
                    Templates.json("tst-same", 13, status = "withdrawn"), // newer, mutable change only
                    Templates.json("tst-conflict", 14, pattern = "^Other (?<amt>[0-9]+) (?<card>[0-9]{4})$"), // immutable change
                ),
            )
        }
        val r = runBlocking { syncer.sync() } as TemplateSyncResult.Applied
        assertEquals(listOf("tst-same"), r.changed.map { it.id })
        assertEquals(setOf("tst-same"), r.withdrawnIds)
        assertEquals(setOf("tst-conflict"), r.conflicts)
        assertEquals(12L, store.records["tst-old"]!!.version)
        assertEquals(9L, store.records["tst-conflict"]!!.version)
        assertEquals(14L, store.version)
    }

    @Test
    fun candidatesInTheFeedAreIgnored() {
        server.on("GET", "/v1/templates") { MockApiServer.Reply.json(200, Templates.page(3, 3, false, Templates.json("tst-cand", 3, status = "candidate"))) }
        val r = runBlocking { syncer.sync() } as TemplateSyncResult.Applied
        assertTrue(r.changed.isEmpty())
        assertTrue(store.records.isEmpty())
    }

    @Test
    fun nothingNewWritesNothing() {
        store.version = 7
        server.on("GET", "/v1/templates") { MockApiServer.Reply.json(200, Templates.page(7, 7, false)) }
        val r = runBlocking { syncer.sync() } as TemplateSyncResult.Applied
        assertTrue(r.changed.isEmpty())
        assertEquals(0, store.applyCalls)
    }

    @Test
    fun failedFetchKeepsTheOldVersion() {
        store.version = 7
        server.on("GET", "/v1/templates") { MockApiServer.Reply.json(500, """{"error":{"code":"internal","message":"x"}}""") }
        assertTrue(runBlocking { syncer.sync() } is TemplateSyncResult.Failed)
        assertEquals(7L, store.version)
        assertEquals(0, store.applyCalls)
    }

    @Test
    fun dailyCoordinatorRunsBothAndReparsesAfterChanges() {
        server.on("GET", "/v1/templates") { MockApiServer.Reply.json(200, Templates.page(2, 2, false, Templates.json("tst-a", 2))) }
        // No catalog on the server yet.
        val state = FakeSyncState()
        var reparsed: TemplateSyncResult.Applied? = null
        val coordinator = SyncCoordinator(
            templates = syncer,
            catalog = CatalogSync(server.client(), SignedSnapshotVerifier(Fixtures.testKeys), FakeCatalogStore(), Clock.fixed(now, ZoneOffset.UTC)),
            state = state,
            onTemplatesChanged = { reparsed = it },
            clock = Clock.fixed(now, ZoneOffset.UTC),
        )
        val outcome = runBlocking { coordinator.runOnce() }
        assertEquals(CatalogSyncResult.NoneAvailable, outcome.catalog)
        assertEquals(listOf("tst-a"), reparsed!!.changed.map { it.id })
        assertEquals(now, state.last)
        assertTrue(!outcome.shouldRetry)
    }

    @Test
    fun dailyCoordinatorAsksForRetryOnFailure() {
        val state = FakeSyncState()
        server.on("GET", "/v1/templates") { MockApiServer.Reply.json(503, "{}") }
        val coordinator = SyncCoordinator(
            syncer,
            CatalogSync(server.client(), SignedSnapshotVerifier(Fixtures.testKeys), FakeCatalogStore()),
            state,
            onTemplatesChanged = { error("must not run") },
        )
        val outcome = runBlocking { coordinator.runOnce() }
        assertTrue(outcome.shouldRetry)
        assertEquals(null, state.last)
    }
}
