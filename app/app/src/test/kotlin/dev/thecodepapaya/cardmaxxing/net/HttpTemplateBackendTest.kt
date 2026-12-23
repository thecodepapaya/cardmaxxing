package dev.thecodepapaya.cardmaxxing.net

import dev.thecodepapaya.cardmaxxing.core.model.EventType
import dev.thecodepapaya.cardmaxxing.core.ports.TemplateBackendResult
import dev.thecodepapaya.cardmaxxing.core.ports.TemplateRequest
import java.io.IOException
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class HttpTemplateBackendTest {

    private val server = MockApiServer()
    private val token = "test-app-token-0123456789abcdef0123"
    private val backend = HttpTemplateBackend(server.client(token), pageSize = 2)

    @After
    fun tearDown() = server.close()

    private val scrubbed = "Paid Rs.{AMT} on card XX{CARD4} at {MERCHANT} on {DATE:dd-MMM-yy}"

    @Test
    fun generatePostsOnlyScrubbedTextWithToken() {
        server.on("POST", "/v1/templates/generate") {
            MockApiServer.Reply.json(200, """{"template":${Templates.json("tst-generated-1", 77, status = "candidate")},"cached":false}""")
        }
        val r = runBlocking { backend.requestTemplate(TemplateRequest("TSTBNK", scrubbed, EventType.SPEND)) }
        assertTrue(r is TemplateBackendResult.Success)
        assertEquals("tst-generated-1", (r as TemplateBackendResult.Success).template.id)

        val req = server.requests.single()
        assertEquals(token, req.headers["x-app-token"])
        val body = Json.parseToJsonElement(req.body).jsonObject
        assertEquals(setOf("sender_id", "scrubbed_text", "event_type_hint"), body.keys)
        assertEquals("\"$scrubbed\"", body["scrubbed_text"].toString())
        assertEquals("\"spend\"", body["event_type_hint"].toString())
    }

    @Test
    fun hintIsLeftOutWhenUnknown() {
        server.on("POST", "/v1/templates/generate") {
            MockApiServer.Reply.json(200, """{"template":${Templates.json("tst-generated-1", 77, status = "candidate")},"cached":true}""")
        }
        runBlocking { backend.requestTemplate(TemplateRequest("TSTBNK", scrubbed, null)) }
        assertEquals(setOf("sender_id", "scrubbed_text"), Json.parseToJsonElement(server.requests.single().body).jsonObject.keys)
    }

    @Test
    fun unscrubbedTextIsNeverSent() {
        for (text in listOf("Paid Rs.1234 on card XX{CARD4}", "card ending ४८२१ used", "", "line\nbreak {AMT}")) {
            try {
                runBlocking { backend.requestTemplate(TemplateRequest("TSTBNK", text, null)) }
                fail("sent unscrubbed text")
            } catch (expected: UnscrubbedPayloadError) {
            }
        }
        try {
            runBlocking { backend.requestTemplate(TemplateRequest("AD-TSTBNK-S", scrubbed, null)) }
            fail("sent a raw sender header")
        } catch (expected: UnscrubbedPayloadError) {
        }
        assertTrue(server.requests.isEmpty())
    }

    @Test
    fun rateLimitCarriesRetryAfter() {
        server.on("POST", "/v1/templates/generate") {
            MockApiServer.Reply.json(429, """{"error":{"code":"rate_limited","message":"slow down"}}""", mapOf("Retry-After" to "120"))
        }
        val r = runBlocking { backend.requestTemplate(TemplateRequest("TSTBNK", scrubbed, null)) }
        assertEquals(TemplateBackendResult.RateLimited(120.seconds), r)
    }

    @Test
    fun errorsMapToRefusedOrUnavailable() {
        server.on("POST", "/v1/templates/generate") { MockApiServer.Reply.json(422, """{"error":{"code":"unknown_sender","message":"no"}}""") }
        assertEquals(TemplateBackendResult.Refused("unknown_sender"), runBlocking { backend.requestTemplate(TemplateRequest("TSTBNK", scrubbed, null)) })

        server.on("POST", "/v1/templates/generate") { MockApiServer.Reply.json(502, """{"error":{"code":"invalid_model_output","message":"T09"}}""") }
        assertEquals(TemplateBackendResult.Refused("invalid_model_output"), runBlocking { backend.requestTemplate(TemplateRequest("TSTBNK", scrubbed, null)) })

        server.on("POST", "/v1/templates/generate") { MockApiServer.Reply.json(503, """{"error":{"code":"llm_unavailable","message":"down"}}""") }
        assertTrue(runBlocking { backend.requestTemplate(TemplateRequest("TSTBNK", scrubbed, null)) } is TemplateBackendResult.Unavailable)

        server.on("POST", "/v1/templates/generate") {
            MockApiServer.Reply.json(200, """{"template":{"format_version":1,"id":"x","surprise":1},"cached":false}""")
        }
        assertEquals(TemplateBackendResult.Refused("malformed_response"), runBlocking { backend.requestTemplate(TemplateRequest("TSTBNK", scrubbed, null)) })
    }

    @Test
    fun networkFailureIsUnavailable() {
        val dead = HttpTemplateBackend(ApiClient(ApiConfig("http://127.0.0.1:1", token, allowCleartext = true, connectTimeoutMillis = 500)))
        assertTrue(runBlocking { dead.requestTemplate(TemplateRequest("TSTBNK", scrubbed, null)) } is TemplateBackendResult.Unavailable)
    }

    @Test
    fun fetchTemplatesFollowsPagesAndSendsVersion() {
        server.on("GET", "/v1/templates") { q ->
            when {
                q!!.contains("since_version=5&") -> MockApiServer.Reply.json(
                    200,
                    Templates.page(9, 7, true, Templates.json("tst-a", 6), Templates.json("tst-b", 7)),
                )
                q.contains("since_version=7&") -> MockApiServer.Reply.json(200, Templates.page(9, 9, false, Templates.json("tst-c", 9, status = "withdrawn")))
                else -> MockApiServer.Reply.json(400, """{"error":{"code":"bad_request","message":"?"}}""")
            }
        }
        val sync = runBlocking { backend.fetchTemplates(5) }
        assertEquals(9L, sync.templateSetVersion)
        assertEquals(listOf("tst-a", "tst-b", "tst-c"), sync.templates.map { it.id })
        assertEquals(listOf("since_version=5&limit=2", "since_version=7&limit=2"), server.requests.map { it.query })
        assertTrue(server.requests.all { it.headers["x-app-token"] == null })
    }

    @Test(expected = IOException::class)
    fun fetchTemplatesFailsWholeOnAStrictDecodeError() {
        server.on("GET", "/v1/templates") {
            MockApiServer.Reply.json(200, Templates.page(3, 3, false, Templates.json("tst-a", 3).replace("\"origin\"", "\"extra\":1,\"origin\"")))
        }
        runBlocking { backend.fetchTemplates(0) }
    }

    @Test(expected = IOException::class)
    fun fetchTemplatesRefusesPagingThatDoesNotAdvance() {
        server.on("GET", "/v1/templates") { MockApiServer.Reply.json(200, Templates.page(9, 0, true)) }
        runBlocking { backend.fetchTemplates(0) }
    }
}
