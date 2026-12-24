package dev.thecodepapaya.cardmaxxing.sms

import dev.thecodepapaya.cardmaxxing.core.model.EventType
import dev.thecodepapaya.cardmaxxing.core.model.FundingSource
import dev.thecodepapaya.cardmaxxing.core.model.RawSmsId
import dev.thecodepapaya.cardmaxxing.core.ports.ConsentDecision
import dev.thecodepapaya.cardmaxxing.core.ports.LlmAvailability
import dev.thecodepapaya.cardmaxxing.core.ports.LlmExtraction
import dev.thecodepapaya.cardmaxxing.core.ports.ModelRun
import dev.thecodepapaya.cardmaxxing.core.ports.OnDeviceLlm
import dev.thecodepapaya.cardmaxxing.core.ports.ParseMode
import dev.thecodepapaya.cardmaxxing.core.ports.ScrubResult
import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SlowStageGateTest {
    private class CountingLlm : OnDeviceLlm {
        var extracts = 0
        override suspend fun availability() = LlmAvailability.AVAILABLE
        override suspend fun extract(canonicalText: String, hint: EventType?): LlmExtraction? {
            extracts++
            return LlmExtraction(EventType.SPEND, null, FundingSource.CREDIT_CARD, emptyList())
        }
    }

    private fun preview(text: String) = ScrubResult(text, emptyList())

    @Test
    fun `llm is unavailable while slow stages are deferred`() = runTest {
        val inner = CountingLlm()
        val gated = GatedLlm(inner)
        withContext(DeferSlowStages) {
            assertTrue(slowStagesDeferred())
            assertEquals(LlmAvailability.UNAVAILABLE, gated.availability())
            assertNull(gated.extract("x", null))
        }
        assertFalse(slowStagesDeferred())
        assertEquals(LlmAvailability.AVAILABLE, gated.availability())
        gated.extract("x", null)
        assertEquals(1, inner.extracts)
    }

    @Test
    fun `a deferred message counts as not tried, unless the phone has no model`() = runTest {
        suspend fun missed(llm: GatedLlm, start: ModelAtStart?): Boolean {
            val run = ModelRun()
            withContext(DeferSlowStages + run + (start ?: EmptyCoroutineContext)) { llm.availability() }
            return run.missed
        }
        val phone = GatedLlm(CountingLlm())
        assertTrue(missed(phone, null))
        assertTrue(missed(phone, phone.atStart()))
        assertTrue("no status in time", missed(phone, ModelAtStart(LlmAvailability.UNAVAILABLE, missed = true)))
        assertFalse(missed(phone, ModelAtStart(LlmAvailability.UNAVAILABLE, missed = false)))
        assertFalse(missed(GatedLlm(null), GatedLlm(null).atStart()))
    }

    @Test
    fun `no model means unavailable`() = runTest {
        assertEquals(LlmAvailability.UNAVAILABLE, GatedLlm(null).availability())
    }

    @Test
    fun `consent delegates normally and asks later while deferred`() = runTest {
        val gated = GatedConsent { _, _, _, _ -> ConsentDecision.ALLOW }
        assertEquals(ConsentDecision.ALLOW, gated.decide(M1, preview("a"), SENDER_KEY, ParseMode.BACKFILL))
        withContext(DeferSlowStages) {
            assertEquals(ConsentDecision.ASK_LATER, gated.decide(M1, preview("a"), SENDER_KEY, ParseMode.BACKFILL))
        }
    }

    @Test
    fun `an approval allows exactly that text, once, and never in reparse`() = runTest {
        val gated = GatedConsent { _, _, _, _ -> ConsentDecision.DENY }
        gated.approve(M1, "Rs {AMT} at {MERCHANT}")
        // Whatever the user's setting says, the approved message may send nothing but the approved text.
        assertEquals(ConsentDecision.ASK_LATER, gated.decide(M1, preview("other text"), SENDER_KEY, ParseMode.ON_ARRIVAL))
        assertEquals(ConsentDecision.DENY, gated.decide(M1, preview("Rs {AMT} at {MERCHANT}"), SENDER_KEY, ParseMode.REPARSE))
        assertEquals(ConsentDecision.ALLOW, gated.decide(M1, preview("Rs {AMT} at {MERCHANT}"), SENDER_KEY, ParseMode.ON_ARRIVAL))
        assertEquals(ConsentDecision.DENY, gated.decide(M1, preview("Rs {AMT} at {MERCHANT}"), SENDER_KEY, ParseMode.ON_ARRIVAL))
    }

    @Test
    fun `a revoked approval no longer applies`() = runTest {
        val gated = GatedConsent { _, _, _, _ -> ConsentDecision.ASK_LATER }
        gated.approve(M1, "t")
        gated.revoke(M1)
        assertEquals(ConsentDecision.ASK_LATER, gated.decide(M1, preview("t"), SENDER_KEY, ParseMode.ON_ARRIVAL))
    }

    @Test
    fun `an approval never covers another message with the same scrubbed text`() = runTest {
        val gated = GatedConsent { _, _, _, _ -> ConsentDecision.ASK_LATER }
        gated.approve(M1, "t {AMT}")
        assertEquals(ConsentDecision.ASK_LATER, gated.decide(RawSmsId("m2"), preview("t {AMT}"), SENDER_KEY, ParseMode.ON_ARRIVAL))
        assertEquals(ConsentDecision.ALLOW, gated.decide(M1, preview("t {AMT}"), SENDER_KEY, ParseMode.ON_ARRIVAL))
    }

    @Test
    fun `a different text is refused even where uploads are otherwise allowed`() = runTest {
        val gated = GatedConsent { _, _, _, _ -> ConsentDecision.ALLOW }
        gated.approve(M1, "t {AMT}")
        assertEquals(ConsentDecision.ASK_LATER, gated.decide(M1, preview("t {AMT} "), SENDER_KEY, ParseMode.ON_ARRIVAL))
    }

    private companion object {
        val M1 = RawSmsId("m1")
    }
}
