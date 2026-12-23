package dev.thecodepapaya.cardmaxxing.it

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.ListenableWorker
import androidx.work.testing.TestListenableWorkerBuilder
import dev.thecodepapaya.cardmaxxing.llm.MlKitPromptModel
import dev.thecodepapaya.cardmaxxing.llm.ModelDownloadWorker
import dev.thecodepapaya.cardmaxxing.core.model.EventType
import dev.thecodepapaya.cardmaxxing.core.model.ParseStatus
import dev.thecodepapaya.cardmaxxing.core.model.ReviewReason
import dev.thecodepapaya.cardmaxxing.core.ports.IncomingSms
import dev.thecodepapaya.cardmaxxing.core.ports.LlmAvailability
import dev.thecodepapaya.cardmaxxing.core.ports.ParseOutcome
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Test 6: the emulator has no AICore / Gemini Nano. The real ML Kit adapter must report the model as unavailable
 * without throwing, and an unmatched message must fall through the on-device stage to the next one (upload consent)
 * instead of crashing or being reported as rejected by the LLM guard.
 */
@RunWith(AndroidJUnit4::class)
class T6OnDeviceLlmTest {

    @Before
    fun setUp() = It.blocking {
        It.initTestWorkManager()
        It.ensureCatalog()
        It.ensureBaseTemplate()
    }

    @Test
    fun geminiNanoIsReportedUnavailableAndThePipelineFallsThrough() = It.blocking {
        // The ML Kit client itself: constructing it and asking for its status must not crash the app.
        val direct = runCatching { MlKitPromptModel().status() }
        android.util.Log.i(It.TAG, "MlKitPromptModel.status() on the emulator: $direct")

        val llm = It.container.geminiNano
        assertEquals(LlmAvailability.UNAVAILABLE, llm.availability())
        assertNull(llm.extract("Spent INR 10.00 on NWB Credit Card XX4821 at SYNTH on 21-12-2026.", EventType.SPEND))
        assertEquals(LlmAvailability.UNAVAILABLE, llm.downloadModelIfNeeded())
        // The model download worker ends cleanly instead of retrying forever.
        val result = TestListenableWorkerBuilder<ModelDownloadWorker>(It.app).build().doWork()
        assertTrue("model download worker: $result", result is ListenableWorker.Result.Success)

        // ON_ARRIVAL runs the on-device stage (not deferred); it must fall through to the consent stage.
        val run = It.token()
        val body = "Paid INR 75.00 using NWB Credit Card XX4821 to SYNTH STALL $run today. Ref unavailable."
        val outcome = It.container.sms!!.onArrival(listOf(IncomingSms(It.CARD_SENDER_HEADER, body, Instant.now())))
        assertEquals(0, outcome.failed)
        val queued = outcome.outcomes.single()
        assertTrue("expected Queued, got $queued", queued is ParseOutcome.Queued)
        assertEquals(ReviewReason.AWAITING_UPLOAD_CONSENT, (queued as ParseOutcome.Queued).item.reason)
        assertEquals(ParseStatus.IN_REVIEW, It.container.data.rawSms.get(queued.rawSmsId)?.status)
    }
}
