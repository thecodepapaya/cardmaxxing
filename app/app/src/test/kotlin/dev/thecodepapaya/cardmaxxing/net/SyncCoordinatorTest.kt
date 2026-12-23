package dev.thecodepapaya.cardmaxxing.net

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SyncCoordinatorTest {

    private val server = MockApiServer()

    @After
    fun tearDown() = server.close()

    @Test
    fun concurrentFirstLaunchRunsInstallOnce() {
        val e = Fixtures.envelope
        server.on("GET", "/v1/catalog/latest") {
            MockApiServer.Reply.json(
                200,
                """{"format":1,"algorithm":"ed25519-sha256","key_id":"${e.keyId}","snapshot_version":128,
                "size_bytes":${e.sizeBytes},"sha256":"${e.sha256}","signature":"${e.signature}","schema_version":1,
                "published_at":"2026-12-20T01:00:00Z","rollback_of":null,"url":"/v1/catalog/128"}""",
            )
        }
        server.on("GET", "/v1/catalog/128") {
            Thread.sleep(100) // widen the window in which an unserialised second run would also download
            MockApiServer.Reply(200, Fixtures.snapshotBytes, mapOf("Content-Type" to "application/json"))
        }
        server.on("GET", "/v1/templates") { MockApiServer.Reply.json(200, Templates.page(2, 2, false, Templates.json("tst-a", 2))) }

        val catalogStore = FakeCatalogStore()
        val templateStore = FakeTemplateStore()
        var reparses = 0
        // The periodic and the first-launch requests each build their own coordinator from the same graph.
        fun coordinator() = SyncCoordinator(
            TemplateSyncer(HttpTemplateBackend(server.client()), templateStore),
            CatalogSync(server.client(), SignedSnapshotVerifier(Fixtures.testKeys), catalogStore),
            FakeSyncState(),
            onTemplatesChanged = { reparses++ },
        )
        val outcomes = runBlocking(Dispatchers.Default) {
            listOf(async { coordinator().runOnce() }, async { coordinator().runOnce() }).awaitAll()
        }
        assertEquals(1, catalogStore.installs.size)
        assertEquals(null, catalogStore.previous)
        assertEquals(1, reparses)
        assertEquals(1, server.requests.count { it.path == "/v1/catalog/128" })
        assertTrue(outcomes.any { it.catalog is CatalogSyncResult.UpToDate })
    }
}
