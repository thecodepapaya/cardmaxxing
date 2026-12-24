package dev.thecodepapaya.cardmaxxing.sms

import android.content.Context
import android.os.SystemClock
import android.util.Log
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.OneTimeWorkRequest
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import dev.thecodepapaya.cardmaxxing.appContainer
import java.util.concurrent.TimeUnit
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/**
 * Inbox backfill: imports historical SMS in batches through the fast stages (sender filter, templates, detection).
 * No constraints, so the ledger fills in soon after the user grants READ_SMS. When it finishes it
 * schedules [SmsBatchWorker] for the messages it deferred. While messages are waiting after a failure it retries, and
 * ends as failed when they still are after [MAX_ATTEMPTS] retries; the daily batch then goes on trying ([result]). A run
 * that could not start, because the database did not open or there is no card list yet, or that the system stopped, is
 * tried again and not counted.
 *
 * It runs as a foreground service with a progress notification ([ImportForeground], [ImportNotification]): swiping the app
 * away ends the process of an ordinary job, but not of one with a foreground service.
 */
class InboxBackfillWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    private val store = PrefsBackfillCursorStore(applicationContext)
    private val notification = ImportNotification(applicationContext)

    /** Before Android 12, WorkManager starts an expedited job as a foreground service itself, with this. */
    override suspend fun getForegroundInfo(): ForegroundInfo = notification.foregroundInfo(store.progress())

    override suspend fun doWork(): Result {
        if (!SmsPermissions.canReadInbox(applicationContext)) return Result.failure()
        val attempt = store.countedAttempt(runAttemptCount)
        fun waitAndRetry(): Result {
            store.setWaited(runAttemptCount)
            return Result.retry()
        }
        val foreground = ImportForeground(
            allowed = { ImportForeground.allowedNow() },
            start = { setForeground(notification.foregroundInfo(it)) },
            update = notification::update,
        )
        return try {
            foreground.show(store.progress())
            val module = applicationContext.appContainer.sms ?: return waitAndRetry()
            val due = Throttle(PROGRESS_MS, SystemClock::elapsedRealtime)
            var shown: ImportProgress? = null
            // No sender registry yet: reading now would skip the whole inbox.
            val run = whenReady(mayWait = { foreground.active }) {
                module.runBackfill(
                    shouldStop = { isStopped },
                    onProgress = { p ->
                        // The end is always shown.
                        if (p != shown && (p.done == p.total || due.ready())) {
                            shown = p
                            setProgress(store.stats().toData(p))
                            foreground.show(p)
                        }
                    },
                    onBatch = {},
                )
            } ?: return waitAndRetry()
            if (needsBatch(run)) SmsWork.enqueueBatch(applicationContext)
            result(run, attempt)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Counts and exception type only: no message content is ever logged.
            Log.w(TAG, "backfill failed: ${e.javaClass.simpleName}")
            if (attempt < MAX_ATTEMPTS) Result.retry() else Result.failure()
        } finally {
            // Stopped by the system (its time limits, memory): WorkManager runs it again, from the cursor.
            if (isStopped) store.setWaited(runAttemptCount)
        }
    }

    companion object {
        private const val TAG = "InboxBackfill"
        const val MAX_ATTEMPTS = 3

        /** Progress is shown at most twice a second. */
        const val PROGRESS_MS = 500L

        /** The card list is usually still downloading when SMS access is allowed; a foreground run waits this long for it. */
        internal const val READY_TRIES = 60
        internal const val READY_POLL_MS = 2_000L

        /** Calls [run] until it gives something, for as long as [mayWait]; else null, and the job tries again later. */
        internal suspend fun <T : Any> whenReady(mayWait: () -> Boolean, run: suspend () -> T?): T? {
            repeat(READY_TRIES) {
                run()?.let { return it }
                if (!mayWait()) return null
                delay(READY_POLL_MS)
            }
            return run()
        }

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
data class BackfillStatus(val state: State, val stats: BackfillStats, val progress: ImportProgress? = null) {
    enum class State { NOT_STARTED, RUNNING, DONE, FAILED }
}

/** Scheduling of the sms package's background work. Every call is idempotent. */
object SmsWork {
    const val BACKFILL_WORK = "sms.backfill"
    const val BATCH_WORK = "sms.batch"
    const val REPARSE_WORK = "sms.batch.reparse"
    const val DAILY_BATCH_WORK = "sms.batch.daily"

    private val charging: Constraints = Constraints.Builder().setRequiresCharging(true).build()

    /** Call on every app start: the daily charging batch (backend retries, catch-up, deferred messages). */
    fun onAppStart(context: Context) {
        val request = PeriodicWorkRequestBuilder<SmsBatchWorker>(1, TimeUnit.DAYS)
            .setConstraints(charging)
            .build()
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(DAILY_BATCH_WORK, ExistingPeriodicWorkPolicy.KEEP, request)
    }

    /**
     * Start (or resume) the inbox backfill. Call after READ_SMS is granted, while the app is on screen. One that is
     * running or waiting is left alone, unless the user asked for it [again] after it failed.
     */
    fun enqueueBackfill(context: Context, again: Boolean = false) {
        WorkManager.getInstance(context).enqueueUniqueWork(BACKFILL_WORK, backfillPolicy(again), backfillRequest())
    }

    internal fun backfillPolicy(again: Boolean): ExistingWorkPolicy = if (again) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP

    /** Expedited, so it starts at once; an expedited job may not wait for the battery or a charger. */
    internal fun backfillRequest(): OneTimeWorkRequest = OneTimeWorkRequestBuilder<InboxBackfillWorker>()
        .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
        .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 1, TimeUnit.MINUTES)
        .build()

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
            backfillStatus(info?.state, info?.progress ?: Data.EMPTY, cursor.stats(), cursor.progress())
        }
    }

    /** [state] of the import's work, null when WorkManager has none (any more). Never DONE while failed messages wait. */
    internal fun backfillStatus(
        state: WorkInfo.State?,
        progress: Data,
        saved: BackfillStats,
        savedProgress: ImportProgress? = null,
    ): BackfillStatus = when {
        state == WorkInfo.State.RUNNING || state == WorkInfo.State.ENQUEUED || state == WorkInfo.State.BLOCKED ->
            BackfillStatus(BackfillStatus.State.RUNNING, progress.toStatsOr(saved), progress.toImportProgress() ?: savedProgress)
        saved.finished -> BackfillStatus(BackfillStatus.State.DONE, saved)
        saved.failed > 0 -> BackfillStatus(BackfillStatus.State.FAILED, saved)
        state == null -> BackfillStatus(BackfillStatus.State.NOT_STARTED, saved)
        state == WorkInfo.State.SUCCEEDED -> BackfillStatus(BackfillStatus.State.DONE, saved)
        else -> BackfillStatus(BackfillStatus.State.FAILED, saved)
    }
}

internal fun BackfillStats.toData(progress: ImportProgress? = null): Data = workDataOf(
    "read" to read,
    "accepted" to accepted,
    "parsed" to parsed,
    "queued" to queued,
    "finished" to finished,
    "failed" to failed,
    "missed" to missed,
    *(progress?.let { arrayOf("done_rows" to it.done, "total_rows" to it.total) } ?: emptyArray()),
)

internal fun Data.toImportProgress(): ImportProgress? =
    getInt("total_rows", 0).takeIf { it > 0 }?.let { ImportProgress(getInt("done_rows", 0), it) }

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
