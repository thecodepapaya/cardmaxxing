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
    fun packSync(): PackSync?
}

/** The once-a-day job (D49, D53) and the first-launch run, which is the same work: bring the data pack up to date. */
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
            val sync = try {
                provider.packSync()
            } catch (e: Exception) {
                Log.e(TAG, "sync disabled: ${e.javaClass.simpleName}")
                return Result.failure()
            }
            val outcome = try {
                sync?.run()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "sync failed: ${e.javaClass.simpleName}")
                null
            } ?: return if (attempt < MAX_ATTEMPTS) Result.retry() else Result.failure()
            // A reason from data-pack.md and versions only: nothing personal is ever logged here.
            if (outcome is PackSyncResult.Refused) Log.w(TAG, "data pack refused: ${outcome.reason}")
            return if (outcome is PackSyncResult.Failed && attempt < MAX_ATTEMPTS) Result.retry() else Result.success()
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
         * First launch: a sync now instead of waiting for the daily slot, while none has ever completed ([synced]). It may
         * overlap the periodic request's first run; [PackSync.run] serialises them and the second finds nothing new.
         */
        fun onAppStart(context: Context, synced: Boolean) {
            scheduleDaily(context)
            // Gemini Nano weights, unmetered network only; a no-op where the model is present or unsupported.
            ModelDownloadWorker.schedule(context)
            if (!synced) {
                val request = OneTimeWorkRequestBuilder<DailySyncWorker>()
                    .setConstraints(networkConstraint)
                    .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 1, TimeUnit.MINUTES)
                    .build()
                WorkManager.getInstance(context).enqueueUniqueWork(FIRST_LAUNCH_WORK, ExistingWorkPolicy.KEEP, request)
            }
        }
    }
}
