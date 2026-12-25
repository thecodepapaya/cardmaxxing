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
import androidx.work.ListenableWorker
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
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged

/**
 * Inbox backfill: imports historical SMS in batches through the fast stages (sender directory and admission, templates,
 * detection, the structural extractor). No constraints, so the ledger fills in soon after the user grants READ_SMS.
 * When it finishes it schedules [SmsBatchWorker] for the messages it deferred. While messages are waiting after a
 * failure it retries, and ends as failed when they still are after [MAX_ATTEMPTS] retries; the daily batch then goes
 * on trying ([result]). A run that could not start because the database did not open, or that the system stopped, is
 * tried again and not counted.
 *
 * It needs no card list (phone-data-model.md 8.5). While the app is on screen it gives the download up to 2 minutes
 * first, so cards of listed banks get their bank's name at once, and then reads without it.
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
        val foreground = ImportForeground(
            allowed = { ImportForeground.allowedNow() },
            start = { setForeground(notification.foregroundInfo(it)) },
            update = notification::update,
        )
        return ImportJob(
            store = store,
            source = { applicationContext.appContainer.sms },
            foreground = foreground,
            setPhase = { notification.phase = it },
            publish = { setProgress(it) },
            isStopped = { isStopped },
            enqueueBatch = { SmsWork.enqueueBatch(applicationContext) },
        ).run(runAttemptCount)
    }

    companion object {
        private const val TAG = "InboxBackfill"
        const val MAX_ATTEMPTS = 3

        /** Progress is shown at most twice a second. */
        const val PROGRESS_MS = 500L

        /** The card list is usually still downloading when SMS access is allowed; a foreground run waits this long for it, then reads without it. */
        internal const val READY_TRIES = 60
        internal const val READY_POLL_MS = 2_000L

        /** Calls [run] until it gives something, for as long as [mayWait] and at most 2 minutes; else null. */
        internal suspend fun <T : Any> whenReady(mayWait: () -> Boolean, run: suspend () -> T?): T? {
            repeat(READY_TRIES) {
                run()?.let { return it }
                if (!mayWait()) return null
                delay(READY_POLL_MS)
            }
            return run()
        }

        /** Success once everything is read; else [MAX_ATTEMPTS] retries (1, 2 and 3 minutes apart), then failure. */
        internal fun result(run: BackfillStats, attempt: Int): Result = when {
            run.finished -> Result.success(run.toData())
            attempt < MAX_ATTEMPTS -> Result.retry()
            else -> Result.failure(run.toData())
        }

        /** The batch reads the inbox too, so after a run that stored nothing and left rows waiting it would only repeat the failure. */
        internal fun needsBatch(run: BackfillStats): Boolean = run.finished || run.stored > 0
    }
}

/** What the import's job needs of the sms graph ([SmsModule]). */
internal interface ImportSource {
    suspend fun hasCardList(): Boolean

    suspend fun runBackfill(
        shouldStop: () -> Boolean,
        onProgress: suspend (ImportProgress?) -> Unit,
        onBatch: suspend (BackfillStats) -> Unit,
    ): BackfillStats
}

/**
 * One run of [InboxBackfillWorker], apart from WorkManager so it can be tested: [source] is null while the database
 * does not open, [publish] is the job's `setProgress`, [runAttempt] its `runAttemptCount`.
 */
internal class ImportJob(
    private val store: PrefsBackfillCursorStore,
    private val source: () -> ImportSource?,
    private val foreground: ImportForeground,
    private val setPhase: (ImportPhase) -> Unit,
    private val publish: suspend (Data) -> Unit,
    private val isStopped: () -> Boolean,
    private val enqueueBatch: () -> Unit,
    private val now: () -> Long = SystemClock::elapsedRealtime,
) {
    suspend fun run(runAttempt: Int): ListenableWorker.Result {
        val attempt = store.countedAttempt(runAttempt)
        return try {
            foreground.show(store.progress())
            val module = source()
            if (module == null) {
                // The database did not open: tried again, and not counted as a failure of the import.
                store.setWaited(runAttempt)
                return ListenableWorker.Result.retry()
            }
            awaitCardList(module)
            val display = ProgressDisplay(Throttle(InboxBackfillWorker.PROGRESS_MS, now)) { p ->
                publish(store.stats().toData(p))
                foreground.show(p)
            }
            val run = module.runBackfill(shouldStop = isStopped, onProgress = display::show, onBatch = {})
            if (InboxBackfillWorker.needsBatch(run)) enqueueBatch()
            InboxBackfillWorker.result(run, attempt)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Counts and exception type only: no message content is ever logged.
            Log.w(TAG, "backfill failed: ${e.javaClass.simpleName}")
            if (attempt < InboxBackfillWorker.MAX_ATTEMPTS) ListenableWorker.Result.retry() else ListenableWorker.Result.failure()
        } finally {
            // Stopped by the system (its time limits, memory): WorkManager runs it again, from the cursor.
            if (isStopped()) store.setWaited(runAttempt)
        }
    }

    /**
     * Gives the card list its 2 minutes while the import is in the foreground, so cards of listed banks get their bank
     * at once; then the inbox is read without it. Meanwhile the notification does not claim to be reading.
     */
    private suspend fun awaitCardList(module: ImportSource) {
        if (module.hasCardList() || !foreground.active) return
        setPhase(ImportPhase.GETTING_READY)
        try {
            foreground.show(null)
            InboxBackfillWorker.whenReady(mayWait = { foreground.active && !isStopped() }) { Unit.takeIf { module.hasCardList() } }
        } finally {
            setPhase(ImportPhase.READING)
        }
        foreground.show(store.progress())
    }

    private companion object {
        const val TAG = "InboxBackfill"
    }
}

/**
 * Shows the import's progress through [publish]: every change of state at once (no count, a new total, the end), counts
 * in between as [due] allows. A display that fails does not fail the import: only its type is logged.
 */
internal class ProgressDisplay(private val due: Throttle, private val publish: suspend (ImportProgress?) -> Unit) {
    private var shown: ImportProgress? = null
    private var any = false

    suspend fun show(p: ImportProgress?) {
        if (any && p == shown) return
        val last = shown
        val now = !any || p == null || last == null || p.total != last.total || p.done == p.total
        // Asked every time, so a count just after a forced one waits its turn too.
        val ready = due.ready()
        if (!now && !ready) return
        any = true
        shown = p
        try {
            publish(p)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("InboxBackfill", "progress not shown: ${e.javaClass.simpleName}")
        }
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
            reparseSenders = inputData.getStringArray(KEY_REPARSE_SENDERS)?.toSet(),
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

        /** Sender keys the added or changed templates name (public template data); absent when they are not known. */
        const val KEY_REPARSE_SENDERS = "reparse_senders"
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
    const val READ_AGAIN_WORK = "sms.batch.read_again"
    const val DAILY_BATCH_WORK = "sms.batch.daily"

    private val charging: Constraints = Constraints.Builder().setRequiresCharging(true).build()

    /** Call on every app start: the daily charging batch (backend retries, catch-up, deferred messages). */
    fun onAppStart(context: Context) {
        val request = PeriodicWorkRequestBuilder<SmsBatchWorker>(1, TimeUnit.DAYS)
            .setConstraints(charging)
            .build()
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(DAILY_BATCH_WORK, ExistingPeriodicWorkPolicy.KEEP, request)
        // An install from before the phone admitted senders by itself (P34): its inbox is read once more, now, for the
        // banks that were ignored then.
        if (PrefsBackfillCursorStore(context).readBeforeAdmission() && SmsPermissions.canReadInbox(context)) enqueueBackfill(context)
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
        // Linear: runs that only waited (the database did not open, the system stopped the job) are not counted, and
        // must not push the next try out to hours.
        .setBackoffCriteria(BackoffPolicy.LINEAR, 1, TimeUnit.MINUTES)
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
     * The phone learned a sender: the inbox is read again for it on a charge some hours from now, together with every
     * sender learned until then (8.1). One that is already waiting stays, so learning ten senders reads the inbox once.
     */
    fun enqueueReadAgain(context: Context) {
        WorkManager.getInstance(context).enqueueUniqueWork(READ_AGAIN_WORK, ExistingWorkPolicy.KEEP, readAgainRequest())
    }

    internal fun readAgainRequest(): OneTimeWorkRequest = OneTimeWorkRequestBuilder<SmsBatchWorker>()
        .setConstraints(charging)
        .setInitialDelay(InboxBackfill.REREAD_SPACING.toMinutes(), TimeUnit.MINUTES)
        .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.MINUTES)
        .build()

    /**
     * D54: templates were added or changed. Re-parse PENDING and IN_REVIEW messages, those parsed by a template now
     * withdrawn, and those the structural extractor parsed from one of [senders], the keys the added or changed
     * templates name (null or very many: from any sender), on the next charge. The daily template sync calls this from
     * its onTemplatesChanged hook.
     */
    fun enqueueReparse(context: Context, senders: Collection<String>? = null) {
        val request = OneTimeWorkRequestBuilder<SmsBatchWorker>()
            .setConstraints(charging)
            .setInputData(reparseData(senders))
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.MINUTES)
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(REPARSE_WORK, ExistingWorkPolicy.APPEND_OR_REPLACE, request)
    }

    /** WorkManager keeps at most 10 KB of input: beyond this many keys the batch tries every structural parse instead. */
    internal const val MAX_REPARSE_SENDERS = 200

    internal fun reparseData(senders: Collection<String>?): Data {
        val keys = senders?.distinct()?.takeIf { it.size <= MAX_REPARSE_SENDERS }
        return if (keys == null) {
            workDataOf(SmsBatchWorker.KEY_REPARSE to true)
        } else {
            workDataOf(SmsBatchWorker.KEY_REPARSE to true, SmsBatchWorker.KEY_REPARSE_SENDERS to keys.toTypedArray())
        }
    }

    /**
     * Backfill state from WorkManager plus the persisted counts, and how far the read that is running now has got
     * ([live]), which is the charging batch's when that has the inbox and the import's job is waiting for it.
     */
    fun observeBackfill(context: Context, live: ImportLive = ImportLive.shared): Flow<BackfillStatus> {
        val cursor = PrefsBackfillCursorStore(context)
        return WorkManager.getInstance(context).getWorkInfosForUniqueWorkFlow(BACKFILL_WORK).combine(live.state) { infos, reading ->
            val info = infos.lastOrNull()
            backfillStatus(info?.state, info?.progress ?: Data.EMPTY, cursor.stats(), cursor.progress(), reading)
        }.distinctUntilChanged()
    }

    /** [state] of the import's work, null when WorkManager has none (any more). Never DONE while failed messages wait. */
    internal fun backfillStatus(
        state: WorkInfo.State?,
        progress: Data,
        saved: BackfillStats,
        savedProgress: ImportProgress? = null,
        live: ImportLive.State? = null,
    ): BackfillStatus = when {
        state == WorkInfo.State.RUNNING || state == WorkInfo.State.ENQUEUED || state == WorkInfo.State.BLOCKED ->
            BackfillStatus(
                BackfillStatus.State.RUNNING,
                progress.toStatsOr(saved),
                // A read that runs now knows best, also when it has no count to show; else the job's last word, else the saved place.
                if (live?.active == true) live.progress else progress.toImportProgress() ?: savedProgress,
            )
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
