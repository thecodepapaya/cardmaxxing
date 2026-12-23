package dev.thecodepapaya.cardmaxxing.net

import dev.thecodepapaya.cardmaxxing.core.ports.TemplateBackendResult
import dev.thecodepapaya.cardmaxxing.core.ports.TemplateRequest
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** Error paths and malformed answers of the API client: auth header scope, redirects, rate limits, size limits. */
class ApiClientEdgeTest {

    private val server = MockApiServer()
    private val token = "test-app-token-0123456789abcdef0123"
    private val backend = HttpTemplateBackend(server.client(token))
    private val scrubbed = "Rs.{AMT} spent on card XX{CARD4} at {MERCHANT}"

    @After
    fun tearDown() = server.close()

    private fun generate(): TemplateBackendResult = runBlocking { backend.requestTemplate(TemplateRequest("TSTBNK", scrubbed, null)) }

    @Test
    fun retryAfterIsUsedOnlyWhenItIsAPositiveNumberOfSeconds() {
        val cases = mapOf<String?, TemplateBackendResult>(
            "30" to TemplateBackendResult.RateLimited(30.seconds),
            " 45 " to TemplateBackendResult.RateLimited(45.seconds),
            "0" to TemplateBackendResult.RateLimited(null),
            "-5" to TemplateBackendResult.RateLimited(null),
            "soon" to TemplateBackendResult.RateLimited(null),
            "Wed, 23 Dec 2026 07:28:00 GMT" to TemplateBackendResult.RateLimited(null),
            null to TemplateBackendResult.RateLimited(null),
        )
        for ((header, expected) in cases) {
            server.on("POST", "/v1/templates/generate") {
                MockApiServer.Reply.json(
                    429,
                    """{"error":{"code":"daily_cap_reached","message":"later"}}""",
                    header?.let { mapOf("Retry-After" to it) } ?: emptyMap(),
                )
            }
            assertEquals("Retry-After: $header", expected, generate())
        }
    }

    @Test
    fun aRedirectIsNotFollowedSoTheTokenAndTextGoNowhereElse() {
        server.on("POST", "/v1/templates/generate") {
            MockApiServer.Reply(307, headers = mapOf("Location" to "${server.baseUrl}/elsewhere"))
        }
        assertEquals(TemplateBackendResult.Refused("http_307"), generate())
        assertEquals(listOf("/v1/templates/generate"), server.requests.map { it.path })
    }

    @Test
    fun theAppTokenGoesOnlyToTheGenerateEndpoint() {
        server.on("GET", "/v1/catalog/latest") { MockApiServer.Reply.json(404, """{"error":{"code":"not_found","message":"none"}}""") }
        server.on("GET", "/v1/templates") { MockApiServer.Reply.json(200, Templates.page(0, 0, false)) }
        server.on("POST", "/v1/templates/generate") { MockApiServer.Reply.json(503, """{"error":{"code":"llm_unavailable","message":"x"}}""") }
        val client = server.client(token)
        runBlocking {
            assertNull(client.latestCatalog())
            HttpTemplateBackend(client).fetchTemplates(0)
            HttpTemplateBackend(client).requestTemplate(TemplateRequest("TSTBNK", scrubbed, null))
        }
        val byPath = server.requests.associate { it.path to it.headers["x-app-token"] }
        assertEquals(mapOf("/v1/catalog/latest" to null, "/v1/templates" to null, "/v1/templates/generate" to token), byPath)
        assertTrue(server.requests.all { it.headers["user-agent"] == ApiClient.USER_AGENT })
    }

    @Test
    fun anOversizedAnswerIsUnavailableNotReadIntoMemory() {
        server.on("POST", "/v1/templates/generate") { MockApiServer.Reply(200, ByteArray(4096) { 'x'.code.toByte() }) }
        val small = HttpTemplateBackend(ApiClient(ApiConfig(server.baseUrl, token, allowCleartext = true, maxJsonBytes = 1024)))
        val r = runBlocking { small.requestTemplate(TemplateRequest("TSTBNK", scrubbed, null)) }
        assertTrue(r.toString(), r is TemplateBackendResult.Unavailable)
    }

    @Test
    fun errorBodiesThatAreNotTheErrorSchemaStillMapByStatus() {
        val cases = listOf(
            Triple(422, "not json", TemplateBackendResult.Refused("http_422")),
            Triple(413, "", TemplateBackendResult.Refused("http_413")),
            Triple(400, """{"error":{"code":"bad_request","message":"no"}}""", TemplateBackendResult.Refused("bad_request")),
            Triple(502, "<html>bad gateway</html>", TemplateBackendResult.Refused("invalid_model_output")),
        )
        for ((status, body, expected) in cases) {
            server.on("POST", "/v1/templates/generate") { MockApiServer.Reply(status, body.toByteArray()) }
            assertEquals("status $status", expected, generate())
        }
        // A rejected token is a refusal, not an outage to retry. (The JDK's HttpURLConnection may hide a 401 body in
        // streaming mode, so only the outcome kind is checked.)
        server.on("POST", "/v1/templates/generate") { MockApiServer.Reply.json(401, """{"error":{"code":"unauthorized","message":"x"}}""") }
        assertTrue(generate() is TemplateBackendResult.Refused)
        server.on("POST", "/v1/templates/generate") { MockApiServer.Reply(500, "boom".toByteArray()) }
        assertTrue(generate() is TemplateBackendResult.Unavailable)
        server.on("POST", "/v1/templates/generate") { MockApiServer.Reply.json(200, "{") }
        assertEquals(TemplateBackendResult.Refused("malformed_response"), generate())
    }

    @Test
    fun snapshotPathsMustStayOnTheApiHost() {
        val client = server.client(token)
        for (path in listOf("//evil.example/s.json", "https://evil.example/s.json", "s.json", "")) {
            try {
                runBlocking { client.snapshotBytes(path) }
                fail("accepted snapshot path '$path'")
            } catch (expected: IllegalArgumentException) {
            }
        }
        assertTrue(server.requests.isEmpty())
    }

    @Test
    fun baseUrlMustBeHttpsUnlessCleartextIsAllowed() {
        for (url in listOf("http://api.example.test", "ftp://api.example.test", "https://", "api.example.test")) {
            try {
                ApiConfig(url, token)
                fail("accepted base url $url")
            } catch (expected: IllegalArgumentException) {
            } catch (expected: java.net.URISyntaxException) {
            }
        }
        ApiConfig("https://api.example.test", token)
        ApiConfig("http://10.0.2.2:8080", token, allowCleartext = true)
    }

    @Test
    fun templatePageRefusesANegativeVersionBeforeAnyRequest() {
        try {
            runBlocking { server.client(token).templatePage(-1, 10) }
            fail("negative since_version sent")
        } catch (expected: IllegalArgumentException) {
        }
        assertTrue(server.requests.isEmpty())
    }
}
