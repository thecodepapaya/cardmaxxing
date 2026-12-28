package dev.thecodepapaya.cardmaxxing.core.parsing.pipeline

import dev.thecodepapaya.cardmaxxing.core.model.EventType
import dev.thecodepapaya.cardmaxxing.core.model.FundingSource
import dev.thecodepapaya.cardmaxxing.core.model.ParseStatus
import dev.thecodepapaya.cardmaxxing.core.model.ParsedBy
import dev.thecodepapaya.cardmaxxing.core.model.ParserVersion
import dev.thecodepapaya.cardmaxxing.core.model.Rail
import dev.thecodepapaya.cardmaxxing.core.model.RawSms
import dev.thecodepapaya.cardmaxxing.core.model.RawSmsId
import dev.thecodepapaya.cardmaxxing.core.model.ReviewReason
import dev.thecodepapaya.cardmaxxing.core.model.ReviewResolution
import dev.thecodepapaya.cardmaxxing.core.model.TemplateLocalState
import dev.thecodepapaya.cardmaxxing.core.model.pack.BundledPack
import dev.thecodepapaya.cardmaxxing.core.model.template.TemplateStatus
import dev.thecodepapaya.cardmaxxing.core.parsing.bundledScrubRules
import dev.thecodepapaya.cardmaxxing.core.parsing.bundledWording
import dev.thecodepapaya.cardmaxxing.core.parsing.detect.DirectorySenderFilter
import dev.thecodepapaya.cardmaxxing.core.parsing.detect.KeywordEventDetector
import dev.thecodepapaya.cardmaxxing.core.parsing.scrub.RuleScrubber
import dev.thecodepapaya.cardmaxxing.core.parsing.scrub.ScrubRules
import dev.thecodepapaya.cardmaxxing.core.ports.ConsentDecision
import dev.thecodepapaya.cardmaxxing.core.ports.GuardVerdict
import dev.thecodepapaya.cardmaxxing.core.ports.IgnoreReason
import dev.thecodepapaya.cardmaxxing.core.ports.IncomingSms
import dev.thecodepapaya.cardmaxxing.core.ports.LlmAvailability
import dev.thecodepapaya.cardmaxxing.core.ports.LlmExtraction
import dev.thecodepapaya.cardmaxxing.core.ports.LlmField
import dev.thecodepapaya.cardmaxxing.core.ports.ParseMode
import dev.thecodepapaya.cardmaxxing.core.ports.ParseOutcome
import dev.thecodepapaya.cardmaxxing.core.ports.ScrubResult
import dev.thecodepapaya.cardmaxxing.core.ports.Scrubber
import dev.thecodepapaya.cardmaxxing.core.ports.SenderFilter
import dev.thecodepapaya.cardmaxxing.core.ports.StoredTemplate
import dev.thecodepapaya.cardmaxxing.core.ports.TemplateBackendResult
import dev.thecodepapaya.cardmaxxing.core.ports.TemplateMode
import java.security.MessageDigest
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class DefaultParsePipelineTest {
    private val now: Instant = Instant.parse("2026-12-23T10:00:00Z")
    private val receivedAt: Instant = Instant.parse("2026-12-21T09:02:30Z")

    // Synthetic message: invented bank, card digits and merchant.
    private val body = "Spent Rs.1,234.50 on card 4821 at ACME STORE on 21-12-26.\nAvl limit Rs.50,000.00"
    private val sms = IncomingSms("AD-SMPLBK-S", body, receivedAt)

    private val engine = FakeEngine()
    private val templates = FakeTemplateRepository()
    private val llm = FakeLlm(availability = LlmAvailability.UNAVAILABLE)
    private val guard = FakeGuard { GuardVerdict.Rejected("amount") }
    private val consent = FakeConsent()
    private val backend = FakeBackend()
    private val resolver = FakeResolver()
    private val store = FakeRawStore()
    private var scrubber: Scrubber = RuleScrubber()
    private var scrubRules: () -> ScrubRules = { bundledScrubRules }

    private val senders = DirectorySenderFilter(listed = mapOf("SMPLBK" to "sample-bank"))

    private fun pipeline(withLlm: Boolean = true, filter: SenderFilter = senders, at: Instant = now) = DefaultParsePipeline(
        scrubRules = { scrubRules() }, wording = { bundledWording },
        senderFilter = filter,
        templateEngine = engine,
        templateRepository = templates,
        detector = KeywordEventDetector(bundledWording),
        llm = if (withLlm) llm else null,
        guard = guard,
        scrubber = { text -> scrubber.scrub(text) },
        consent = consent,
        backend = backend,
        instrumentResolver = resolver,
        eventFactory = FakeEventFactory(),
        store = store,
        clock = Clock.fixed(at, ZoneOffset.UTC),
        pipelineVersion = 3,
    )

    private val id: RawSmsId get() = RawSmsIds.of("SMPLBK", receivedAt, body)

    // -------------------------------------------------------------------------------------------- sender filter

    @Test
    fun `unregistered, promotional and invalid senders are ignored and nothing is stored`() = runTest {
        val p = pipeline()
        assertEquals(ParseOutcome.Ignored(IgnoreReason.UNREGISTERED_SENDER), p.process(sms.copy(senderHeader = "AD-OTHERB-S"), ParseMode.ON_ARRIVAL))
        assertEquals(ParseOutcome.Ignored(IgnoreReason.PROMOTIONAL_SENDER), p.process(sms.copy(senderHeader = "VM-SMPLBK-P"), ParseMode.ON_ARRIVAL))
        assertEquals(ParseOutcome.Ignored(IgnoreReason.UNREGISTERED_SENDER), p.process(sms.copy(senderHeader = "+919000000001"), ParseMode.ON_ARRIVAL))
        assertTrue(store.raws.isEmpty())
        assertTrue(engine.matchModes.isEmpty())
    }

    // -------------------------------------------------------------------------------------------- templates

    @Test
    fun `template match parses, records parser version and updates local state`() = runTest {
        val tpl = template("smpl-spend-v1", TemplateStatus.ACTIVE)
        templates.stored[tpl.id] = StoredTemplate(tpl, TemplateLocalState(tpl.id, Instant.parse("2026-01-01T00:00:00Z"), null))
        engine.matcher = { _, _ -> spendExtraction("smpl-spend-v1", 123450) }

        val out = pipeline().process(sms, ParseMode.ON_ARRIVAL) as ParseOutcome.Parsed

        assertEquals(ParsedBy.TEMPLATE, out.by)
        assertEquals("smpl-spend-v1", out.templateId)
        assertEquals(id, out.rawSmsId)
        assertEquals(1, out.events.size)
        assertEquals(listOf(TemplateMode.NEW), engine.matchModes)
        val raw = store.raws.getValue(id)
        assertEquals(ParseStatus.PARSED, raw.status)
        assertEquals(ParserVersion(3, 1042), raw.parserVersion)
        assertEquals(now, raw.lastParsedAt)
        assertEquals(body, raw.body)
        assertEquals(receivedAt, templates.stored.getValue(tpl.id).state.lastMatchedAt)
        assertTrue(backend.requests.isEmpty())
        assertEquals(0, llm.extractCalls)
    }

    @Test
    fun `the same message twice is ignored the second time`() = runTest {
        engine.matcher = { _, _ -> spendExtraction(null) }
        val p = pipeline()
        p.process(sms, ParseMode.BACKFILL)
        assertEquals(ParseOutcome.Ignored(IgnoreReason.ALREADY_STORED), p.process(sms, ParseMode.BACKFILL))
    }

    // -------------------------------------------------------------------------------------------- detector

    @Test
    fun `no template and not a likely event - ignored, never stored`() = runTest {
        val otp = sms.copy(body = "123456 is the OTP for txn of Rs.2,500.00 on card 4821. Do not share.")
        assertEquals(ParseOutcome.Ignored(IgnoreReason.NOT_AN_EVENT), pipeline().process(otp, ParseMode.ON_ARRIVAL))
        assertTrue(store.raws.isEmpty())
        assertTrue(backend.requests.isEmpty())
    }

    // -------------------------------------------------------------------------------------------- on-device LLM

    private val llmOutput = LlmExtraction(
        eventType = EventType.SPEND,
        rail = Rail.CARD,
        fundingSource = FundingSource.CREDIT_CARD,
        fields = listOf(LlmField("amount", "1,234.50", "123450"), LlmField("card_last4", "4821", "4821")),
    )

    @Test
    fun `accepted LLM output parses without contacting the backend`() = runTest {
        llm.availability = LlmAvailability.AVAILABLE
        llm.result = llmOutput
        guard.verdict = { GuardVerdict.Accepted(spendExtraction(null, 123450), emptyList()) }

        val out = pipeline().process(sms, ParseMode.ON_ARRIVAL) as ParseOutcome.Parsed

        assertEquals(ParsedBy.ON_DEVICE_LLM, out.by)
        assertNull(out.templateId)
        assertEquals(listOf(id), store.pendingInserts)
        assertTrue(backend.requests.isEmpty())
        assertTrue(consent.previews.isEmpty())
    }

    @Test
    fun `a refund under a condition is none, whether a template or the model reads it`() = runTest {
        val refund = spendExtraction("smpl-refund-v1", 50000).copy(eventType = EventType.REFUND)
        engine.matcher = { _, _ -> refund }
        val promised = sms.copy(body = "Rs.500 credited back to card 4821 if the order is cancelled.")
        assertEquals(ParseOutcome.Ignored(IgnoreReason.NOT_AN_EVENT), pipeline().process(promised, ParseMode.ON_ARRIVAL))
        assertTrue(store.raws.isEmpty())
        // The same template on one that came.
        val came = sms.copy(body = "Rs.500 credited back to card 4821 as the order was cancelled.")
        assertEquals(ParsedBy.TEMPLATE, (pipeline().process(came, ParseMode.ON_ARRIVAL) as ParseOutcome.Parsed).by)

        // The detector lets a payment through that has such a line beside it; the model must not book the line.
        engine.matcher = { _, _ -> null }
        llm.availability = LlmAvailability.AVAILABLE
        llm.result = llmOutput
        guard.verdict = { GuardVerdict.Accepted(refund, emptyList()) }
        val beside = sms.copy(body = "Rs.500 spent on card 4821 at ACME STORE. The amount is credited back if the order is cancelled.")
        assertTrue(pipeline().process(beside, ParseMode.ON_ARRIVAL) is ParseOutcome.Queued)
        assertEquals(1, llm.extractCalls)
        assertEquals(1, consent.previews.size, "like any message nothing could read, it is sent only after the user is asked")
        // Nor is a template of a payment touched by it.
        engine.matcher = { _, _ -> spendExtraction("smpl-spend-v1", 50000) }
        val spend = pipeline().process(beside.copy(receivedAt = receivedAt.plusSeconds(60)), ParseMode.ON_ARRIVAL)
        assertEquals(ParsedBy.TEMPLATE, (spend as ParseOutcome.Parsed).by)
    }

    @Test
    fun `rejected LLM output is discarded and the backend path runs`() = runTest {
        llm.availability = LlmAvailability.AVAILABLE
        llm.result = llmOutput.copy(fields = listOf(LlmField("amount", "9,999.00", "999900")))
        guard.verdict = { GuardVerdict.Rejected("amount") }
        backend.answer = { TemplateBackendResult.Success(template("gen-1")) }
        engine.tester = { _, _ -> spendExtraction("gen-1", 123450) }

        val out = pipeline().process(sms, ParseMode.ON_ARRIVAL) as ParseOutcome.Parsed

        assertEquals(ParsedBy.BACKEND_TEMPLATE, out.by)
        assertEquals(1, llm.extractCalls)
    }

    @Test
    fun `a message waits for a downloadable model, and a crashing model does not lose it`() = runTest {
        llm.availability = LlmAvailability.DOWNLOADABLE
        consent.decision = ConsentDecision.ASK_LATER
        val first = pipeline().process(sms, ParseMode.ON_ARRIVAL) as ParseOutcome.Queued
        assertEquals(ReviewReason.WAITING_FOR_PHONE_MODEL, first.item.reason)
        assertEquals(0, llm.extractCalls)

        llm.availability = LlmAvailability.AVAILABLE
        llm.throwOnExtract = true
        val other = sms.copy(receivedAt = receivedAt.plusSeconds(60))
        val out = pipeline().process(other, ParseMode.ON_ARRIVAL) as ParseOutcome.Queued
        assertEquals(ReviewReason.WAITING_FOR_PHONE_MODEL, out.item.reason)
        assertTrue(consent.previews.isEmpty())
    }

    /** Runs the waiting message again as a batch does and returns its review item. */
    private suspend fun retried(at: Instant = now, mode: ParseMode = ParseMode.BACKFILL) =
        (pipeline(at = at).retry(id, mode) as ParseOutcome.Queued).item

    @Test
    fun `a waiting message uses no attempts until the model is there, then three without an answer end the wait`() = runTest {
        consent.decision = ConsentDecision.ASK_LATER
        llm.availability = LlmAvailability.DOWNLOADABLE
        pipeline().process(sms, ParseMode.ON_ARRIVAL)
        repeat(5) { assertEquals(ReviewReason.WAITING_FOR_PHONE_MODEL to 0, retried().let { it.reason to it.attempts }) }

        llm.availability = LlmAvailability.AVAILABLE
        llm.throwOnExtract = true
        assertEquals(ReviewReason.WAITING_FOR_PHONE_MODEL to 1, retried().let { it.reason to it.attempts })
        pipeline().reparse(listOf(id))
        assertEquals(1, store.reviews.getValue(id).attempts, "a re-parse is not counted")
        assertEquals(ReviewReason.WAITING_FOR_PHONE_MODEL to 2, retried().let { it.reason to it.attempts })
        assertTrue(consent.previews.isEmpty())
        assertEquals(ReviewReason.AWAITING_UPLOAD_CONSENT, retried().reason)

        // It has moved on: another run without an answer does not take the choice away again.
        assertEquals(ReviewReason.AWAITING_UPLOAD_CONSENT, retried().reason)
        llm.availability = LlmAvailability.DOWNLOADABLE
        assertEquals(ReviewReason.AWAITING_UPLOAD_CONSENT, retried().reason)
    }

    @Test
    fun `after seven days the message is offered for sending although the model never came`() = runTest {
        consent.decision = ConsentDecision.ASK_LATER
        llm.availability = LlmAvailability.DOWNLOADABLE
        pipeline().process(sms, ParseMode.BACKFILL)
        assertEquals(ReviewReason.WAITING_FOR_PHONE_MODEL, retried(now.plus(Duration.ofDays(7)).minusSeconds(1)).reason)
        assertEquals(ReviewReason.AWAITING_UPLOAD_CONSENT, retried(now.plus(Duration.ofDays(7))).reason)
    }

    @Test
    fun `the wait ends when the model answers without a usable result, or the phone turns out to have none`() = runTest {
        consent.decision = ConsentDecision.ASK_LATER
        suspend fun afterWaiting(then: () -> Unit): ReviewReason {
            store.raws.clear()
            store.reviews.clear()
            llm.availability = LlmAvailability.DOWNLOADABLE
            pipeline().process(sms, ParseMode.BACKFILL)
            then()
            return retried().reason
        }
        assertEquals(ReviewReason.AWAITING_UPLOAD_CONSENT, afterWaiting { llm.availability = LlmAvailability.AVAILABLE })
        assertEquals(ReviewReason.AWAITING_UPLOAD_CONSENT, afterWaiting { llm.availability = LlmAvailability.UNAVAILABLE })
        val rejected = afterWaiting {
            llm.availability = LlmAvailability.AVAILABLE
            llm.result = llmOutput
        }
        assertEquals(ReviewReason.AWAITING_UPLOAD_CONSENT, rejected)
    }

    @Test
    fun `a waiting message is never sent, even if sending is allowed and whatever the model does`() = runTest {
        consent.decision = ConsentDecision.ALLOW
        llm.availability = LlmAvailability.DOWNLOADABLE
        pipeline().process(sms, ParseMode.ON_ARRIVAL)
        assertEquals(ReviewReason.WAITING_FOR_PHONE_MODEL, retried(mode = ParseMode.ON_ARRIVAL).reason)
        llm.availability = LlmAvailability.AVAILABLE
        llm.throwOnExtract = true
        assertEquals(ReviewReason.WAITING_FOR_PHONE_MODEL, retried(mode = ParseMode.ON_ARRIVAL).reason)
        // The run that ends the wait only puts the question to the user.
        llm.throwOnExtract = false
        assertEquals(ReviewReason.AWAITING_UPLOAD_CONSENT, retried(mode = ParseMode.ON_ARRIVAL).reason)
        assertTrue(consent.previews.isEmpty())
        assertTrue(backend.requests.isEmpty())
    }

    @Test
    fun `a re-parse that queues a message the model has not tried makes it wait`() = runTest {
        llm.availability = LlmAvailability.DOWNLOADABLE
        store.insertPending(rawPending())
        val out = pipeline().reparse(listOf(id)).single() as ParseOutcome.Queued
        assertEquals(ReviewReason.WAITING_FOR_PHONE_MODEL to 0, out.item.reason to out.item.attempts)
    }

    private fun rawPending() = RawSms(id, sms.senderHeader, "SMPLBK", receivedAt, body, ParseStatus.PENDING, null, null, null, null)

    @Test
    fun `phones without a model go straight to backend templating`() = runTest {
        consent.decision = ConsentDecision.DENY
        val out = pipeline(withLlm = false).process(sms, ParseMode.ON_ARRIVAL) as ParseOutcome.Queued
        assertEquals(ReviewReason.UPLOAD_DECLINED, out.item.reason)
    }

    // -------------------------------------------------------------------------------------------- backend templating

    @Test
    fun `backend template is tested against the original, stored as candidate with fresh state, then parses`() = runTest {
        backend.answer = { TemplateBackendResult.Success(template("gen-1")) }
        engine.tester = { t, b -> if (t.id == "gen-1" && b == body) spendExtraction("gen-1", 123450) else null }

        val out = pipeline().process(sms, ParseMode.ON_ARRIVAL) as ParseOutcome.Parsed

        assertEquals(ParsedBy.BACKEND_TEMPLATE, out.by)
        assertEquals("gen-1", out.templateId)
        assertEquals(listOf(body), engine.testedBodies)
        assertEquals(listOf("gen-1"), templates.direct.map { it.id })
        // Received before the template was stored: firstSeenAt stays the retirement reference.
        assertEquals(TemplateLocalState("gen-1", now, null), templates.stored.getValue("gen-1").state)
        assertEquals("gen-1", store.raws.getValue(id).templateId)
    }

    @Test
    fun `only scrubbed text leaves the phone`() = runTest {
        backend.answer = { TemplateBackendResult.Refused("no") }
        pipeline().process(sms, ParseMode.ON_ARRIVAL)

        val request = backend.requests.single()
        assertEquals("SMPLBK", request.senderKey)
        assertEquals(EventType.SPEND, request.detectedType)
        assertEquals(
            "Spent Rs.{AMT} on card {CARD4} at {MERCHANT} on {DATE:dd-MM-yy}. Avl limit Rs.{BAL}",
            request.scrubbedText,
        )
        for (secret in listOf("1,234.50", "4821", "ACME STORE", "21-12-26", "50,000.00")) {
            assertFalse(request.scrubbedText.contains(secret), secret)
        }
        assertEquals(request.scrubbedText, consent.previews.single().scrubbedText)
    }

    @Test
    fun `a backfilled message 200 days old does not retire the template it brought in`() = runTest {
        val old = sms.copy(receivedAt = now.minus(Duration.ofDays(200)))
        backend.answer = { TemplateBackendResult.Success(template("gen-old")) }
        engine.tester = { _, _ -> spendExtraction("gen-old") }

        assertTrue(pipeline().process(old, ParseMode.BACKFILL) is ParseOutcome.Parsed)

        val state = templates.stored.getValue("gen-old").state
        assertEquals(now, state.firstSeenAt)
        assertNull(state.lastMatchedAt)
        assertFalse(state.isRetiredAsOf(now))
        assertFalse(state.isRetiredAsOf(now.plus(Duration.ofDays(30))))

        // A local template match on another old message does not move the reference back either.
        engine.matcher = { _, _ -> spendExtraction("gen-old") }
        pipeline().process(old.copy(receivedAt = old.receivedAt.plusSeconds(60)), ParseMode.BACKFILL)
        assertFalse(templates.stored.getValue("gen-old").state.isRetiredAsOf(now))

        // A new message does record the match.
        val fresh = now.plusSeconds(3600)
        pipeline().process(sms.copy(receivedAt = fresh), ParseMode.ON_ARRIVAL)
        assertEquals(fresh, templates.stored.getValue("gen-old").state.lastMatchedAt)
    }

    @Test
    fun `a newer version of a known template is stored as returned, the same version is not`() = runTest {
        val firstSeen = Instant.parse("2026-06-01T00:00:00Z")
        val v7 = template("gen-k", TemplateStatus.ACTIVE)
        templates.stored[v7.id] = StoredTemplate(v7, TemplateLocalState(v7.id, firstSeen, null))
        engine.tester = { _, _ -> spendExtraction("gen-k") }

        backend.answer = { TemplateBackendResult.Success(v7) }
        pipeline().process(sms, ParseMode.ON_ARRIVAL)
        assertTrue(templates.direct.isEmpty())
        assertEquals(TemplateLocalState(v7.id, firstSeen, receivedAt), templates.stored.getValue(v7.id).state)

        val v9 = v7.copy(version = 9, status = TemplateStatus.CANDIDATE)
        backend.answer = { TemplateBackendResult.Success(v9) }
        val later = sms.copy(receivedAt = receivedAt.plusSeconds(60))
        assertTrue(pipeline().process(later, ParseMode.ON_ARRIVAL) is ParseOutcome.Parsed)
        assertEquals(listOf(9L), templates.direct.map { it.version })
        assertEquals(9L, templates.stored.getValue(v7.id).template.version)
        assertEquals(firstSeen, templates.stored.getValue(v7.id).state.firstSeenAt)
    }

    @Test
    fun `an older copy of a template this phone knows as withdrawn is not used`() = runTest {
        val withdrawn = template("gen-x", TemplateStatus.WITHDRAWN).copy(version = 8)
        templates.stored[withdrawn.id] = StoredTemplate(withdrawn, TemplateLocalState(withdrawn.id, now, null))
        backend.answer = { TemplateBackendResult.Success(withdrawn.copy(version = 7, status = TemplateStatus.CANDIDATE)) }
        engine.tester = { _, _ -> spendExtraction("gen-x") }
        val out = pipeline().process(sms, ParseMode.ON_ARRIVAL) as ParseOutcome.Queued
        assertEquals(ReviewReason.TEMPLATE_TEST_FAILED, out.item.reason)
        assertTrue(engine.testedBodies.isEmpty())
    }

    @Test
    fun `failed local test queues TEMPLATE_TEST_FAILED and does not keep the template`() = runTest {
        backend.answer = { TemplateBackendResult.Success(template("gen-bad")) }
        engine.tester = { _, _ -> null }

        val out = pipeline().process(sms, ParseMode.ON_ARRIVAL) as ParseOutcome.Queued

        assertEquals(ReviewReason.TEMPLATE_TEST_FAILED, out.item.reason)
        assertEquals(EventType.SPEND, out.item.detectedType)
        assertEquals(1, out.item.attempts)
        assertTrue(templates.direct.isEmpty())
        assertEquals(ParseStatus.IN_REVIEW, store.raws.getValue(id).status)
    }

    @Test
    fun `withdrawn template from the backend is not trusted`() = runTest {
        backend.answer = { TemplateBackendResult.Success(template("gen-w", TemplateStatus.WITHDRAWN)) }
        engine.tester = { _, _ -> spendExtraction("gen-w") }
        val out = pipeline().process(sms, ParseMode.ON_ARRIVAL) as ParseOutcome.Queued
        assertEquals(ReviewReason.TEMPLATE_TEST_FAILED, out.item.reason)
    }

    @Test
    fun `consent decisions`() = runTest {
        consent.decision = ConsentDecision.ASK_LATER
        assertEquals(ReviewReason.AWAITING_UPLOAD_CONSENT, (pipeline().process(sms, ParseMode.BACKFILL) as ParseOutcome.Queued).item.reason)
        assertEquals(listOf(ParseMode.BACKFILL), consent.modes)
        assertTrue(backend.requests.isEmpty())
    }

    @Test
    fun `rate limits, refusals and network errors queue BACKEND_UNAVAILABLE`() = runTest {
        val answers = listOf<() -> TemplateBackendResult>(
            { TemplateBackendResult.RateLimited(null) },
            { TemplateBackendResult.Refused("rejected") },
            { TemplateBackendResult.Unavailable(null) },
            { throw java.io.IOException("offline") },
        )
        answers.forEachIndexed { i, answer ->
            backend.answer = { answer() }
            val m = sms.copy(receivedAt = receivedAt.plusSeconds(i.toLong()))
            val out = pipeline().process(m, ParseMode.ON_ARRIVAL) as ParseOutcome.Queued
            assertEquals(ReviewReason.BACKEND_UNAVAILABLE, out.item.reason)
        }
    }

    @Test
    fun `scrubbed text with a 4-digit run is never uploaded`() = runTest {
        scrubber = Scrubber { text -> ScrubResult(text, emptyList()) }
        val out = pipeline().process(sms, ParseMode.ON_ARRIVAL) as ParseOutcome.Queued
        assertTrue(backend.requests.isEmpty())
        assertTrue(consent.previews.isEmpty())
        assertEquals(ReviewReason.BACKEND_UNAVAILABLE, out.item.reason)

        llm.availability = LlmAvailability.AVAILABLE
        llm.result = llmOutput
        val other = sms.copy(receivedAt = receivedAt.plusSeconds(5))
        val out2 = pipeline().process(other, ParseMode.ON_ARRIVAL) as ParseOutcome.Queued
        assertEquals(ReviewReason.LLM_GUARD_REJECTED, out2.item.reason)
        assertTrue(backend.requests.isEmpty())
    }

    @Test
    fun `unknown instrument queues INSTRUMENT_UNKNOWN`() = runTest {
        resolver.known = false
        engine.matcher = { _, _ -> spendExtraction(null) }
        val out = pipeline().process(sms, ParseMode.ON_ARRIVAL) as ParseOutcome.Queued
        assertEquals(ReviewReason.INSTRUMENT_UNKNOWN, out.item.reason)
        assertTrue(store.events[id].isNullOrEmpty())
    }

    // -------------------------------------------------------------------------------------------- reparse and retry

    @Test
    fun `reparse uses REPARSE mode, never calls the backend, and resolves the review item when a template now matches`() = runTest {
        consent.decision = ConsentDecision.ASK_LATER
        val p = pipeline()
        p.process(sms, ParseMode.ON_ARRIVAL)
        assertEquals(ReviewReason.AWAITING_UPLOAD_CONSENT, store.reviews.getValue(id).reason)

        // Still nothing matches: stays queued with the same reason, one more attempt, no backend call.
        val again = p.reparse(listOf(id)).single() as ParseOutcome.Queued
        assertEquals(ReviewReason.AWAITING_UPLOAD_CONSENT, again.item.reason)
        assertEquals(2, again.item.attempts)
        assertEquals(now, again.item.createdAt)

        // A new template arrives and matches.
        val tpl = template("smpl-spend-v2", TemplateStatus.ACTIVE)
        templates.stored[tpl.id] = StoredTemplate(tpl, TemplateLocalState(tpl.id, now, null))
        engine.matcher = { mode, _ -> if (mode == TemplateMode.REPARSE) spendExtraction(tpl.id) else null }
        val parsed = p.reparse(listOf(id, RawSmsId("unknown"))).single() as ParseOutcome.Parsed

        assertEquals(ParsedBy.TEMPLATE, parsed.by)
        assertTrue(backend.requests.isEmpty())
        assertEquals(1, consent.previews.size)
        val item = store.reviews.getValue(id)
        assertEquals(ReviewResolution.PARSED_BY_NEW_TEMPLATE, item.resolution)
        assertEquals(now, item.resolvedAt)
        assertEquals(ParseStatus.PARSED, store.raws.getValue(id).status)
        assertTrue(engine.matchModes.drop(1).all { it == TemplateMode.REPARSE })
    }

    @Test
    fun `reparse of a message whose template was withdrawn drops its events`() = runTest {
        val tpl = template("old", TemplateStatus.ACTIVE)
        templates.stored[tpl.id] = StoredTemplate(tpl, TemplateLocalState(tpl.id, Instant.parse("2026-01-01T00:00:00Z"), null))
        engine.matcher = { _, _ -> spendExtraction("old") }
        val p = pipeline()
        p.process(sms, ParseMode.ON_ARRIVAL)
        assertEquals(1, store.events.getValue(id).size)

        templates.stored[tpl.id] = templates.stored.getValue(tpl.id).let { it.copy(template = it.template.copy(status = TemplateStatus.WITHDRAWN)) }
        engine.matcher = { _, _ -> null }
        val out = p.reparse(listOf(id)).single() as ParseOutcome.Queued
        assertEquals(ReviewReason.BACKEND_UNAVAILABLE, out.item.reason)
        assertNull(store.events[id])
        assertNull(store.raws.getValue(id).parserVersion)
    }

    @Test
    fun `reparse keeps a parse by the on-device model unless a template now matches`() = runTest {
        llm.availability = LlmAvailability.AVAILABLE
        llm.result = llmOutput
        guard.verdict = { GuardVerdict.Accepted(spendExtraction(null, 123450), emptyList()) }
        val p = pipeline()
        p.process(sms, ParseMode.ON_ARRIVAL)
        val before = store.raws.getValue(id)
        assertEquals(ParsedBy.ON_DEVICE_LLM, before.parsedBy)

        // No template matches and the model is gone: the parse and its events stay, nothing is queued.
        llm.availability = LlmAvailability.UNAVAILABLE
        assertTrue(p.reparse(listOf(id)).isEmpty())
        assertEquals(before, store.raws.getValue(id))
        assertEquals(1, store.events.getValue(id).size)
        assertNull(store.reviews[id])

        // A template that matches now replaces the model's parse.
        val tpl = template("smpl-spend-v3", TemplateStatus.ACTIVE)
        templates.stored[tpl.id] = StoredTemplate(tpl, TemplateLocalState(tpl.id, Instant.parse("2026-01-01T00:00:00Z"), null))
        engine.matcher = { mode, _ -> if (mode == TemplateMode.REPARSE) spendExtraction(tpl.id) else null }
        val out = p.reparse(listOf(id)).single() as ParseOutcome.Parsed
        assertEquals(ParsedBy.TEMPLATE, out.by)
        assertEquals(tpl.id, store.raws.getValue(id).templateId)
    }

    @Test
    fun `reparse keeps a parse by a template still in force`() = runTest {
        val tpl = template("live", TemplateStatus.ACTIVE)
        templates.stored[tpl.id] = StoredTemplate(tpl, TemplateLocalState(tpl.id, Instant.parse("2026-01-01T00:00:00Z"), null))
        engine.matcher = { mode, _ -> if (mode == TemplateMode.NEW) spendExtraction(tpl.id) else null }
        val p = pipeline()
        p.process(sms, ParseMode.ON_ARRIVAL)
        assertTrue(p.reparse(listOf(id)).isEmpty())
        assertEquals(ParseStatus.PARSED, store.raws.getValue(id).status)
        assertEquals(1, store.events.getValue(id).size)
    }

    @Test
    fun `reparse skips dismissed messages`() = runTest {
        consent.decision = ConsentDecision.DENY
        val p = pipeline()
        p.process(sms, ParseMode.ON_ARRIVAL)
        store.raws[id] = store.raws.getValue(id).copy(status = ParseStatus.DISMISSED)
        assertTrue(p.reparse(listOf(id)).isEmpty())
    }

    @Test
    fun `a Not now while the daily retry loads the templates stands`() = runTest {
        consent.decision = ConsentDecision.ASK_LATER
        pipeline().process(sms, ParseMode.ON_ARRIVAL)
        templates.onTemplates = { store.reviews[id] = store.reviews.getValue(id).copy(reason = ReviewReason.UPLOAD_DECLINED) }
        assertEquals(ParseOutcome.Ignored(IgnoreReason.ALREADY_STORED), pipeline().retry(id, ParseMode.BACKFILL))
        assertEquals(ReviewReason.UPLOAD_DECLINED, store.reviews.getValue(id).reason)
    }

    @Test
    fun `a message skipped during the run never reaches the resolver`() = runTest {
        consent.decision = ConsentDecision.ASK_LATER
        pipeline().process(sms, ParseMode.ON_ARRIVAL)
        templates.onTemplates = { store.raws[id] = store.raws.getValue(id).copy(status = ParseStatus.DISMISSED) }
        engine.matcher = { _, _ -> spendExtraction(null) }
        assertEquals(ParseOutcome.Ignored(IgnoreReason.ALREADY_STORED), pipeline().retry(id, ParseMode.BACKFILL))
        assertEquals(0, resolver.calls)
        assertEquals(ParseStatus.DISMISSED, store.raws.getValue(id).status)
    }

    @Test
    fun `retry after consent goes to the backend`() = runTest {
        consent.decision = ConsentDecision.ASK_LATER
        val p = pipeline()
        p.process(sms, ParseMode.ON_ARRIVAL)

        consent.decision = ConsentDecision.ALLOW
        backend.answer = { TemplateBackendResult.Success(template("gen-2")) }
        engine.tester = { _, _ -> spendExtraction("gen-2") }
        val out = p.retry(id, ParseMode.ON_ARRIVAL) as ParseOutcome.Parsed

        assertEquals(ParsedBy.BACKEND_TEMPLATE, out.by)
        assertEquals(ReviewResolution.PARSED_BY_NEW_TEMPLATE, store.reviews.getValue(id).resolution)
        assertNull(p.retry(id, ParseMode.ON_ARRIVAL))
    }

    // -------------------------------------------------------------------------------------------- ids

    @Test
    fun `raw sms id is the sha-256 of key, epoch millis and body`() {
        val expected = MessageDigest.getInstance("SHA-256")
            .digest("SMPLBK\n${receivedAt.toEpochMilli()}\n$body".toByteArray())
            .joinToString("") { "%02x".format(it) }
        assertEquals(RawSmsId(expected), RawSmsIds.of("SMPLBK", receivedAt, body))
        assertEquals(64, expected.length)
    }

    // -------------------------------------------------------------------------------------------- the pack's scrub rules

    /** The bundled rules with [edit] on their list of rules. */
    private fun rules(edit: (List<JsonElement>) -> List<JsonElement>): ScrubRules {
        val file = Json.parseToJsonElement(BundledPack.read("scrub_rules.json").toString(Charsets.UTF_8)).jsonObject
        return ScrubRules.parse(JsonObject(file + ("rules" to JsonArray(edit(file.getValue("rules").jsonArray)))).toString().toByteArray())
    }

    private suspend fun uploads(scrubbed: String): Boolean {
        scrubber = Scrubber { ScrubResult(scrubbed, emptyList()) }
        store.raws.clear()
        backend.requests.clear()
        pipeline(withLlm = false).process(sms, ParseMode.ON_ARRIVAL)
        return backend.requests.isNotEmpty()
    }

    @Test
    fun `the rules in use decide what may be uploaded, looser or stricter`() = runTest {
        assertTrue(uploads("Rs.{AMT} on card {CARD4} at 123"))
        for (text in listOf("card 4821", "card XX४८२१", "Rs.500 sent to x@ybl", "Rs.{AMT}\u00A0spent")) assertFalse(uploads(text), text)

        scrubRules = { rules { all -> all.filterNot { it.jsonObject.getValue("id").jsonPrimitive.content == "digit_run" } } }
        assertTrue(uploads("card 4821"), "one rule fewer accepts it")

        val noCard = Json.parseToJsonElement("""{"id":"no_card","kind":"reject_match","reason":"unscrubbed_text","message":"names a card","pattern":"card"}""")
        scrubRules = { rules { it + noCard } }
        assertFalse(uploads("Rs.{AMT} on card {CARD4} at 123"), "one rule more refuses it")
    }

    @Test
    fun `with rules that cannot be read nothing is uploaded and the message waits`() = runTest {
        scrubRules = { throw IllegalArgumentException("no rules") }
        assertFalse(uploads("Rs.{AMT} on card {CARD4} at 123"))
        assertEquals(ParseStatus.IN_REVIEW, store.raws.getValue(id).status)
    }
}
