package app.cccompare.android.it

import androidx.test.ext.junit.runners.AndroidJUnit4
import app.cccompare.android.net.ApiClient
import app.cccompare.android.net.ApiConfig
import app.cccompare.android.net.HttpTemplateBackend
import app.cccompare.android.net.ScrubbedPayloadGuard
import app.cccompare.android.sms.SmsModule
import app.cccompare.core.model.ParseStatus
import app.cccompare.core.model.ParsedBy
import app.cccompare.core.model.Paise
import app.cccompare.core.model.ReviewReason
import app.cccompare.core.model.Spend
import app.cccompare.core.model.template.SmsTemplate
import app.cccompare.core.ports.ConsentDecision
import app.cccompare.core.ports.IncomingSms
import app.cccompare.core.ports.ParseOutcome
import app.cccompare.core.ports.UploadConsent
import java.time.Instant
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Test 7: backend templating on the device, with the real pipeline, encrypted database and HTTP client against a
 * mock API. Nothing leaves before consent; after the user approves the exact scrubbed preview, only the scrubbed
 * text goes out (and passes the guard); the returned template is tested against the original SMS before it is
 * stored and used. A template that does not parse the original is refused.
 */
@RunWith(AndroidJUnit4::class)
class T7BackendTemplatingTest {
    private lateinit var api: MockApi
    private lateinit var module: SmsModule
    private val stored = CopyOnWriteArrayList<SmsTemplate>()

    @Before
    fun setUp() = It.blocking {
        It.initTestWorkManager()
        It.ensureCatalog()
        It.ensureBaseTemplate()
        api = MockApi()
        val c = It.container
        module = SmsModule(
            context = It.app,
            data = c.data,
            engine = c.templateEngine,
            detector = c.detector,
            llm = c.geminiNano,
            guard = c.guard,
            scrubber = c.scrubber,
            consent = UploadConsent { _, _, _ -> ConsentDecision.ASK_LATER }, // as the app: ask on the review screen
            backend = HttpTemplateBackend(ApiClient(ApiConfig(api.baseUrl, "it-token", allowCleartext = true))),
            factory = c.eventFactory,
            installedCatalogVersion = { c.data.syncState.catalogVersion() },
            loadSenders = { c.activeCatalog()?.senders },
            onDirectTemplateStored = { stored += it },
        )
    }

    @After
    fun tearDown() = api.close()

    private fun generatedTemplate(id: String, pattern: String) =
        It.spendTemplate(id = id, version = 1, pattern = pattern, status = "candidate", origin = "generated")

    @Test
    fun scrubbedUploadOnlyAfterConsent_templateTestedAgainstOriginalThenUsed() = It.blocking {
        val run = It.token()
        val body = "Debited INR 3,210.75 on NWB Credit Card XX4821 at SYNTH BOOKS $run on 19-12-2026. Call the bank if not you."
        val template = generatedTemplate(
            "it-gen-${It.lower(run)}",
            """^Debited INR (?<amt>[0-9,]+\.[0-9]{2}) on NWB Credit Card XX(?<card>[0-9]{4}) at (?<merchant>.+?) on (?<date>[0-9]{2}-[0-9]{2}-[0-9]{4})\.""",
        )
        api.route("POST /v1/templates/generate") { api.json(200, """{"template":${It.templateJson(template)},"cached":false}""") }

        // 1. Arrival: no template, no on-device model, consent not given -> queued, and nothing sent.
        val arrival = module.onArrival(listOf(IncomingSms(It.CARD_SENDER_HEADER, body, Instant.now())))
        val queued = arrival.outcomes.single() as ParseOutcome.Queued
        assertEquals(ReviewReason.AWAITING_UPLOAD_CONSENT, queued.item.reason)
        assertEquals("request before consent: ${api.paths()}", 0, api.requests.size)

        // 2. The user approves the scrubbed preview: exactly that text goes out, once.
        val outcome = module.retryWithConsent(queued.rawSmsId)
        assertEquals(1, api.requests.size)
        val request = api.requests.single()
        assertEquals("POST", request.method)
        assertEquals("/v1/templates/generate", request.url.encodedPath)
        assertEquals("it-token", request.headers["X-App-Token"])
        val sent = Json.parseToJsonElement(request.body!!.utf8()).jsonObject
        assertTrue("unexpected fields ${sent.keys}", sent.keys.all { it in setOf("sender_id", "scrubbed_text", "event_type_hint") })
        assertEquals(It.CARD_SENDER_KEY, sent["sender_id"]!!.jsonPrimitive.content)
        val scrubbed = sent["scrubbed_text"]!!.jsonPrimitive.content
        android.util.Log.i(It.TAG, "scrubbed text sent: $scrubbed")
        val c = It.container
        assertEquals(c.scrubber.scrub(c.templateEngine.canonicalText(body)).scrubbedText, scrubbed)
        assertNull("scrubbed-text guard: ${ScrubbedPayloadGuard.problem(It.CARD_SENDER_KEY, scrubbed)}", ScrubbedPayloadGuard.problem(It.CARD_SENDER_KEY, scrubbed))
        for (secret in listOf("4821", "3,210.75", "3210", "19-12-2026")) assertFalse("'$secret' left the phone", scrubbed.contains(secret))

        // 3. The returned template parsed the original message on the phone, was stored, and produced the event.
        assertTrue("expected Parsed, got $outcome", outcome is ParseOutcome.Parsed)
        assertEquals(ParsedBy.BACKEND_TEMPLATE, (outcome as ParseOutcome.Parsed).parsedBy)
        val raw = c.data.rawSms.get(queued.rawSmsId)!!
        assertEquals(ParseStatus.PARSED, raw.status)
        assertEquals(template.id, raw.templateId)
        assertNotNull(c.data.templates.get(template.id))
        assertEquals(listOf(template.id), stored.map { it.id })
        assertEquals(Paise(321_075), (c.data.events.forRawSms(raw.id).single() as Spend).amount)
    }

    @Test
    fun templateThatDoesNotParseTheOriginalIsRefused() = It.blocking {
        val run = It.token()
        val body = "Debited INR 45.00 on NWB Credit Card XX4821 for SYNTH PARKING $run on 19-12-2026. Call the bank if not you."
        // Expects " at " where the message says " for ": it cannot parse the original.
        val wrong = generatedTemplate(
            "it-gen-bad-${It.lower(run)}",
            """^Debited INR (?<amt>[0-9,]+\.[0-9]{2}) on NWB Credit Card XX(?<card>[0-9]{4}) at (?<merchant>.+?) on (?<date>[0-9]{2}-[0-9]{2}-[0-9]{4})\.""",
        )
        api.route("POST /v1/templates/generate") { api.json(200, """{"template":${It.templateJson(wrong)},"cached":false}""") }
        val queued = module.onArrival(listOf(IncomingSms(It.CARD_SENDER_HEADER, body, Instant.now()))).outcomes.single() as ParseOutcome.Queued
        assertEquals(0, api.requests.size)
        val outcome = module.retryWithConsent(queued.rawSmsId)
        assertEquals(1, api.requests.size)
        assertTrue("expected Queued, got $outcome", outcome is ParseOutcome.Queued)
        assertEquals(ReviewReason.TEMPLATE_TEST_FAILED, (outcome as ParseOutcome.Queued).item.reason)
        assertNull("refused template was stored", It.container.data.templates.get(wrong.id))
        assertTrue(stored.isEmpty())
        assertTrue(It.container.data.events.forRawSms(queued.rawSmsId).isEmpty())
    }
}
