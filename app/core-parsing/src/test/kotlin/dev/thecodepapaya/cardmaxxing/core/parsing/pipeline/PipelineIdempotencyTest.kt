package dev.thecodepapaya.cardmaxxing.core.parsing.pipeline

import dev.thecodepapaya.cardmaxxing.core.parsing.bundledScrubRules
import dev.thecodepapaya.cardmaxxing.core.model.EventType
import dev.thecodepapaya.cardmaxxing.core.model.FundingSource
import dev.thecodepapaya.cardmaxxing.core.model.ParseStatus
import dev.thecodepapaya.cardmaxxing.core.model.ParsedBy
import dev.thecodepapaya.cardmaxxing.core.model.Rail
import dev.thecodepapaya.cardmaxxing.core.model.RawSmsId
import dev.thecodepapaya.cardmaxxing.core.model.ReviewReason
import dev.thecodepapaya.cardmaxxing.core.model.TemplateLocalState
import dev.thecodepapaya.cardmaxxing.core.model.catalog.Sender
import dev.thecodepapaya.cardmaxxing.core.model.catalog.SenderKind
import dev.thecodepapaya.cardmaxxing.core.model.template.TemplateStatus
import dev.thecodepapaya.cardmaxxing.core.parsing.detect.KeywordEventDetector
import dev.thecodepapaya.cardmaxxing.core.parsing.detect.RegistrySenderFilter
import dev.thecodepapaya.cardmaxxing.core.parsing.scrub.RuleScrubber
import dev.thecodepapaya.cardmaxxing.core.ports.ConsentDecision
import dev.thecodepapaya.cardmaxxing.core.ports.GuardVerdict
import dev.thecodepapaya.cardmaxxing.core.ports.IgnoreReason
import dev.thecodepapaya.cardmaxxing.core.ports.IncomingSms
import dev.thecodepapaya.cardmaxxing.core.ports.LlmAvailability
import dev.thecodepapaya.cardmaxxing.core.ports.LlmExtraction
import dev.thecodepapaya.cardmaxxing.core.ports.ParseMode
import dev.thecodepapaya.cardmaxxing.core.ports.ParseOutcome
import dev.thecodepapaya.cardmaxxing.core.ports.TemplateBackendResult
import dev.thecodepapaya.cardmaxxing.core.ports.StoredTemplate
import dev.thecodepapaya.cardmaxxing.core.ports.TemplateMode
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Re-runs: the live receiver, the inbox backfill and the backlog re-parse all see the same messages. Synthetic SMS only. */
class PipelineIdempotencyTest {
    private val now: Instant = Instant.parse("2026-12-23T10:00:00Z")
    private val receivedAt: Instant = Instant.parse("2026-12-21T09:02:30Z")
    private val body = "Spent Rs.1,234.50 on card 4821 at ACME STORE on 21-12-26. Avl limit Rs.50,000.00"
    private val sms = IncomingSms("AD-SMPLBK-S", body, receivedAt)

    private val engine = FakeEngine()
    private val templates = FakeTemplateRepository()
    private val consent = FakeConsent(ConsentDecision.ASK_LATER)
    private val backend = FakeBackend()
    private val store = FakeRawStore()

    private val llm = FakeLlm(availability = LlmAvailability.UNAVAILABLE)
    private val guard = FakeGuard { GuardVerdict.Rejected("amount") }

    private val pipeline = DefaultParsePipeline(
        scrubRules = { bundledScrubRules },
        senderFilter = RegistrySenderFilter(listOf(Sender("SMPLBK", "sample-bank", SenderKind.TRANSACTIONAL))),
        templateEngine = engine,
        templateRepository = templates,
        detector = KeywordEventDetector(),
        llm = llm,
        guard = guard,
        scrubber = { text -> RuleScrubber().scrub(text) },
        consent = consent,
        backend = backend,
        instrumentResolver = FakeResolver(),
        eventFactory = FakeEventFactory(),
        store = store,
        clock = Clock.fixed(now, ZoneOffset.UTC),
        pipelineVersion = 3,
    )

    private fun addTemplate(id: String) {
        val tpl = template(id, TemplateStatus.ACTIVE)
        templates.stored[tpl.id] = StoredTemplate(tpl, TemplateLocalState(tpl.id, Instant.parse("2026-01-01T00:00:00Z"), null))
    }

    @Test
    fun `a message seen on arrival is not processed again by the backfill or a second delivery`() = runTest {
        addTemplate("smpl-spend-v1")
        engine.matcher = { _, _ -> spendExtraction("smpl-spend-v1") }
        assertTrue(pipeline.process(sms, ParseMode.ON_ARRIVAL) is ParseOutcome.Parsed)
        val events = store.events.toMap()
        for (mode in listOf(ParseMode.ON_ARRIVAL, ParseMode.BACKFILL, ParseMode.BACKFILL)) {
            assertEquals(ParseOutcome.Ignored(IgnoreReason.ALREADY_STORED), pipeline.process(sms, mode))
        }
        // The same message through another operator prefix or category suffix has the same normalised key.
        for (header in listOf("VM-SMPLBK-T", "jd-smplbk", " SMPLBK ")) {
            assertEquals(ParseOutcome.Ignored(IgnoreReason.ALREADY_STORED), pipeline.process(sms.copy(senderHeader = header), ParseMode.BACKFILL))
        }
        assertEquals(1, store.raws.size)
        assertEquals(events, store.events)
    }

    @Test
    fun `the same text at another instant is a different message`() = runTest {
        addTemplate("smpl-spend-v1")
        engine.matcher = { _, _ -> spendExtraction("smpl-spend-v1") }
        val a = pipeline.process(sms, ParseMode.ON_ARRIVAL) as ParseOutcome.Parsed
        val b = pipeline.process(sms.copy(receivedAt = receivedAt.plusMillis(1)), ParseMode.ON_ARRIVAL) as ParseOutcome.Parsed
        assertNotEquals(a.rawSmsId, b.rawSmsId)
        assertEquals(2, store.raws.size)
    }

    @Test
    fun `a queued message is not sent to the backend again when it is delivered again`() = runTest {
        consent.decision = ConsentDecision.ALLOW
        pipeline.process(sms, ParseMode.ON_ARRIVAL)
        val sent = backend.requests.size
        assertEquals(1, sent)
        pipeline.process(sms, ParseMode.ON_ARRIVAL)
        pipeline.process(sms, ParseMode.BACKFILL)
        assertEquals(sent, backend.requests.size)
    }

    @Test
    fun `a slow run that gives up does not undo a parse another run stored meanwhile`() = runTest {
        consent.decision = ConsentDecision.ALLOW
        backend.answer = { _ ->
            // While this run waits for the server, another one parses the message.
            val raw = store.raws.values.single()
            store.raws[raw.id] = raw.copy(status = ParseStatus.PARSED, lastParsedAt = now)
            store.events[raw.id] = emptyList()
            TemplateBackendResult.Unavailable(null)
        }
        assertEquals(ParseOutcome.Ignored(IgnoreReason.ALREADY_STORED), pipeline.process(sms, ParseMode.ON_ARRIVAL))
        assertEquals(ParseStatus.PARSED, store.raws.values.single().status)
        assertTrue(store.events.containsKey(store.raws.keys.single()))
        assertTrue(store.reviews.isEmpty())
    }

    /** Queues the message, then lets the phone's model read it, running [meanwhile] while it does. */
    private suspend fun retryOnPhone(meanwhile: (RawSmsId) -> Unit): Pair<RawSmsId, ParseOutcome?> {
        pipeline.process(sms, ParseMode.ON_ARRIVAL)
        val id = store.raws.keys.single()
        llm.availability = LlmAvailability.AVAILABLE
        llm.result = LlmExtraction(EventType.SPEND, Rail.CARD, FundingSource.CREDIT_CARD, emptyList())
        guard.verdict = {
            meanwhile(id)
            GuardVerdict.Accepted(spendExtraction(null), emptyList())
        }
        return id to pipeline.retry(id, ParseMode.BACKFILL)
    }

    @Test
    fun `a parse does not undo a skip made while it was running`() = runTest {
        val (id, outcome) = retryOnPhone { store.raws[it] = store.raws.getValue(it).copy(status = ParseStatus.DISMISSED) }
        assertEquals(ParseOutcome.Ignored(IgnoreReason.ALREADY_STORED), outcome)
        assertEquals(ParseStatus.DISMISSED, store.raws.getValue(id).status)
        assertTrue(store.events[id].isNullOrEmpty())
    }

    @Test
    fun `a parse does not undo a manual entry made while it was running`() = runTest {
        val (id, outcome) = retryOnPhone {
            store.raws[it] = store.raws.getValue(it).copy(status = ParseStatus.PARSED, parsedBy = ParsedBy.MANUAL)
        }
        assertEquals(ParseOutcome.Ignored(IgnoreReason.ALREADY_STORED), outcome)
        assertEquals(ParsedBy.MANUAL, store.raws.getValue(id).parsedBy)
    }

    @Test
    fun `a parse may replace another parse stored meanwhile, and resolves the review item`() = runTest {
        val (id, outcome) = retryOnPhone {
            store.raws[it] = store.raws.getValue(it).copy(status = ParseStatus.PARSED, parsedBy = ParsedBy.TEMPLATE, lastParsedAt = now)
        }
        assertTrue(outcome is ParseOutcome.Parsed)
        assertEquals(ParsedBy.ON_DEVICE_LLM, store.raws.getValue(id).parsedBy)
        assertEquals(now, store.reviews.getValue(id).resolvedAt)
    }

    private fun decline(id: RawSmsId) {
        store.reviews[id] = store.reviews.getValue(id).copy(reason = ReviewReason.UPLOAD_DECLINED)
    }

    @Test
    fun `not now said while a retry runs is not asked again`() = runTest {
        pipeline.process(sms, ParseMode.ON_ARRIVAL)
        val id = store.raws.keys.single()
        llm.availability = LlmAvailability.AVAILABLE
        llm.result = LlmExtraction(EventType.SPEND, Rail.CARD, FundingSource.CREDIT_CARD, emptyList())
        guard.verdict = { decline(id); GuardVerdict.Rejected("amount") }
        assertEquals(ParseOutcome.Ignored(IgnoreReason.ALREADY_STORED), pipeline.retry(id, ParseMode.BACKFILL))
        assertEquals(ReviewReason.UPLOAD_DECLINED, store.reviews.getValue(id).reason)
        assertEquals(ParseStatus.IN_REVIEW, store.raws.getValue(id).status)
    }

    @Test
    fun `not now said before the batch reaches the message is not asked again, but the user can still send it`() = runTest {
        pipeline.process(sms, ParseMode.ON_ARRIVAL)
        val id = store.raws.keys.single()
        decline(id)
        assertEquals(null, pipeline.retry(id, ParseMode.BACKFILL))
        assertEquals(ReviewReason.UPLOAD_DECLINED, store.reviews.getValue(id).reason)

        consent.decision = ConsentDecision.ALLOW
        val sent = pipeline.retry(id, ParseMode.ON_ARRIVAL) as ParseOutcome.Queued
        assertEquals(1, backend.requests.size)
        assertEquals(ReviewReason.BACKEND_UNAVAILABLE, sent.item.reason)
    }

    @Test
    fun `re-parsing again after a successful re-parse changes nothing`() = runTest {
        pipeline.process(sms, ParseMode.ON_ARRIVAL)
        assertEquals(ParseStatus.IN_REVIEW, store.raws.values.single().status)
        val id = store.raws.keys.single()

        addTemplate("smpl-spend-v2")
        engine.matcher = { mode, _ -> if (mode == TemplateMode.REPARSE) spendExtraction("smpl-spend-v2") else null }
        assertTrue(pipeline.reparse(listOf(id)).single() is ParseOutcome.Parsed)
        val raw = store.raws.getValue(id)
        val events = store.events.getValue(id)
        val review = store.reviews.getValue(id)

        repeat(3) {
            // The template still matches, so the message is parsed again (D54); the stored result must not change.
            pipeline.reparse(listOf(id))
            assertEquals(raw, store.raws.getValue(id))
            assertEquals(events, store.events.getValue(id))
            assertEquals(review, store.reviews.getValue(id))
        }
        assertTrue(backend.requests.isEmpty())
    }

    @Test
    fun `re-parsing a list with repeats leaves one message with one set of events`() = runTest {
        pipeline.process(sms, ParseMode.ON_ARRIVAL)
        val id = store.raws.keys.single()
        addTemplate("smpl-spend-v2")
        engine.matcher = { mode, _ -> if (mode == TemplateMode.REPARSE) spendExtraction("smpl-spend-v2") else null }
        val outcomes = pipeline.reparse(listOf(id, id, id))
        assertTrue(outcomes.all { it is ParseOutcome.Parsed })
        assertEquals(1, store.raws.size)
        assertEquals(1, store.events.getValue(id).size)
        assertEquals(ParseStatus.PARSED, store.raws.getValue(id).status)
    }
}
