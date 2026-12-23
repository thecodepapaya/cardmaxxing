package app.cccompare.android.sms

import app.cccompare.core.domain.DefaultBalanceTracker
import app.cccompare.core.domain.DefaultUpiDeduplicator
import app.cccompare.core.model.ParseStatus
import app.cccompare.core.model.ParsedBy
import app.cccompare.core.model.ReviewReason
import app.cccompare.core.model.template.SmsTemplate
import app.cccompare.core.parsing.detect.KeywordEventDetector
import app.cccompare.core.parsing.pipeline.DefaultParsePipeline
import app.cccompare.core.parsing.scrub.RuleScrubber
import app.cccompare.core.parsing.template.DefaultTemplateEngine
import app.cccompare.core.ports.ConsentDecision
import app.cccompare.core.ports.ExtractionGuard
import app.cccompare.core.ports.GuardVerdict
import app.cccompare.core.ports.ParseOutcome
import app.cccompare.core.ports.TemplateBackend
import app.cccompare.core.ports.TemplateBackendResult
import app.cccompare.core.ports.TemplateRequest
import app.cccompare.core.ports.TemplateSync
import java.time.Clock
import java.time.ZoneOffset
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * D54 on the direct path: a template the backend returns for one approved message is re-run over the other stored
 * messages waiting in review, exactly as templates from the daily sync are. Synthetic messages only.
 */
class DirectTemplateReparseTest {
    private class FakeBackend : TemplateBackend {
        val requests = mutableListOf<TemplateRequest>()
        override suspend fun requestTemplate(request: TemplateRequest): TemplateBackendResult {
            requests += request
            return TemplateBackendResult.Success(generatedTemplate())
        }
        override suspend fun fetchTemplates(sinceVersion: Long) = TemplateSync(0, emptyList())
    }

    private val backend = FakeBackend()
    private val raws = MemoryRawSmsStore()
    private val templates = MemoryTemplateRepository(listOf(spendTemplate()))
    private val consent = GatedConsent { _, _, _ -> ConsentDecision.ASK_LATER }
    private val engine = DefaultTemplateEngine()
    private val scrubber = RuleScrubber()
    private val derived = DerivedViewsRefresher(MemoryDerivedStore(), DefaultUpiDeduplicator(), DefaultBalanceTracker())

    /** What the app wiring's hook (SmsWork.enqueueReparse) is asked to do: here, recorded and then run by hand. */
    private val reparseRequests = mutableListOf<String>()

    private val pipeline = CoreSmsPipeline(
        DefaultParsePipeline(
            senderFilter = senderFilter(),
            templateEngine = engine,
            templateRepository = DirectTemplateReparseTrigger(templates) { reparseRequests += it.id },
            detector = KeywordEventDetector(),
            llm = GatedLlm(null), // no on-device model: only the backend can parse this format
            guard = ExtractionGuard { _, _, _ -> GuardVerdict.Rejected("unused") },
            scrubber = scrubber,
            consent = consent,
            backend = backend,
            instrumentResolver = StoreInstrumentResolver(MemoryInstrumentStore(), RecordingNotifier()),
            eventFactory = spendFactory,
            store = raws,
            clock = Clock.fixed(T0.plusSeconds(5), ZoneOffset.UTC),
        ),
    )
    private val ingestion = SmsIngestion(senderFilter(), pipeline, derived, consent) { id ->
        raws.raws[id]?.let { scrubber.scrub(engine.canonicalText(it.body)).scrubbedText }
    }

    private val second = "Rs 1,999.00 debited from Newbank Card ending 4821 for CORNER MART ref 600198765432"

    @Test
    fun aTemplateReturnedForOneApprovedMessageIsReRunOverTheOtherWaitingMessages() = runTest {
        val first = ingestion.onArrival(listOf(incoming(UNMATCHED_BODY))).outcomes.single() as ParseOutcome.Queued
        val other = ingestion.onArrival(listOf(incoming(second, at = T0.plusSeconds(60)))).outcomes.single() as ParseOutcome.Queued
        assertEquals(ReviewReason.AWAITING_UPLOAD_CONSENT, other.item.reason)
        assertTrue(reparseRequests.isEmpty())

        // The user approves the first message's preview; the backend writes a template and it passes the local test.
        val approved = ingestion.retryWithConsent(first.rawSmsId) as ParseOutcome.Parsed
        assertEquals(ParsedBy.BACKEND_TEMPLATE, approved.by)
        assertEquals(listOf(generatedTemplate().id), reparseRequests)

        // The re-parse it triggers (SmsBatchWorker with reparse = true) parses the other message with that template,
        // on the phone, without sending anything more.
        val queries = MemoryBacklogQueries(raws = raws.raws.values.toMutableList(), reviews = raws.reviews.values.toMutableList())
        val report = SmsBacklogProcessor(pipeline, queries, null, derived).run(reparse = true, canReadInbox = false)

        assertEquals(1, report.parsed)
        val reparsed = raws.raws.getValue(other.rawSmsId)
        assertEquals(ParseStatus.PARSED, reparsed.status)
        assertEquals(generatedTemplate().id, reparsed.templateId)
        assertEquals(1, backend.requests.size)
    }

    @Test
    fun aKnownTemplateOrAFailedHookDoesNotTriggerOrBreakAnything() = runTest {
        // Parsing with an already stored template stores nothing directly, so nothing is re-parsed.
        ingestion.onArrival(listOf(incoming(MATCHING_BODY)))
        assertTrue(reparseRequests.isEmpty())

        // A hook that throws leaves the stored template and the parsed message in place.
        val failing = DirectTemplateReparseTrigger(templates) { error("WorkManager unavailable") }
        val t: SmsTemplate = generatedTemplate()
        failing.saveDirect(t, app.cccompare.core.model.TemplateLocalState(t.id, T0, T0))
        assertEquals(t, templates.stored.getValue(t.id).template)
    }
}
