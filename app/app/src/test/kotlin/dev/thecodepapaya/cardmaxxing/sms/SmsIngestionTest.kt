package dev.thecodepapaya.cardmaxxing.sms

import dev.thecodepapaya.cardmaxxing.core.domain.DefaultBalanceTracker
import dev.thecodepapaya.cardmaxxing.core.domain.DefaultUpiDeduplicator
import dev.thecodepapaya.cardmaxxing.core.model.RawSmsId
import dev.thecodepapaya.cardmaxxing.core.model.ReviewReason
import dev.thecodepapaya.cardmaxxing.core.parsing.pipeline.RawSmsIds
import dev.thecodepapaya.cardmaxxing.core.ports.ConsentDecision
import dev.thecodepapaya.cardmaxxing.core.ports.IgnoreReason
import dev.thecodepapaya.cardmaxxing.core.ports.IncomingSms
import dev.thecodepapaya.cardmaxxing.core.ports.LlmAvailability
import dev.thecodepapaya.cardmaxxing.core.ports.ParseMode
import dev.thecodepapaya.cardmaxxing.core.ports.ParseOutcome
import dev.thecodepapaya.cardmaxxing.core.ports.ScrubResult
import dev.thecodepapaya.cardmaxxing.llm.GeminiNanoLlm
import dev.thecodepapaya.cardmaxxing.llm.ModelStatus
import dev.thecodepapaya.cardmaxxing.llm.PromptModel
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SmsIngestionTest {
    private val derivedStore = MemoryDerivedStore()
    private val derived = DerivedViewsRefresher(derivedStore, DefaultUpiDeduplicator(), DefaultBalanceTracker())
    private val consent = GatedConsent { _, _, _, _ -> ConsentDecision.ASK_LATER }
    private val pipeline = FakePipeline { sms, _ ->
        if (sms.body == "boom") error("parser crashed") else FakePipeline.parsed(RawSmsId(sms.body))
    }
    private val previews = mapOf(RawSmsId("q1") to "Rs {AMT} debited from Newbank Card ending {CARD4}")
    private val ingestion = SmsIngestion(senderFilter(), pipeline, derived, consent) { previews[it] }

    @Test
    fun `unregistered and promotional senders never reach the pipeline`() = runTest {
        val out = ingestion.onArrival(
            listOf(
                incoming("hello", header = "+919000000001"),
                incoming("Big sale today", header = "VM-NWBOFR-P"),
                incoming(MATCHING_BODY),
            ),
        ).outcomes
        assertEquals(listOf(MATCHING_BODY), pipeline.processed.map { it.first.body })
        assertTrue(pipeline.processed.all { it.second == ParseMode.ON_ARRIVAL && !it.third })
        assertEquals(ParseOutcome.Ignored(IgnoreReason.UNREGISTERED_SENDER), out[0])
        assertTrue(out[2] is ParseOutcome.Parsed)
        assertEquals(1, derivedStore.refreshes)
    }

    @Test
    fun `a failing message does not stop the others`() = runTest {
        val out = ingestion.onArrival(listOf(incoming("boom"), incoming(MATCHING_BODY)))
        assertEquals(1, out.outcomes.size)
        assertEquals(1, out.failed)
        assertEquals(2, pipeline.processed.size)
    }

    @Test
    fun `no failure is reported when every message went through`() = runTest {
        val out = ingestion.onArrival(listOf(incoming(MATCHING_BODY)))
        assertEquals(0, out.failed)
        assertFalse(out.needsBatch)
    }

    @Test
    fun `a message is marked in flight while it is processed and released afterwards`() = runTest {
        val inFlight = InFlightIds()
        val id = RawSmsIds.of(SENDER_KEY, T0, MATCHING_BODY)
        val seen = mutableListOf<Boolean>()
        pipeline.onProcess = { _, _ ->
            seen += id in inFlight
            FakePipeline.parsed(id)
        }
        SmsIngestion(senderFilter(), pipeline, derived, consent, inFlight) { null }.onArrival(listOf(incoming(MATCHING_BODY)))
        assertEquals(listOf(true), seen)
        assertFalse(id in inFlight)
    }

    @Test
    fun `ignored outcomes do not refresh derived views`() = runTest {
        ingestion.onArrival(listOf(incoming("hello", header = "+919000000001")))
        assertEquals(0, derivedStore.refreshes)
    }

    @Test
    fun `retry with consent allows exactly the previewed text during the retry only`() = runTest {
        val seen = mutableListOf<ConsentDecision>()
        pipeline.onRetry = { id, _ ->
            seen += consent.decide(RawSmsId("q1"), ScrubResult(previews.getValue(id), emptyList()), SENDER_KEY, ParseMode.ON_ARRIVAL)
            FakePipeline.parsed(id)
        }
        val outcome = ingestion.retryWithConsent(RawSmsId("q1"), previews.getValue(RawSmsId("q1")))
        assertTrue((outcome as ConsentRetry.Ran).outcome is ParseOutcome.Parsed)
        assertEquals(listOf(ConsentDecision.ALLOW), seen)
        assertEquals(listOf(RawSmsId("q1") to ParseMode.ON_ARRIVAL), pipeline.retried)
        // The approval was consumed or revoked: a later decision falls back to the user's setting.
        assertEquals(
            ConsentDecision.ASK_LATER,
            consent.decide(RawSmsId("q1"), ScrubResult(previews.getValue(RawSmsId("q1")), emptyList()), SENDER_KEY, ParseMode.ON_ARRIVAL),
        )
    }

    @Test
    fun `retry with consent of an unknown message does nothing`() = runTest {
        assertEquals(ConsentRetry.Ran(null), ingestion.retryWithConsent(RawSmsId("missing"), "x"))
        assertTrue(pipeline.retried.isEmpty())
    }

    @Test
    fun `a message being worked on is not retried, and the other run keeps it`() = runTest {
        val q1 = RawSmsId("q1")
        val inFlight = InFlightIds().apply { tryAcquire(q1) }
        val ing = SmsIngestion(senderFilter(), pipeline, derived, consent, inFlight) { previews[it] }
        assertEquals(ConsentRetry.Busy, ing.retryWithConsent(q1, previews.getValue(q1)))
        assertTrue(pipeline.retried.isEmpty())
        assertTrue(q1 in inFlight)
        inFlight.release(q1)
        assertTrue(ing.retryWithConsent(q1, previews.getValue(q1)) is ConsentRetry.Ran)
        assertFalse(q1 in inFlight)
    }

    @Test
    fun `a text other than the one previewed is refused before the pipeline runs`() = runTest {
        val q1 = RawSmsId("q1")
        assertEquals(ConsentRetry.Changed, ingestion.retryWithConsent(q1, previews.getValue(q1) + " "))
        assertTrue(pipeline.retried.isEmpty())
        assertEquals(ConsentDecision.ASK_LATER, consent.decide(q1, ScrubResult(previews.getValue(q1), emptyList()), SENDER_KEY, ParseMode.ON_ARRIVAL))
    }

    @Test
    fun `a text that changes on its way to the backend is refused and reported as changed`() = runTest {
        val decisions = mutableListOf<ConsentDecision>()
        pipeline.onRetry = { id, _ ->
            decisions += consent.decide(id, ScrubResult("something else", emptyList()), SENDER_KEY, ParseMode.ON_ARRIVAL)
            ParseOutcome.Queued(id, reviewItem(id.value, ReviewReason.AWAITING_UPLOAD_CONSENT))
        }
        val q1 = RawSmsId("q1")
        assertEquals(ConsentRetry.Changed, ingestion.retryWithConsent(q1, previews.getValue(q1)))
        assertEquals(listOf(ConsentDecision.ASK_LATER), decisions)
    }

    @Test
    fun `an arrival already being processed is not run a second time`() = runTest {
        val inFlight = InFlightIds().apply { tryAcquire(RawSmsIds.of(SENDER_KEY, T0, MATCHING_BODY)) }
        val out = SmsIngestion(senderFilter(), pipeline, derived, consent, inFlight) { null }.onArrival(listOf(incoming(MATCHING_BODY)))
        assertEquals(listOf(ParseOutcome.Ignored(IgnoreReason.ALREADY_STORED)), out.outcomes)
        // The other run may fail before it stores the message, so the receiver must follow up with a batch.
        assertEquals(1 to 0, out.busy to out.failed)
        assertTrue(out.needsBatch)
        assertTrue(pipeline.processed.isEmpty())
    }

    @Test
    fun `a message queued without the model having tried it asks for a batch, one it tried does not`() = runTest {
        val model = object : PromptModel {
            var state: suspend () -> ModelStatus = { ModelStatus.AVAILABLE }
            var answer: suspend () -> String? = { null }
            override suspend fun status() = state()
            override suspend fun generate(systemInstruction: String, prompt: String, maxOutputTokens: Int) = answer()
        }
        val llm = GatedLlm(GeminiNanoLlm(model))
        val asking = object : SmsPipeline by pipeline {
            override suspend fun process(sms: IncomingSms, mode: ParseMode): ParseOutcome {
                if (llm.availability() == LlmAvailability.AVAILABLE) llm.extract(sms.body, null)
                val id = RawSmsId("q")
                return if (sms.body == MATCHING_BODY) FakePipeline.parsed(id) else ParseOutcome.Queued(id, reviewItem("q", ReviewReason.AWAITING_UPLOAD_CONSENT))
            }
        }
        val ing = SmsIngestion(senderFilter(), asking, derived, consent) { null }
        suspend fun needsBatch(body: String = UNMATCHED_BODY) = ing.onArrival(listOf(incoming(body))).needsBatch

        assertFalse("ran and found nothing", needsBatch())
        model.answer = { awaitCancellation() }
        assertTrue("no answer in time", needsBatch())
        model.answer = { error("inference failed") }
        assertTrue("failed", needsBatch())
        model.state = { awaitCancellation() }
        assertTrue("no status in time", needsBatch())
        assertFalse("parsed anyway", needsBatch(MATCHING_BODY))
        model.state = { ModelStatus.DOWNLOADING }
        assertTrue("not downloaded yet", needsBatch())
    }
}
