package app.cccompare.android.sms

import app.cccompare.core.domain.DefaultBalanceTracker
import app.cccompare.core.domain.DefaultUpiDeduplicator
import app.cccompare.core.model.RawSmsId
import app.cccompare.core.ports.ConsentDecision
import app.cccompare.core.ports.IgnoreReason
import app.cccompare.core.ports.ParseMode
import app.cccompare.core.ports.ParseOutcome
import app.cccompare.core.ports.ScrubResult
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SmsIngestionTest {
    private val derivedStore = MemoryDerivedStore()
    private val derived = DerivedViewsRefresher(derivedStore, DefaultUpiDeduplicator(), DefaultBalanceTracker())
    private val consent = GatedConsent { _, _, _ -> ConsentDecision.ASK_LATER }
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
        )
        assertEquals(listOf(MATCHING_BODY), pipeline.processed.map { it.first.body })
        assertTrue(pipeline.processed.all { it.second == ParseMode.ON_ARRIVAL && !it.third })
        assertEquals(ParseOutcome.Ignored(IgnoreReason.UNREGISTERED_SENDER), out[0])
        assertTrue(out[2] is ParseOutcome.Parsed)
        assertEquals(1, derivedStore.refreshes)
    }

    @Test
    fun `a failing message does not stop the others`() = runTest {
        val out = ingestion.onArrival(listOf(incoming("boom"), incoming(MATCHING_BODY)))
        assertEquals(1, out.size)
        assertEquals(2, pipeline.processed.size)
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
            seen += consent.decide(ScrubResult(previews.getValue(id), emptyList()), SENDER_KEY, ParseMode.ON_ARRIVAL)
            FakePipeline.parsed(id)
        }
        val outcome = ingestion.retryWithConsent(RawSmsId("q1"))
        assertTrue(outcome is ParseOutcome.Parsed)
        assertEquals(listOf(ConsentDecision.ALLOW), seen)
        assertEquals(listOf(RawSmsId("q1") to ParseMode.ON_ARRIVAL), pipeline.retried)
        // The approval was consumed or revoked: a later decision falls back to the user's setting.
        assertEquals(
            ConsentDecision.ASK_LATER,
            consent.decide(ScrubResult(previews.getValue(RawSmsId("q1")), emptyList()), SENDER_KEY, ParseMode.ON_ARRIVAL),
        )
    }

    @Test
    fun `retry with consent of an unknown message does nothing`() = runTest {
        assertNull(ingestion.retryWithConsent(RawSmsId("missing")))
        assertTrue(pipeline.retried.isEmpty())
    }
}
