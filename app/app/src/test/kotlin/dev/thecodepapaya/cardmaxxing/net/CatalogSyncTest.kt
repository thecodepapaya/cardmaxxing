package dev.thecodepapaya.cardmaxxing.net

import java.util.Base64
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CatalogSyncTest {

    private val server = MockApiServer()
    private val store = FakeCatalogStore()

    @After
    fun tearDown() = server.close()

    private fun latestJson(signature: String = Fixtures.envelope.signature, version: Long = 128): String {
        val e = Fixtures.envelope
        return """{"format":1,"algorithm":"ed25519-sha256","key_id":"${e.keyId}","snapshot_version":$version,
            "size_bytes":${e.sizeBytes},"sha256":"${e.sha256}","signature":"$signature","schema_version":1,
            "published_at":"2026-12-20T01:00:00Z","rollback_of":null,"url":"/v1/catalog/$version","future_field":true}"""
    }

    private fun sync() = runBlocking { CatalogSync(server.client(), SignedSnapshotVerifier(Fixtures.testKeys), store).sync() }

    private fun serveSnapshot(version: Long = 128) {
        server.on("GET", "/v1/catalog/$version") { MockApiServer.Reply(200, Fixtures.snapshotBytes, mapOf("Content-Type" to "application/json")) }
    }

    @Test
    fun firstLaunchDownloadsVerifiesAndStoresTheExactBytes() {
        server.on("GET", "/v1/catalog/latest") { MockApiServer.Reply.json(200, latestJson()) }
        serveSnapshot()
        val r = sync()
        assertEquals(CatalogSyncResult.Installed(128, null), r)
        assertEquals(128L, store.active)
        assertArrayEquals(Fixtures.snapshotBytes, store.installs.single().second)
        // No app token and no device-revealing user agent on catalog calls.
        server.requests.forEach {
            assertTrue(it.headers["x-app-token"] == null)
            assertEquals(ApiClient.USER_AGENT, it.headers["user-agent"])
        }
    }

    @Test
    fun badSignatureIsRejectedAndNothingIsStored() {
        val sig = Base64.getDecoder().decode(Fixtures.envelope.signature).also { it[0] = (it[0].toInt() xor 1).toByte() }
        server.on("GET", "/v1/catalog/latest") { MockApiServer.Reply.json(200, latestJson(Base64.getEncoder().encodeToString(sig))) }
        serveSnapshot()
        val r = sync()
        assertEquals(CatalogSyncResult.Rejected(128, "bad signature"), r)
        assertTrue(store.installs.isEmpty())
        assertEquals(null, store.active)
    }

    @Test
    fun tamperedBodyIsRejected() {
        server.on("GET", "/v1/catalog/latest") { MockApiServer.Reply.json(200, latestJson()) }
        server.on("GET", "/v1/catalog/128") { MockApiServer.Reply(200, Fixtures.tamperedBytes) }
        assertEquals(CatalogSyncResult.Rejected(128, "sha256 mismatch"), sync())
        assertTrue(store.installs.isEmpty())
    }

    @Test
    fun upToDateDoesNotDownload() {
        store.active = 128
        server.on("GET", "/v1/catalog/latest") { MockApiServer.Reply.json(200, latestJson()) }
        serveSnapshot()
        assertEquals(CatalogSyncResult.UpToDate(128), sync())
        assertTrue(server.requests.none { it.path == "/v1/catalog/128" })
    }

    @Test
    fun noSnapshotOnServer() {
        assertEquals(CatalogSyncResult.NoneAvailable, sync())
    }

    @Test
    fun serverErrorIsARetryableFailure() {
        server.on("GET", "/v1/catalog/latest") { MockApiServer.Reply.json(500, """{"error":{"code":"internal","message":"x"}}""") }
        val r = sync()
        assertTrue(r is CatalogSyncResult.Failed)
        assertEquals(500, ((r as CatalogSyncResult.Failed).cause as ApiHttpException).status)
    }

    @Test
    fun snapshotUrlOnAnotherHostIsRefused() {
        server.on("GET", "/v1/catalog/latest") {
            MockApiServer.Reply.json(200, latestJson().replace("\"/v1/catalog/128\"", "\"https://evil.example.com/x\""))
        }
        assertTrue(sync() is CatalogSyncResult.Rejected)
        assertTrue(store.installs.isEmpty())
        assertTrue(server.requests.none { it.path != "/v1/catalog/latest" })
    }
}
