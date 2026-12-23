package dev.thecodepapaya.cardmaxxing.llm

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import dev.thecodepapaya.cardmaxxing.core.ports.LlmAvailability
import java.util.concurrent.TimeUnit

/** Implemented by the Application (or whatever owns the app's graph) so the worker can reach the on-device LLM. */
interface OnDeviceLlmProvider {
    fun geminiNanoLlm(): GeminiNanoLlm
}

/**
 * Fetches the Gemini Nano weights once on phones that support the model but report DOWNLOADABLE. Runs only on an
 * unmetered network with battery not low. Nothing about the user's messages is sent: this is a model download.
 */
class ModelDownloadWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val llm = (applicationContext as? OnDeviceLlmProvider)?.geminiNanoLlm() ?: return Result.failure()
        return when (llm.downloadModelIfNeeded()) {
            LlmAvailability.AVAILABLE, LlmAvailability.UNAVAILABLE -> Result.success()
            // Still DOWNLOADABLE (interrupted or deferred by AICore): try again later.
            LlmAvailability.DOWNLOADABLE -> if (runAttemptCount < MAX_ATTEMPTS) Result.retry() else Result.success()
        }
    }

    companion object {
        const val WORK = "llm.model-download"
        private const val MAX_ATTEMPTS = 5

        /** Call on app start. Cheap when the model is already present or unsupported: the worker returns at once. */
        fun schedule(context: Context) {
            val request = OneTimeWorkRequestBuilder<ModelDownloadWorker>()
                .setConstraints(
                    Constraints.Builder()
                        .setRequiredNetworkType(NetworkType.UNMETERED)
                        .setRequiresBatteryNotLow(true)
                        .build(),
                )
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 1, TimeUnit.HOURS)
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(WORK, ExistingWorkPolicy.KEEP, request)
        }
    }
}
