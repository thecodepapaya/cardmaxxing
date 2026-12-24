package dev.thecodepapaya.cardmaxxing.llm

import dev.thecodepapaya.cardmaxxing.core.model.EventType
import dev.thecodepapaya.cardmaxxing.core.ports.LlmAvailability
import dev.thecodepapaya.cardmaxxing.core.ports.LlmExtraction
import dev.thecodepapaya.cardmaxxing.core.ports.OnDeviceLlm
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Put in the coroutine context by a caller that wants to know whether the model really tried its message.
 * [GeminiNanoLlm] sets [missed] when it was not available, took too long or failed; it stays false when the model
 * answered, also when it found nothing.
 */
class ModelRun : AbstractCoroutineContextElement(ModelRun) {
    @Volatile
    var missed = false

    companion object Key : CoroutineContext.Key<ModelRun>
}

/**
 * [OnDeviceLlm] on Gemini Nano (D15, D17). Inference runs on the device through [PromptModel]; this class makes no
 * network call and hands nothing to any network component. Output is parsed into an [LlmExtraction] and stays
 * untrusted until ExtractionGuard accepts it (D20).
 *
 * Availability: any failure to query the model (no AICore, no ML Kit runtime, unsupported phone, old Android)
 * reports [LlmAvailability.UNAVAILABLE]; a model that can be or is being downloaded reports DOWNLOADABLE, which
 * the pipeline treats as unavailable for the current message (phone-data-model 8.1 step 5).
 */
class GeminiNanoLlm(private val model: PromptModel) : OnDeviceLlm {

    override suspend fun availability(): LlmAvailability = checkAvailability().also { if (it != LlmAvailability.AVAILABLE) missed() }

    private suspend fun missed() {
        currentCoroutineContext()[ModelRun]?.missed = true
    }

    private suspend fun checkAvailability(): LlmAvailability = try {
        map(status())
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        LlmAvailability.UNAVAILABLE
    } catch (e: LinkageError) {
        // The ML Kit classes or the AICore service are missing on this phone.
        LlmAvailability.UNAVAILABLE
    }

    /**
     * Triggers the one-time Gemini Nano download on phones that report DOWNLOADABLE (otherwise the on-device path
     * would never become available). Called from [ModelDownloadWorker] under an unmetered-network constraint.
     * Downloads model weights only; no SMS data is involved. Never throws except for cancellation.
     */
    suspend fun downloadModelIfNeeded(): LlmAvailability = try {
        when (status()) {
            ModelStatus.DOWNLOADABLE -> map(model.downloadIfNeeded())
            else -> availability()
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        LlmAvailability.UNAVAILABLE
    } catch (e: LinkageError) {
        LlmAvailability.UNAVAILABLE
    }

    /** A model service that does not answer within [STATUS_TIMEOUT_MS] counts as unavailable for now. */
    private suspend fun status(): ModelStatus = withTimeoutOrNull(STATUS_TIMEOUT_MS) { model.status() } ?: ModelStatus.UNAVAILABLE

    private fun map(status: ModelStatus): LlmAvailability = when (status) {
        ModelStatus.AVAILABLE -> LlmAvailability.AVAILABLE
        ModelStatus.DOWNLOADABLE, ModelStatus.DOWNLOADING -> LlmAvailability.DOWNLOADABLE
        ModelStatus.UNAVAILABLE -> LlmAvailability.UNAVAILABLE
    }

    /** Null when the model is not available, fails, takes longer than [GENERATE_TIMEOUT_MS], or says the text is not an event of the known types. */
    override suspend fun extract(canonicalText: String, hint: EventType?): LlmExtraction? {
        if (canonicalText.isBlank()) return null
        if (availability() != LlmAvailability.AVAILABLE) return null
        var answered = false
        val output = try {
            withTimeoutOrNull(GENERATE_TIMEOUT_MS) {
                model.generate(LlmPrompt.SYSTEM, LlmPrompt.user(canonicalText, hint), LlmPrompt.MAX_OUTPUT_TOKENS).also { answered = true }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        } catch (e: LinkageError) {
            null
        }
        if (!answered) {
            missed()
            return null
        }
        return LlmOutputParser.parse(output)
    }

    companion object {
        /** How long the availability check may take; it normally answers at once. */
        const val STATUS_TIMEOUT_MS = 5_000L

        /**
         * How long one generation may take. An answer takes a few seconds; a stuck call would hold its message, and with
         * it the inbox import, which waits for messages other runs are working on.
         */
        const val GENERATE_TIMEOUT_MS = 30_000L
    }
}
