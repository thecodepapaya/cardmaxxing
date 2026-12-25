package dev.thecodepapaya.cardmaxxing.core.parsing.pipeline

import dev.thecodepapaya.cardmaxxing.core.parsing.bundledScrubRules
import dev.thecodepapaya.cardmaxxing.core.model.Paise
import dev.thecodepapaya.cardmaxxing.core.model.ParsedBy
import dev.thecodepapaya.cardmaxxing.core.model.catalog.Sender
import dev.thecodepapaya.cardmaxxing.core.model.catalog.SenderKind
import dev.thecodepapaya.cardmaxxing.core.model.serialization.CoreJson
import dev.thecodepapaya.cardmaxxing.core.model.template.SmsTemplate
import dev.thecodepapaya.cardmaxxing.core.parsing.detect.KeywordEventDetector
import dev.thecodepapaya.cardmaxxing.core.parsing.detect.RegistrySenderFilter
import dev.thecodepapaya.cardmaxxing.core.parsing.scrub.RuleScrubber
import dev.thecodepapaya.cardmaxxing.core.parsing.template.DefaultTemplateEngine
import dev.thecodepapaya.cardmaxxing.core.ports.ConsentDecision
import dev.thecodepapaya.cardmaxxing.core.ports.GuardVerdict
import dev.thecodepapaya.cardmaxxing.core.ports.IncomingSms
import dev.thecodepapaya.cardmaxxing.core.ports.ParseMode
import dev.thecodepapaya.cardmaxxing.core.ports.ParseOutcome
import dev.thecodepapaya.cardmaxxing.core.ports.TemplateBackendResult
import java.io.File
import java.time.Clock
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/**
 * Backend templating end to end with the real scrubber, detector and template engine: the shared fixture 35
 * (synthetic AU-style message) is scrubbed to exactly the fixture's scrubbed_sample, the "backend" returns the
 * fixture's generated template, and the real engine's D43 test against the original message parses it.
 */
class PipelineWithRealEngineTest {

    @Test
    fun `fixture 35 round trip through backend templating`() = runTest {
        val f = CoreJson.parseToJsonElement(
            File(File(System.getProperty("fixtures.dir"), "templates"), "35-generated-template-and-rehydration.json").readText(),
        ).jsonObject
        val tplJson = f["templates"]!!.jsonArray.first().jsonObject
        val template = CoreJson.decodeFromJsonElement(SmsTemplate.serializer(), tplJson)
        val sms = IncomingSms(
            senderHeader = f["sender"]!!.jsonPrimitive.content,
            body = f["sms"]!!.jsonPrimitive.content,
            receivedAt = OffsetDateTime.parse(f["received_at"]!!.jsonPrimitive.content).toInstant(),
        )
        val key = template.senders.first()
        val backend = FakeBackend { TemplateBackendResult.Success(template) }
        val repo = FakeTemplateRepository()
        val pipeline = DefaultParsePipeline(
            scrubRules = { bundledScrubRules },
            senderFilter = RegistrySenderFilter(listOf(Sender(key, "sample-issuer", SenderKind.TRANSACTIONAL))),
            templateEngine = DefaultTemplateEngine(),
            templateRepository = repo,
            detector = KeywordEventDetector(),
            llm = null,
            guard = FakeGuard { GuardVerdict.Rejected("amount") },
            scrubber = RuleScrubber(),
            consent = FakeConsent(ConsentDecision.ALLOW),
            backend = backend,
            instrumentResolver = FakeResolver(),
            eventFactory = FakeEventFactory(),
            store = FakeRawStore(),
            clock = Clock.fixed(Instant.parse("2026-12-23T00:00:00Z"), ZoneOffset.UTC),
        )

        val out = pipeline.process(sms, ParseMode.ON_ARRIVAL) as ParseOutcome.Parsed

        assertEquals(template.scrubbedSample, backend.requests.single().scrubbedText)
        assertEquals(ParsedBy.BACKEND_TEMPLATE, out.by)
        assertEquals(template.id, out.templateId)
        val expectedAmount = expectedField(f, "amount")
        assertEquals(Paise(expectedAmount), (out.events.single() as dev.thecodepapaya.cardmaxxing.core.model.Spend).amount)
        assertEquals(listOf(template.id), repo.direct.map { it.id })
    }

    private fun expectedField(f: JsonObject, name: String): Long =
        f["expected"]!!.jsonObject["result"]!!.jsonObject["fields"]!!.jsonObject[name]!!.jsonPrimitive.content.toLong()
}
