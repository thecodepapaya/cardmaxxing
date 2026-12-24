package dev.thecodepapaya.cardmaxxing.sms

import android.content.Context
import android.util.Log
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import dev.thecodepapaya.cardmaxxing.appContainer
import java.util.concurrent.TimeUnit
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/**
 * Inbox backfill: imports historical SMS in batches through the fast stages (sender filter, templates, detection).
 * No charging requirement, so the ledger fills in soon after the user grants READ_SMS. When it finishes it
 * schedules [SmsBatchWorker] for the messages it deferred. While messages are waiting after a failure it retries, and
 * ends as failed when they still are after [MAX_ATTEMPTS] retries; the daily batch then goes on trying ([result]). A run
 * that could not start, because the database did not open or there is no card list yet, is tried again and not counted.
 */
class InboxBackfillWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        if (!SmsPermissions.canReadInbox(applicationContext)) return Result.failure()
        val store = PrefsBackfillCursorStore(applicationContext)
        val attempt = store.countedAttempt(runAttemptCount)
        fun waitAndRetry(): Result {
            store.setWaited(runAttemptCount)
            return Result.retry()
        }
        return try {
            val module = applicationContext.appContainer.sms ?: return waitAndRetry()
            val run = module.runBackfill(shouldStop = { isStopped }) { total ->
                setProgress(total.toData())
            } ?: return waitAndRetry() // No sender registry yet: reading now would skip the whole inbox.
            if (needsBatch(run)) SmsWork.enqueueBatch(applicationContext)
            result(run, attempt)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Counts and exception type only: no message content is ever logged.
            Log.w(TAG, "backfill failed: ${e.javaClass.simpleName}")
            if (attempt < MAX_ATTEMPTS) Result.retry() else Result.failure()
        }
    }

    companion object {
        private const val TAG = "InboxBackfill"
        const val MAX_ATTEMPTS = 3

        /** Success once everything is read; else [MAX_ATTEMPTS] retries (1, 2 and 4 minutes apart), then failure. */
        internal fun result(run: BackfillStats, attempt: Int): Result = when {
            run.finished -> Result.success(run.toData())
            attempt < MAX_ATTEMPTS -> Result.retry()
            else -> Result.failure(run.toData())
        }

        /** The batch reads the inbox too, so after a run that stored nothing and left rows waiting it would only repeat the failure. */
        internal fun needsBatch(run: BackfillStats): Boolean = run.finished || run.stored > 0
    }
}

/**
 * The slower work over the backlog, only while the phone is charging: inbox catch-up, the D54 re-parse after new
 * templates arrive ([KEY_REPARSE]), and the on-device LLM and backend templating for messages left PENDING.
 */
class SmsBatchWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result = try {
        val module = applicationContext.appContainer.sms ?: throw IllegalStateException("sms module not wired")
        val report = module.runBacklog(
            reparse = inputData.getBoolean(KEY_REPARSE, false),
            canReadInbox = SmsPermissions.canReadInbox(applicationContext),
            shouldStop = { isStopped },
        )
        Result.success(
            workDataOf(
                "reparsed" to report.reparsed,
                "retried" to report.retried,
                "parsed" to report.parsed,
                "queued" to report.queued,
            ),
        )
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(TAG, "batch failed: ${e.javaClass.simpleName}")
        if (runAttemptCount < MAX_ATTEMPTS) Result.retry() else Result.failure()
    }

    companion object {
        const val KEY_REPARSE = "reparse"
        private const val TAG = "SmsBatch"
        private const val MAX_ATTEMPTS = 3
    }
}

/** Where the inbox backfill stands, for the setup screen. */
data class BackfillStatus(val state: State, val stats: BackfillStats) {
    enum class State { NOT_STARTED, RUNNING, DONE, FAILED }
}

/** Scheduling of the sms package's background work. Every call is idempotent. */
object SmsWork {
    const val BACKFILL_WORK = "sms.backfill"
    const val BATCH_WORK = "sms.batch"
    const val REPARSE_WORK = "sms.batch.reparse"
    const val DAILY_BATCH_WORK = "sms.batch.daily"

    private val charging: Constraints = Constraints.Builder().setRequiresCharging(true).build()
    private val batteryOk: Constraints = Constraints.Builder().setRequiresBatteryNotLow(true).build()

    /** Call on every app start: the daily charging batch (backend retries, catch-up, deferred messages). */
    fun onAppStart(context: Context) {
        val request = PeriodicWorkRequestBuilder<SmsBatchWorker>(1, TimeUnit.DAYS)
            .setConstraints(charging)
            .build()
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(DAILY_BATCH_WORK, ExistingPeriodicWorkPolicy.KEEP, request)
    }

    /** Start (or resume) the inbox backfill. Call after READ_SMS is granted. */
    fun enqueueBackfill(context: Context) {
        val request = OneTimeWorkRequestBuilder<InboxBackfillWorker>()
            .setConstraints(batteryOk)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 1, TimeUnit.MINUTES)
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(BACKFILL_WORK, ExistingWorkPolicy.KEEP, request)
    }

    /** One charging batch soon, for deferred messages and anything the receiver could not finish. */
    fun enqueueBatch(context: Context) {
        val request = OneTimeWorkRequestBuilder<SmsBatchWorker>()
            .setConstraints(charging)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.MINUTES)
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(BATCH_WORK, ExistingWorkPolicy.KEEP, request)
    }

    /**
     * D54: templates were added or changed. Re-parse PENDING and IN_REVIEW messages and those parsed by a template
     * now withdrawn, on the next charge. The daily template sync calls this from its onTemplatesChanged hook.
     */
    fun enqueueReparse(context: Context) {
        val request = OneTimeWorkRequestBuilder<SmsBatchWorker>()
            .setConstraints(charging)
            .setInputData(workDataOf(SmsBatchWorker.KEY_REPARSE to true))
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.MINUTES)
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(REPARSE_WORK, ExistingWorkPolicy.APPEND_OR_REPLACE, request)
    }

    /** Backfill state from WorkManager plus the persisted counts. */
    fun observeBackfill(context: Context): Flow<BackfillStatus> {
        val cursor = PrefsBackfillCursorStore(context)
        return WorkManager.getInstance(context).getWorkInfosForUniqueWorkFlow(BACKFILL_WORK).map { infos ->
            val info = infos.lastOrNull()
            backfillStatus(info?.state, info?.progress ?: Data.EMPTY, cursor.stats())
        }
    }

    /** [state] of the import's work, null when WorkManager has none (any more). Never DONE while failed messages wait. */
    internal fun backfillStatus(state: WorkInfo.State?, progress: Data, saved: BackfillStats): BackfillStatus = when {
        state == WorkInfo.State.RUNNING || state == WorkInfo.State.ENQUEUED || state == WorkInfo.State.BLOCKED ->
            BackfillStatus(BackfillStatus.State.RUNNING, progress.toStatsOr(saved))
        saved.finished -> BackfillStatus(BackfillStatus.State.DONE, saved)
        saved.failed > 0 -> BackfillStatus(BackfillStatus.State.FAILED, saved)
        state == null -> BackfillStatus(BackfillStatus.State.NOT_STARTED, saved)
        state == WorkInfo.State.SUCCEEDED -> BackfillStatus(BackfillStatus.State.DONE, saved)
        else -> BackfillStatus(BackfillStatus.State.FAILED, saved)
    }
}

internal fun BackfillStats.toData(): Data = workDataOf(
    "read" to read,
    "accepted" to accepted,
    "parsed" to parsed,
    "queued" to queued,
    "finished" to finished,
    "failed" to failed,
    "missed" to missed,
)

internal fun Data.toStatsOr(fallback: BackfillStats): BackfillStats =
    if (!keyValueMap.containsKey("read")) {
        fallback
    } else {
        BackfillStats(
            read = getInt("read", 0),
            accepted = getInt("accepted", 0),
            parsed = getInt("parsed", 0),
            queued = getInt("queued", 0),
            finished = getBoolean("finished", false),
            failed = getInt("failed", 0),
            missed = getInt("missed", 0),
        )
    }
