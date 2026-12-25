package dev.thecodepapaya.cardmaxxing.net

import dev.thecodepapaya.cardmaxxing.core.model.EventType
import dev.thecodepapaya.cardmaxxing.core.model.pack.BundledPack
import dev.thecodepapaya.cardmaxxing.core.ports.TemplateBackendResult
import dev.thecodepapaya.cardmaxxing.core.ports.TemplateRequest
import dev.thecodepapaya.cardmaxxing.pack.CurrentPack
import dev.thecodepapaya.cardmaxxing.pack.Pack
import dev.thecodepapaya.cardmaxxing.pack.PackException
import dev.thecodepapaya.cardmaxxing.pack.PackPart
import dev.thecodepapaya.cardmaxxing.pack.TestPacks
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
    private val current = CurrentPack(TestPacks.pack())
    private var syncs = 0
    private var onSync: () -> Unit = {}
    private val backend = HttpTemplateBackend(server.client(token), current) {
        syncs++
        onSync()
    }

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
        assertEquals(setOf("sender_id", "scrubbed_text", "event_type_hint", "scrub_rules"), body.keys)
        assertEquals("\"${current.pack.sha256(PackPart.SCRUB_RULES)}\"", body["scrub_rules"].toString())
        assertEquals("\"$scrubbed\"", body["scrubbed_text"].toString())
        assertEquals("\"spend\"", body["event_type_hint"].toString())
    }

    @Test
    fun hintIsLeftOutWhenUnknown() {
        server.on("POST", "/v1/templates/generate") {
            MockApiServer.Reply.json(200, """{"template":${Templates.json("tst-generated-1", 77, status = "candidate")},"cached":true}""")
        }
        runBlocking { backend.requestTemplate(TemplateRequest("TSTBNK", scrubbed, null)) }
        assertEquals(setOf("sender_id", "scrubbed_text", "scrub_rules"), Json.parseToJsonElement(server.requests.single().body).jsonObject.keys)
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
        val dead = HttpTemplateBackend(ApiClient(ApiConfig("http://127.0.0.1:1", token, allowCleartext = true, connectTimeoutMillis = 500)), current) {}
        assertTrue(runBlocking { dead.requestTemplate(TemplateRequest("TSTBNK", scrubbed, null)) } is TemplateBackendResult.Unavailable)
    }

    // ------------------------------------------------------------------------- the scrub rules (data-pack.md 8, D107)

    private val rule = """{"id":"no_kettle","kind":"reject_match","pattern":"%s","reason":"unscrubbed_text","message":"m"}"""

    /** A pack whose rules are the app's and one more that refuses [pattern], or only that one. */
    private fun packRefusing(version: Long, pattern: String, only: Boolean = false): Pack {
        val rules = BundledPack.read("scrub_rules.json").toString(Charsets.UTF_8)
        val list = if (only) "[" else rules.substring(rules.indexOf('[', rules.indexOf("\"rules\"")), rules.lastIndexOf(']')) + ","
        val text = """{"format_version":1,"description":"d","pattern_input":["fold_decimal_digits","pad_with_spaces"],"rules":$list${rule.format(pattern)}]}"""
        return TestPacks.pack(version, TestPacks.parts(parts = mapOf(PackPart.SCRUB_RULES to text.toByteArray())))
    }

    private fun send(text: String = scrubbed) = runBlocking { backend.requestTemplate(TemplateRequest("TSTBNK", text, null)) }

    private fun outdatedUnlessSentWith(pack: Pack?) = server.on("POST", "/v1/templates/generate") {
        if (pack != null && pack.sha256(PackPart.SCRUB_RULES) in server.requests.last().body) {
            MockApiServer.Reply.json(200, """{"template":${Templates.json("tst-generated-1", 77, status = "candidate")},"cached":false}""")
        } else {
            MockApiServer.Reply.json(409, """{"error":{"code":"scrub_rules_outdated","message":"sync"}}""")
        }
    }

    @Test
    fun theActivePacksRulesAreTheOnlyOnesStricterOrLooser() {
        outdatedUnlessSentWith(null)
        current.switchTo(packRefusing(2, "MERCHANT"))
        assertTrue("a rule more refuses", runCatching { send() }.exceptionOrNull() is UnscrubbedPayloadError)
        assertEquals(0, server.requests.size)

        current.switchTo(packRefusing(3, "KETTLE", only = true))
        send("card 4821")
        assertTrue("rules fewer accept", "4821" in server.requests.single().body)
    }

    @Test
    fun withRulesThatCannotBeReadNothingIsSent() {
        for (bad in listOf("x", "{}", """{"format_version":1,"description":"d","pattern_input":[],"rules":[]}""")) {
            current.switchTo(TestPacks.pack(2, TestPacks.parts(parts = mapOf(PackPart.SCRUB_RULES to bad.toByteArray()))))
            assertTrue(bad, runCatching { send() }.exceptionOrNull() is PackException)
        }
        assertEquals(0, server.requests.size)
        assertEquals(0, syncs)
    }

    @Test
    fun onOutdatedRulesThePackIsSyncedAndTheSameTextIsSentOnceMore() {
        val newer = packRefusing(2, "KETTLE")
        outdatedUnlessSentWith(newer)
        onSync = { current.switchTo(newer) }
        assertTrue(send() is TemplateBackendResult.Success)
        assertEquals(1, syncs)
        assertEquals(2, server.requests.size)

        // A server that still refuses is not asked a third time.
        outdatedUnlessSentWith(null)
        onSync = { current.switchTo(packRefusing(3, "KETTLES")) }
        assertEquals(TemplateBackendResult.Refused("scrub_rules_outdated"), send())
        assertEquals(4, server.requests.size)
    }

    @Test
    fun theTextIsNotSentAgainWithoutOtherRulesOrWhenTheNewOnesRefuseIt() {
        outdatedUnlessSentWith(null)
        assertEquals("no newer pack", TemplateBackendResult.Refused("scrub_rules_outdated"), send())
        assertEquals(1, server.requests.size)

        onSync = { current.switchTo(packRefusing(2, "MERCHANT")) }
        assertEquals("the new rules refuse the text", TemplateBackendResult.Refused("scrub_rules_outdated"), send())
        assertEquals(2, server.requests.size)
        assertEquals(2, syncs)
    }
}
