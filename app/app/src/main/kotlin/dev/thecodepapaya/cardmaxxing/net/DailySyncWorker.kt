package dev.thecodepapaya.cardmaxxing.net

import android.content.Context
import android.util.Log
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import dev.thecodepapaya.cardmaxxing.llm.ModelDownloadWorker
import java.util.concurrent.TimeUnit
import kotlin.coroutines.cancellation.CancellationException

/**
 * Implemented by the Application (or whatever object owns the app's dependency graph) so WorkManager-created
 * workers can reach the sync code without a DI framework.
 */
interface SyncGraphProvider {
    /** Null while the database does not open (try again later). Throws when this build has no usable API configuration. */
    fun syncCoordinator(): SyncCoordinator?
}

/** The once-a-day job (D49, D53) and the first-launch run, which is the same work from version 0. */
class DailySyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val provider = applicationContext as? SyncGraphProvider
            ?: run {
                Log.e(TAG, "Application does not implement SyncGraphProvider; sync disabled")
                return Result.failure()
            }
        return run(provider, runAttemptCount)
    }

    companion object {
        private const val TAG = "DailySync"
        internal const val MAX_ATTEMPTS = 5
        const val DAILY_WORK = "net.daily-sync"
        const val FIRST_LAUNCH_WORK = "net.first-launch-sync"

        /**
         * One run. A build without a usable API configuration fails at once. A database that does not open, or fails
         * during the sync, is tried again up to [MAX_ATTEMPTS] times.
         */
        internal suspend fun run(provider: SyncGraphProvider, attempt: Int): Result {
            val coordinator = try {
                provider.syncCoordinator()
            } catch (e: Exception) {
                Log.e(TAG, "sync disabled: ${e.javaClass.simpleName}")
                return Result.failure()
            }
            val outcome = try {
                coordinator?.runOnce()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "sync failed: ${e.javaClass.simpleName}")
                null
            } ?: return if (attempt < MAX_ATTEMPTS) Result.retry() else Result.failure()
            report(outcome)
            return if (outcome.shouldRetry && attempt < MAX_ATTEMPTS) Result.retry() else Result.success()
        }

        private fun report(outcome: DailySyncOutcome) {
            // Ids and versions only: nothing personal is ever logged here.
            (outcome.templates as? TemplateSyncResult.Applied)?.conflicts?.takeIf { it.isNotEmpty() }?.let {
                Log.w(TAG, "template records with changed immutable properties ignored: $it")
            }
            (outcome.catalog as? CatalogSyncResult.Rejected)?.let {
                Log.w(TAG, "catalog snapshot ${it.version} rejected: ${it.reason}")
            }
        }

        private val networkConstraint = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

        /** Idempotent. Call on every app start; keeps an existing schedule. */
        fun scheduleDaily(context: Context) {
            val request = PeriodicWorkRequestBuilder<DailySyncWorker>(1, TimeUnit.DAYS)
                .setConstraints(networkConstraint)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.MINUTES)
                .build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(DAILY_WORK, ExistingPeriodicWorkPolicy.KEEP, request)
        }

        /**
         * First launch: a full download now (templates from version 0, the latest snapshot) instead of waiting for
         * the daily slot. Runs only while no daily sync has ever completed. It may overlap the periodic request's
         * first run; [SyncCoordinator.runOnce] serialises them and the second finds everything up to date.
         */
        suspend fun onAppStart(context: Context, state: SyncStateStore) {
            scheduleDaily(context)
            // Gemini Nano weights, unmetered network only; a no-op where the model is present or unsupported.
            ModelDownloadWorker.schedule(context)
            if (state.lastDailySyncAt() == null) {
                val request = OneTimeWorkRequestBuilder<DailySyncWorker>()
                    .setConstraints(networkConstraint)
                    .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 1, TimeUnit.MINUTES)
                    .build()
                WorkManager.getInstance(context).enqueueUniqueWork(FIRST_LAUNCH_WORK, ExistingWorkPolicy.KEEP, request)
            }
        }
    }
}
