package dev.thecodepapaya.cardmaxxing.llm

import com.google.mlkit.genai.common.FeatureStatus
import com.google.mlkit.genai.prompt.GenerativeModel
import com.google.mlkit.genai.prompt.Generation
import com.google.mlkit.genai.prompt.SystemInstruction
import com.google.mlkit.genai.prompt.TextPart
import com.google.mlkit.genai.prompt.generateContentRequest

/**
 * [PromptModel] on the ML Kit GenAI Prompt API (`com.google.mlkit:genai-prompt:1.0.0`, checked against Google
 * Maven on 2026-12-23), which runs Gemini Nano through AICore on the device. Prompts and outputs never leave the
 * phone. Requires minSdk 26; on phones without AICore checkStatus() reports UNAVAILABLE or throws, and
 * [GeminiNanoLlm] maps both to LlmAvailability.UNAVAILABLE.
 *
 * Structured output: ML Kit's typed Structured Output API needs KSP and the genai-schema compiler; this adapter
 * asks for JSON in the prompt instead and [LlmOutputParser] parses it strictly.
 *
 * Lives in the `mlkit` source directory until app/app/build.gradle.kts adds the dependency and this directory
 * (see the net/llm integration notes); then it compiles with the rest of the llm package.
 */
class MlKitPromptModel(private val model: GenerativeModel = Generation.getClient()) : PromptModel {

    override suspend fun status(): ModelStatus = when (model.checkStatus()) {
        FeatureStatus.AVAILABLE -> ModelStatus.AVAILABLE
        FeatureStatus.DOWNLOADING -> ModelStatus.DOWNLOADING
        FeatureStatus.DOWNLOADABLE -> ModelStatus.DOWNLOADABLE
        else -> ModelStatus.UNAVAILABLE
    }

    override suspend fun generate(systemInstruction: String, prompt: String, maxOutputTokens: Int): String? {
        val request = if (model.isSystemPromptAvailable()) {
            generateContentRequest(SystemInstruction(systemInstruction), TextPart(prompt)) { configure(maxOutputTokens) }
        } else {
            generateContentRequest(TextPart(systemInstruction + "\n\n" + prompt)) { configure(maxOutputTokens) }
        }
        return model.generateContent(request).candidates.firstOrNull()?.text
    }

    private fun com.google.mlkit.genai.prompt.GenerateContentRequest.Builder.configure(maxOutputTokens: Int) {
        temperature = 0f
        topK = 1
        candidateCount = 1
        this.maxOutputTokens = maxOutputTokens
    }

    /** Downloads the model where the phone supports it but has not fetched it yet. Never uploads anything. */
    override suspend fun downloadIfNeeded(): ModelStatus {
        if (model.checkStatus() == FeatureStatus.DOWNLOADABLE) model.download().collect { }
        return status()
    }

    fun close() = model.close()
}
