package dev.thecodepapaya.cardmaxxing.llm

import dev.thecodepapaya.cardmaxxing.core.model.EventType
import dev.thecodepapaya.cardmaxxing.core.model.FundingSource
import dev.thecodepapaya.cardmaxxing.core.model.Rail
import dev.thecodepapaya.cardmaxxing.core.ports.LlmAvailability
import dev.thecodepapaya.cardmaxxing.core.ports.LlmField
import dev.thecodepapaya.cardmaxxing.core.ports.ModelRun
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class GeminiNanoLlmTest {

    /** Synthetic SMS; every digit and name is invented. */
    private val sms = "Rs.1,234.50 spent on card XX4821 at ACME STORE on 21-Dec-26. Avl Lmt Rs.98,765.00"

    private class FakeModel(
        var status: ModelStatus = ModelStatus.AVAILABLE,
        var answer: String? = null,
        var statusError: Throwable? = null,
        var generateError: Throwable? = null,
        var downloadError: Throwable? = null,
    ) : PromptModel {
        val prompts = mutableListOf<String>()
        var downloads = 0

        override suspend fun downloadIfNeeded(): ModelStatus {
            downloadError?.let { throw it }
            downloads++
            if (status == ModelStatus.DOWNLOADABLE) status = ModelStatus.AVAILABLE
            return status
        }

        override suspend fun status(): ModelStatus {
            statusError?.let { throw it }
            return status
        }

        override suspend fun generate(systemInstruction: String, prompt: String, maxOutputTokens: Int): String? {
            generateError?.let { throw it }
            prompts += prompt
            return answer
        }
    }

    @Test
    fun availabilityMapsCleanly() {
        val model = FakeModel()
        val llm = GeminiNanoLlm(model)
        assertEquals(LlmAvailability.AVAILABLE, runBlocking { llm.availability() })
        model.status = ModelStatus.DOWNLOADING
        assertEquals(LlmAvailability.DOWNLOADABLE, runBlocking { llm.availability() })
        model.status = ModelStatus.DOWNLOADABLE
        assertEquals(LlmAvailability.DOWNLOADABLE, runBlocking { llm.availability() })
        model.status = ModelStatus.UNAVAILABLE
        assertEquals(LlmAvailability.UNAVAILABLE, runBlocking { llm.availability() })
    }

    @Test
    fun phonesWithoutTheModelReportUnavailable() {
        assertEquals(LlmAvailability.UNAVAILABLE, runBlocking { GeminiNanoLlm(NoPromptModel).availability() })
        assertNull(runBlocking { GeminiNanoLlm(NoPromptModel).extract(sms, null) })
        val throwing = FakeModel(statusError = IllegalStateException("AICore not installed"))
        assertEquals(LlmAvailability.UNAVAILABLE, runBlocking { GeminiNanoLlm(throwing).availability() })
        val missingClasses = FakeModel(statusError = NoClassDefFoundError("com/google/mlkit/genai/prompt/Generation"))
        assertEquals(LlmAvailability.UNAVAILABLE, runBlocking { GeminiNanoLlm(missingClasses).availability() })
    }

    @Test
    fun downloadableModelIsNotUsedForThisMessage() {
        val model = FakeModel(status = ModelStatus.DOWNLOADABLE, answer = "{}")
        assertNull(runBlocking { GeminiNanoLlm(model).extract(sms, null) })
        assertTrue(model.prompts.isEmpty())
    }

    @Test
    fun parsesStructuredOutput() {
        val model = FakeModel(
            answer = """
                ```json
                {"event_type":"spend","rail":"card","funding_source":"credit_card","fields":[
                  {"name":"amount","raw":"1,234.50","value":"123450"},
                  {"name":"card_last4","raw":"4821","value":"4821"},
                  {"name":"merchant","raw":"ACME STORE","value":"ACME STORE"},
                  {"name":"txn_date","raw":"21-Dec-26","value":"2026-12-21"},
                  {"name":"available_limit","raw":"98,765.00","value":9876500}
                ]}
                ```
            """.trimIndent(),
        )
        val x = runBlocking { GeminiNanoLlm(model).extract(sms, EventType.SPEND) }!!
        assertEquals(EventType.SPEND, x.eventType)
        assertEquals(Rail.CARD, x.rail)
        assertEquals(FundingSource.CREDIT_CARD, x.fundingSource)
        assertEquals(
            listOf(
                LlmField("amount", "1,234.50", "123450"),
                LlmField("card_last4", "4821", "4821"),
                LlmField("merchant", "ACME STORE", "ACME STORE"),
                LlmField("txn_date", "21-Dec-26", "2026-12-21"),
                LlmField("available_limit", "98,765.00", "9876500"),
            ),
            x.fields,
        )
        assertTrue(model.prompts.single().contains("Likely event type: spend"))
        assertTrue(model.prompts.single().endsWith(sms))
    }

    @Test
    fun dropsFieldsThatDoNotFitTheEventTypeOrShape() {
        val model = FakeModel(
            answer = """{"event_type":"spend","rail":"upi","funding_source":"bank_account","fields":[
                {"name":"amount","raw":"1,234.50","value":"Rs 1234.50"},
                {"name":"points","raw":"10","value":"10"},
                {"name":"card_last4","raw":"4821","value":"4821"},
                {"name":"card_last4","raw":"XX4821","value":"4821"},
                {"name":"vpa","raw":"","value":"a@b"},
                {"name":"txn_date","raw":"21-Dec-26","value":"21/12/2026"}
            ]}""",
        )
        val x = runBlocking { GeminiNanoLlm(model).extract(sms, null) }!!
        assertTrue(x.fields.isEmpty())
    }

    @Test
    fun railIsNullForNonMoneyEventsAndRequiredForMoneyEvents() {
        val model = FakeModel(answer = """{"event_type":"due_reminder","rail":"card","funding_source":"credit_card","fields":[]}""")
        assertNull(runBlocking { GeminiNanoLlm(model).extract(sms, null) }!!.rail)
        model.answer = """{"event_type":"spend","rail":null,"funding_source":"credit_card","fields":[]}"""
        assertNull(runBlocking { GeminiNanoLlm(model).extract(sms, null) })
    }

    @Test
    fun garbageNotAnEventAndFailuresGiveNull() {
        val model = FakeModel(answer = "I cannot help with that.")
        val llm = GeminiNanoLlm(model)
        assertNull(runBlocking { llm.extract(sms, null) })
        model.answer = """{"event_type":null,"rail":null,"funding_source":null,"fields":[]}"""
        assertNull(runBlocking { llm.extract(sms, null) })
        model.answer = """{"event_type":"spend","rail":"card","funding_source":"credit_card","fields":"""
        assertNull(runBlocking { llm.extract(sms, null) })
        model.answer = null
        assertNull(runBlocking { llm.extract(sms, null) })
        model.generateError = RuntimeException("inference failed")
        assertNull(runBlocking { llm.extract(sms, null) })
        assertNull(runBlocking { llm.extract("   ", null) })
    }

    @Test
    fun aModelThatNeverAnswersIsGivenUp() = runTest {
        val stuck = object : PromptModel {
            override suspend fun status() = ModelStatus.AVAILABLE
            override suspend fun generate(systemInstruction: String, prompt: String, maxOutputTokens: Int): String? = awaitCancellation()
        }
        assertNull(GeminiNanoLlm(stuck).extract(sms, null))
        assertEquals(GeminiNanoLlm.GENERATE_TIMEOUT_MS, testScheduler.currentTime)
    }

    @Test
    fun aModelServiceThatNeverReportsItsStatusCountsAsUnavailable() = runTest {
        val stuck = object : PromptModel {
            override suspend fun status(): ModelStatus = awaitCancellation()
            override suspend fun generate(systemInstruction: String, prompt: String, maxOutputTokens: Int): String? = error("not reached")
        }
        assertNull(GeminiNanoLlm(stuck).extract(sms, null))
        assertEquals(GeminiNanoLlm.STATUS_TIMEOUT_MS, testScheduler.currentTime)
        assertEquals(LlmAvailability.UNAVAILABLE, GeminiNanoLlm(stuck).downloadModelIfNeeded())
    }

    @Test
    fun downloadableModelIsFetchedAndThenUsed() {
        val model = FakeModel(status = ModelStatus.DOWNLOADABLE)
        val llm = GeminiNanoLlm(model)
        assertEquals(LlmAvailability.DOWNLOADABLE, runBlocking { llm.availability() })
        assertEquals(LlmAvailability.AVAILABLE, runBlocking { llm.downloadModelIfNeeded() })
        assertEquals(1, model.downloads)
        assertEquals(LlmAvailability.AVAILABLE, runBlocking { llm.availability() })
        // Already present: no second download.
        runBlocking { llm.downloadModelIfNeeded() }
        assertEquals(1, model.downloads)
        // Nothing about any message was given to the model during the download.
        assertTrue(model.prompts.isEmpty())
    }

    @Test
    fun downloadFailuresReportCleanly() {
        val failing = FakeModel(status = ModelStatus.DOWNLOADABLE, downloadError = IllegalStateException("AICore busy"))
        assertEquals(LlmAvailability.UNAVAILABLE, runBlocking { GeminiNanoLlm(failing).downloadModelIfNeeded() })
        assertEquals(LlmAvailability.UNAVAILABLE, runBlocking { GeminiNanoLlm(NoPromptModel).downloadModelIfNeeded() })
        val unsupported = FakeModel(status = ModelStatus.UNAVAILABLE)
        assertEquals(LlmAvailability.UNAVAILABLE, runBlocking { GeminiNanoLlm(unsupported).downloadModelIfNeeded() })
        assertEquals(0, unsupported.downloads)
    }

    @Test
    fun aMessageCountsAsMissedOnlyWhenTheModelMayStillTryIt() = runTest {
        suspend fun missed(model: PromptModel): Boolean {
            val run = ModelRun()
            withContext(run) { GeminiNanoLlm(model).extract(sms, null) }
            return run.missed
        }
        assertFalse("answered, nothing found", missed(FakeModel(answer = "I cannot help with that.")))
        assertFalse("no model on this phone", missed(NoPromptModel))
        assertFalse("no AICore", missed(FakeModel(statusError = IllegalStateException("AICore not installed"))))
        assertTrue("not downloaded", missed(FakeModel(status = ModelStatus.DOWNLOADABLE)))
        assertTrue("downloading", missed(FakeModel(status = ModelStatus.DOWNLOADING)))
        assertTrue("failed", missed(FakeModel(generateError = RuntimeException("inference failed"))))
        val silent = object : PromptModel {
            override suspend fun status(): ModelStatus = awaitCancellation()
            override suspend fun generate(systemInstruction: String, prompt: String, maxOutputTokens: Int): String? = error("not reached")
        }
        assertTrue("no status in time", missed(silent))
    }
}
