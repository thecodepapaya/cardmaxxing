package dev.thecodepapaya.cardmaxxing.sms

import dev.thecodepapaya.cardmaxxing.core.model.RawSmsId
import dev.thecodepapaya.cardmaxxing.core.ports.ConsentDecision
import dev.thecodepapaya.cardmaxxing.core.ports.ParseMode
import dev.thecodepapaya.cardmaxxing.core.ports.ScrubResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * A review-screen approval allows one upload of exactly that scrubbed text. The approval set is shared between the
 * live receiver, the backlog worker and the review screen, so it must hold under real parallelism.
 */
class GatedConsentConcurrencyTest {

    private fun preview(text: String) = ScrubResult(text, emptyList())

    @Test
    fun oneApprovalAllowsExactlyOneOfManyParallelDecisions() = runBlocking {
        repeat(50) { round ->
            val gated = GatedConsent { _, _, _, _ -> ConsentDecision.DENY }
            val text = "Rs.{AMT} at {MERCHANT} #$round"
            gated.approve(M1, text)
            val decisions = withContext(Dispatchers.Default) {
                List(64) { async { gated.decide(M1, preview(text), SENDER_KEY, ParseMode.ON_ARRIVAL) } }.awaitAll()
            }
            assertEquals("round $round", 1, decisions.count { it == ConsentDecision.ALLOW })
            assertEquals(63, decisions.count { it == ConsentDecision.DENY })
        }
    }

    @Test
    fun parallelApprovalsOfDifferentTextsAreEachUsedOnce() = runBlocking {
        val gated = GatedConsent { _, _, _, _ -> ConsentDecision.ASK_LATER }
        val texts = List(200) { "Rs.{AMT} on card XX{CARD4} item $it" }
        withContext(Dispatchers.Default) { texts.map { async { gated.approve(RawSmsId(it), it) } }.awaitAll() }
        val first = withContext(Dispatchers.Default) {
            texts.map { async { gated.decide(RawSmsId(it), preview(it), SENDER_KEY, ParseMode.BACKFILL) } }.awaitAll()
        }
        assertEquals(List(200) { ConsentDecision.ALLOW }, first)
        val second = texts.map { gated.decide(RawSmsId(it), preview(it), SENDER_KEY, ParseMode.BACKFILL) }
        assertEquals(List(200) { ConsentDecision.ASK_LATER }, second)
    }

    @Test
    fun reparseNeverConsumesOrUsesAnApproval() = runBlocking {
        val gated = GatedConsent { _, _, _, _ -> ConsentDecision.DENY }
        gated.approve(M1, "t {AMT}")
        val reparse = withContext(Dispatchers.Default) {
            List(32) { async { gated.decide(M1, preview("t {AMT}"), SENDER_KEY, ParseMode.REPARSE) } }.awaitAll()
        }
        assertEquals(List(32) { ConsentDecision.DENY }, reparse)
        // Still there for the real retry.
        assertEquals(ConsentDecision.ALLOW, gated.decide(M1, preview("t {AMT}"), SENDER_KEY, ParseMode.ON_ARRIVAL))
    }

    private companion object {
        val M1 = RawSmsId("m1")
    }
}
