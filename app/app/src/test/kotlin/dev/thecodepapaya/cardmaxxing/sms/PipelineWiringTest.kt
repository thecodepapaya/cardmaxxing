package dev.thecodepapaya.cardmaxxing.sms

import dev.thecodepapaya.cardmaxxing.core.domain.DefaultBalanceTracker
import dev.thecodepapaya.cardmaxxing.core.domain.DefaultUpiDeduplicator
import dev.thecodepapaya.cardmaxxing.core.model.Event
import dev.thecodepapaya.cardmaxxing.core.model.EventType
import dev.thecodepapaya.cardmaxxing.core.model.FundingSource
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentKind
import dev.thecodepapaya.cardmaxxing.core.model.Paise
import dev.thecodepapaya.cardmaxxing.core.model.ParseStatus
import dev.thecodepapaya.cardmaxxing.core.model.ParsedBy
import dev.thecodepapaya.cardmaxxing.core.model.Rail
import dev.thecodepapaya.cardmaxxing.core.model.RawSms
import dev.thecodepapaya.cardmaxxing.core.model.ReviewReason
import dev.thecodepapaya.cardmaxxing.core.model.Spend
import dev.thecodepapaya.cardmaxxing.core.parsing.detect.KeywordEventDetector
import dev.thecodepapaya.cardmaxxing.core.parsing.pipeline.DefaultParsePipeline
import dev.thecodepapaya.cardmaxxing.core.parsing.pipeline.RawSmsIds
import dev.thecodepapaya.cardmaxxing.core.parsing.pipeline.RawSmsStore
import dev.thecodepapaya.cardmaxxing.core.parsing.scrub.RuleScrubber
import dev.thecodepapaya.cardmaxxing.core.parsing.template.DefaultTemplateEngine
import dev.thecodepapaya.cardmaxxing.core.ports.ConsentDecision
import dev.thecodepapaya.cardmaxxing.core.ports.ExtractionGuard
import dev.thecodepapaya.cardmaxxing.core.ports.FieldExtraction
import dev.thecodepapaya.cardmaxxing.core.ports.GuardVerdict
import dev.thecodepapaya.cardmaxxing.core.ports.IgnoreReason
import dev.thecodepapaya.cardmaxxing.core.ports.LlmAvailability
import dev.thecodepapaya.cardmaxxing.core.ports.LlmExtraction
import dev.thecodepapaya.cardmaxxing.core.ports.LlmField
import dev.thecodepapaya.cardmaxxing.core.ports.OnDeviceLlm
import dev.thecodepapaya.cardmaxxing.core.ports.ParseOutcome
import dev.thecodepapaya.cardmaxxing.core.ports.ParsedFields
import dev.thecodepapaya.cardmaxxing.core.ports.TemplateBackend
import dev.thecodepapaya.cardmaxxing.core.ports.TemplateBackendResult
import dev.thecodepapaya.cardmaxxing.core.ports.TemplateRequest
import dev.thecodepapaya.cardmaxxing.llm.GeminiNanoLlm
import dev.thecodepapaya.cardmaxxing.llm.ModelStatus
import dev.thecodepapaya.cardmaxxing.llm.PromptModel
import dev.thecodepapaya.cardmaxxing.pack.TestPacks
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The sms package wired to core-parsing's real pipeline, template engine, detector and scrubber, with in-memory
 * stores standing in for the encrypted database.
 */
class PipelineWiringTest {
    private class FakeLlm : OnDeviceLlm {
        var extractCalls = 0
        override suspend fun availability() = LlmAvailability.AVAILABLE
        override suspend fun extract(canonicalText: String, hint: EventType?): LlmExtraction? {
            extractCalls++
            return LlmExtraction(
                EventType.SPEND, Rail.CARD, FundingSource.CREDIT_CARD,
                listOf(LlmField("amount", "640.50", "64050"), LlmField("card_last4", "4821", "4821")),
            )
        }
    }

    /** Accepts amount and card only when their raw text appears literally (a minimal D20 check for the test). */
    private val guard = ExtractionGuard { text, _, ext ->
        val amount = ext.fields.first { it.name == "amount" }
        val card = ext.fields.first { it.name == "card_last4" }
        if (amount.raw !in text) {
            GuardVerdict.Rejected("amount")
        } else if (card.raw !in text) {
            GuardVerdict.Rejected("card_last4")
        } else {
            GuardVerdict.Accepted(
                FieldExtraction(
                    null, null, ext.eventType, ext.rail, ext.fundingSource,
                    ParsedFields(amount = Paise(amount.value.toLong()), cardLast4 = card.value),
                ),
                emptyList(),
            )
        }
    }

    private class FakeBackend : TemplateBackend {
        val requests = mutableListOf<TemplateRequest>()
        override suspend fun requestTemplate(request: TemplateRequest): TemplateBackendResult {
            requests += request
            return TemplateBackendResult.Success(generatedTemplate())
        }
    }

    private val llm = FakeLlm()
    private val backend = FakeBackend()
    private val raws = MemoryRawSmsStore()
    private val templates = MemoryTemplateRepository(listOf(spendTemplate()))
    private val instruments = MemoryInstrumentStore()
    private val notifier = RecordingNotifier()
    private val consent = GatedConsent { _, _, _, _ -> ConsentDecision.ASK_LATER }
    private val engine = DefaultTemplateEngine()
    private val scrubber = RuleScrubber()

    private val scrubRules = TestPacks.pack().scrubRules

    private val core = DefaultParsePipeline(
        senderFilter = senderFilter(),
        templateEngine = engine,
        templateRepository = templates,
        detector = KeywordEventDetector(TestPacks.wording),
        llm = GatedLlm(llm),
        guard = guard,
        scrubber = scrubber,
        consent = consent,
        backend = backend,
        instrumentResolver = StoreInstrumentResolver(instruments, notifier),
        eventFactory = spendFactory,
        store = raws,
        clock = Clock.fixed(T0.plusSeconds(5), ZoneOffset.UTC), scrubRules = { scrubRules }, wording = { TestPacks.wording },
    )
    private val pipeline = CoreSmsPipeline(core)
    private val derivedStore = MemoryDerivedStore()
    private val derived = DerivedViewsRefresher(derivedStore, DefaultUpiDeduplicator(), DefaultBalanceTracker())
    private val ingestion = SmsIngestion(senderFilter(), pipeline, derived, consent) { id ->
        raws.raws[id]?.let { scrubber.scrub(engine.canonicalText(it.body)).scrubbedText }
    }

    @Test
    fun `a template match on arrival stores the raw sms with its parser version, creates the card and its event`() = runTest {
        val out = ingestion.onArrival(listOf(incoming(MATCHING_BODY))).outcomes
        val parsed = out.single() as ParseOutcome.Parsed
        assertEquals(ParsedBy.TEMPLATE, parsed.by)

        val raw = raws.raws.values.single()
        assertEquals(RawSmsIds.of(SENDER_KEY, T0, MATCHING_BODY), raw.id)
        assertEquals(ParseStatus.PARSED, raw.status)
        assertEquals("nwbank-cc-spend-v1", raw.templateId)
        assertEquals(11L, raw.parserVersion?.templateSet)

        val instrument = instruments.items.values.single()
        assertEquals(InstrumentKind.CREDIT_CARD, instrument.kind)
        assertEquals(listOf(instrument), notifier.seen)
        val spend = raws.events.getValue(raw.id).single() as Spend
        assertEquals(Paise(125000), spend.amount)
        assertEquals(instrument.id, spend.instrumentId)
        assertNotNull(templates.stored.getValue("nwbank-cc-spend-v1").state.lastMatchedAt)
    }

    @Test
    fun `a parse refused at the save announces no card, a later saved one does`() = runTest {
        val refusing = object : RawSmsStore by raws {
            override suspend fun saveParsed(sms: RawSms, events: List<Event>, at: Instant, readAs: RawSms) = false
        }
        val resolver = StoreInstrumentResolver(instruments, notifier)
        fun pipeline(store: RawSmsStore) = DefaultParsePipeline(
            senderFilter = senderFilter(), templateEngine = engine, templateRepository = templates, detector = KeywordEventDetector(TestPacks.wording),
            llm = null, guard = guard, scrubber = scrubber, consent = consent, backend = backend, instrumentResolver = resolver,
            eventFactory = spendFactory, store = store, clock = Clock.fixed(T0.plusSeconds(5), ZoneOffset.UTC), scrubRules = { scrubRules }, wording = { TestPacks.wording },
        )
        val mode = dev.thecodepapaya.cardmaxxing.core.ports.ParseMode.ON_ARRIVAL
        assertEquals(ParseOutcome.Ignored(IgnoreReason.ALREADY_STORED), pipeline(refusing).process(incoming(MATCHING_BODY), mode))
        assertTrue(notifier.seen.isEmpty())
        assertTrue("the card created for it is gone again", instruments.items.isEmpty())
        assertTrue(pipeline(raws).process(incoming(MATCHING_BODY), mode) is ParseOutcome.Parsed)
        assertEquals(instruments.items.values.toList(), notifier.seen)
    }

    @Test
    fun `unregistered senders and non-events are never stored`() = runTest {
        ingestion.onArrival(
            listOf(
                incoming(MATCHING_BODY, header = "AD-UNKNWN-S"),
                incoming("Your OTP for login is 482193. Do not share it.", header = SENDER_HEADER),
            ),
        )
        assertTrue(raws.raws.isEmpty())
        assertEquals(0, llm.extractCalls)
        assertTrue(backend.requests.isEmpty())
    }

    @Test
    fun `the same message seen twice is stored once`() = runTest {
        ingestion.onArrival(listOf(incoming(MATCHING_BODY)))
        val second = pipeline.process(incoming(MATCHING_BODY), dev.thecodepapaya.cardmaxxing.core.ports.ParseMode.BACKFILL)
        assertEquals(ParseOutcome.Ignored(IgnoreReason.ALREADY_STORED), second)
        assertEquals(1, raws.raws.size)
    }

    @Test
    fun `backfill defers the llm, then the charging batch runs it`() = runTest {
        val cursor = MemoryCursor()
        val backfill = InboxBackfill(FakeInbox(listOf(InboxMessage(1, incoming(UNMATCHED_BODY)))), senderFilter(), pipeline, cursor, derived, { ACCEPTED_KEYS }, { true })
        val stats = backfill.run()!!

        assertEquals(1, stats.queued)
        assertEquals(0, llm.extractCalls)
        assertTrue(backend.requests.isEmpty())
        val id = raws.raws.keys.single()
        assertEquals(ParseStatus.IN_REVIEW, raws.raws.getValue(id).status)
        assertEquals(ReviewReason.WAITING_FOR_PHONE_MODEL, raws.reviews.getValue(id).reason)

        val queries = MemoryBacklogQueries(
            raws = raws.raws.values.toMutableList(),
            reviews = raws.reviews.values.toMutableList(),
        )
        val report = SmsBacklogProcessor(pipeline, queries, null, derived).run(reparse = false, canReadInbox = false)

        assertEquals(1, report.parsed)
        assertEquals(1, llm.extractCalls)
        assertEquals(ParsedBy.ON_DEVICE_LLM, raws.raws.getValue(id).parsedBy)
        assertNotNull(raws.reviews.getValue(id).resolvedAt)
        assertTrue(backend.requests.isEmpty())
    }

    @Test
    fun `an approved upload sends only the scrubbed text and the template is tested on the original`() = runTest {
        // A phone without an on-device model: the backend is the only way to parse this format.
        val noLlmCore = DefaultParsePipeline(
            senderFilter = senderFilter(),
            templateEngine = engine,
            templateRepository = templates,
            detector = KeywordEventDetector(TestPacks.wording),
            llm = GatedLlm(null),
            guard = guard,
            scrubber = scrubber,
            consent = consent,
            backend = backend,
            instrumentResolver = StoreInstrumentResolver(instruments, notifier),
            eventFactory = spendFactory,
            store = raws,
            clock = Clock.fixed(T0.plusSeconds(5), ZoneOffset.UTC), scrubRules = { scrubRules }, wording = { TestPacks.wording },
        )
        val ing = SmsIngestion(senderFilter(), CoreSmsPipeline(noLlmCore), derived, consent) { id ->
            raws.raws[id]?.let { scrubber.scrub(engine.canonicalText(it.body)).scrubbedText }
        }

        val queued = ing.onArrival(listOf(incoming(UNMATCHED_BODY))).outcomes.single() as ParseOutcome.Queued
        assertEquals(ReviewReason.AWAITING_UPLOAD_CONSENT, queued.item.reason)
        assertTrue(backend.requests.isEmpty())

        val outcome = (ing.retryWithConsent(queued.rawSmsId, scrubber.scrub(engine.canonicalText(UNMATCHED_BODY)).scrubbedText) as ConsentRetry.Ran).outcome as ParseOutcome.Parsed
        assertEquals(ParsedBy.BACKEND_TEMPLATE, outcome.by)

        val sent = backend.requests.single()
        assertEquals(SENDER_KEY, sent.senderKey)
        assertFalse("no long digit run may leave the phone", Regex("[0-9]{4,}").containsMatchIn(sent.scrubbedText))
        assertFalse(sent.scrubbedText.contains("4821"))
        // Exactly what the user previewed: the scrubber's output for the canonical text (merchant scrubbing is the
        // scrubber's own concern, D41 and the preview of D42).
        assertEquals(scrubber.scrub(engine.canonicalText(UNMATCHED_BODY)).scrubbedText, sent.scrubbedText)
        assertNotNull(templates.stored["gen-nwbank-debit-1"])
        assertNull(raws.reviews.getValue(queued.rawSmsId).let { if (it.resolvedAt == null) it else null })
    }

    /** Gemini Nano as the phone has it, over a scripted ML Kit client, and the sms package around it. */
    private inner class Phone {
        var status = ModelStatus.DOWNLOADABLE
        var stuck = false
        var statusCalls = 0
        var prompts = 0
        val gated = GatedLlm(
            GeminiNanoLlm(object : PromptModel {
                override suspend fun status(): ModelStatus = status.also { statusCalls++ }
                override suspend fun generate(systemInstruction: String, prompt: String, maxOutputTokens: Int): String {
                    prompts++
                    if (stuck) awaitCancellation()
                    return """{"event_type":"spend","rail":"card","funding_source":"credit_card","fields":[
                        {"name":"amount","raw":"640.50","value":"64050"},{"name":"card_last4","raw":"4821","value":"4821"}]}"""
                }
            }),
        )
        val pipeline = CoreSmsPipeline(
            DefaultParsePipeline(
                senderFilter = senderFilter(), templateEngine = engine, templateRepository = templates, detector = KeywordEventDetector(TestPacks.wording),
                llm = gated, guard = guard, scrubber = scrubber, consent = consent, backend = backend,
                instrumentResolver = StoreInstrumentResolver(instruments, notifier), eventFactory = spendFactory, store = raws,
                clock = Clock.fixed(T0.plusSeconds(5), ZoneOffset.UTC), scrubRules = { scrubRules }, wording = { TestPacks.wording },
            ),
        )
        val ingestion = SmsIngestion(senderFilter(), pipeline, derived, consent) { id ->
            raws.raws[id]?.let { scrubber.scrub(engine.canonicalText(it.body)).scrubbedText }
        }

        suspend fun import(vararg bodies: String) {
            val inbox = FakeInbox(bodies.mapIndexed { i, b -> InboxMessage(i + 1L, incoming(b)) })
            InboxBackfill(inbox, senderFilter(), pipeline, MemoryCursor(), derived, { ACCEPTED_KEYS }, { true }, modelAtStart = gated::atStart).run()
        }

        suspend fun batch(): BacklogReport {
            val queries = MemoryBacklogQueries(raws.raws.values.toMutableList(), raws.reviews.values.toMutableList())
            return SmsBacklogProcessor(pipeline, queries, null, derived, modelAtStart = gated::atStart).run(reparse = false, canReadInbox = false)
        }

        suspend fun send(id: dev.thecodepapaya.cardmaxxing.core.model.RawSmsId) =
            ingestion.retryWithConsent(id, scrubber.scrub(engine.canonicalText(UNMATCHED_BODY)).scrubbedText)
    }

    private fun onlyReview() = raws.reviews.values.single()

    @Test
    fun `history imported while the model downloads is read by the first batch after it is ready`() = runTest {
        val phone = Phone()
        phone.import(UNMATCHED_BODY)
        repeat(4) {
            assertEquals(0, phone.batch().parsed)
            assertEquals(ReviewReason.WAITING_FOR_PHONE_MODEL to 0, onlyReview().reason to onlyReview().attempts)
        }
        assertEquals(0, phone.prompts)

        phone.status = ModelStatus.AVAILABLE
        assertEquals(1, phone.batch().parsed)
        assertEquals(ParsedBy.ON_DEVICE_LLM, raws.raws.values.single().parsedBy)
        assertTrue(backend.requests.isEmpty())
    }

    @Test
    fun `send on a message the model has not tried uploads nothing`() = runTest {
        val phone = Phone()
        val arrival = phone.ingestion.onArrival(listOf(incoming(UNMATCHED_BODY)))
        assertTrue("a batch follows", arrival.needsBatch)
        val id = (arrival.outcomes.single() as ParseOutcome.Queued).rawSmsId
        phone.send(id)
        phone.status = ModelStatus.AVAILABLE
        phone.stuck = true
        phone.send(id)
        assertEquals(ReviewReason.WAITING_FOR_PHONE_MODEL, onlyReview().reason)
        assertTrue(backend.requests.isEmpty())
    }

    @Test
    fun `a phone without a model asks right away, in the import too, and its batches cost no attempts`() = runTest {
        val phone = Phone().apply { status = ModelStatus.UNAVAILABLE }
        phone.import(UNMATCHED_BODY)
        assertEquals(ReviewReason.AWAITING_UPLOAD_CONSENT, onlyReview().reason)
        val attempts = onlyReview().attempts
        repeat(4) { phone.batch() }
        assertEquals(attempts, onlyReview().attempts)

        raws.raws.clear()
        raws.reviews.clear()
        val arrival = phone.ingestion.onArrival(listOf(incoming(UNMATCHED_BODY)))
        assertEquals(ReviewReason.AWAITING_UPLOAD_CONSENT, onlyReview().reason)
        assertFalse(arrival.needsBatch)
        phone.send(onlyReview().rawSmsId)
        assertEquals(1, backend.requests.size)
    }

    @Test
    fun `a model that never answers holds the choice back for three batches only`() = runTest {
        val phone = Phone().apply { status = ModelStatus.AVAILABLE; stuck = true }
        phone.import(UNMATCHED_BODY)
        val reasons = (1..3).map { phone.batch(); onlyReview().reason }
        assertEquals(
            listOf(ReviewReason.WAITING_FOR_PHONE_MODEL, ReviewReason.WAITING_FOR_PHONE_MODEL, ReviewReason.AWAITING_UPLOAD_CONSENT),
            reasons,
        )
        phone.send(onlyReview().rawSmsId)
        assertEquals("now the user may send it", 1, backend.requests.size)
    }

    @Test
    fun `an import and a batch over many messages ask for the model's status once each`() = runTest {
        val phone = Phone()
        phone.import(UNMATCHED_BODY, UNMATCHED_BODY.replace("640.50", "641.50"), UNMATCHED_BODY.replace("640.50", "642.50"))
        assertEquals(3, raws.reviews.size)
        assertEquals(1, phone.statusCalls)
        phone.batch()
        assertEquals(2, phone.statusCalls)
    }
}
