package dev.thecodepapaya.cardmaxxing.llm

/** Status of the on-device model, mirroring ML Kit GenAI's FeatureStatus (UNAVAILABLE 0 .. AVAILABLE 3). */
enum class ModelStatus { UNAVAILABLE, DOWNLOADABLE, DOWNLOADING, AVAILABLE }

/**
 * The few calls [GeminiNanoLlm] makes on the on-device model. The production implementation is
 * MlKitPromptModel (ML Kit GenAI Prompt API, `com.google.mlkit:genai-prompt`, Gemini Nano through AICore), which
 * runs inference on the device only; tests use fakes. Keeping this seam means phones and builds without the
 * ML Kit runtime still work: they get [ModelStatus.UNAVAILABLE].
 */
interface PromptModel {
    suspend fun status(): ModelStatus

    /** One deterministic generation. Returns the first candidate's text, or null when the model gave none. */
    suspend fun generate(systemInstruction: String, prompt: String, maxOutputTokens: Int): String?

    /**
     * Fetches the model weights when the phone supports the model but has not downloaded it yet (status
     * DOWNLOADABLE), suspending until the download finishes. Only model weights come down; nothing is uploaded.
     * Returns the status afterwards. Models that cannot be downloaded keep this default.
     */
    suspend fun downloadIfNeeded(): ModelStatus = status()
}

/** For phones (or builds) with no on-device model. */
object NoPromptModel : PromptModel {
    override suspend fun status(): ModelStatus = ModelStatus.UNAVAILABLE

    override suspend fun generate(systemInstruction: String, prompt: String, maxOutputTokens: Int): String? = null
}
