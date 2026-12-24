package dev.thecodepapaya.cardmaxxing.sms

import android.annotation.SuppressLint
import android.app.ActivityManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.work.ForegroundInfo
import dev.thecodepapaya.cardmaxxing.R
import dev.thecodepapaya.cardmaxxing.ui.format.Format
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** How far reading past messages has got: inbox rows up to the cursor, out of all inbox rows when the run started. */
data class ImportProgress(val done: Int, val total: Int)

/** What the import is doing, for the wording of its notification. Never anything from a message. */
enum class ImportPhase {
    /** The app is on screen and the list of cards is still downloading: reading starts in a moment, with or without it. */
    GETTING_READY,
    READING,
}

/**
 * How far the inbox read that is running now has got, whoever started it: the import's own job or the charging batch.
 * The import's job follows it while it waits for the inbox, and the setup screen shows it in place of the job's own
 * numbers ([SmsWork.observeBackfill]). Counts only. Shown at most once in [intervalMs], except where a caller says [show] now.
 */
class ImportLive(intervalMs: Long = InboxBackfillWorker.PROGRESS_MS, now: () -> Long = SystemClock::elapsedRealtime) {
    /** [progress] is null while a read runs that has no count to show. Only meaningful while [active]. */
    data class State(val active: Boolean, val progress: ImportProgress?)

    private val due = Throttle(intervalMs, now)
    private val current = MutableStateFlow(State(active = false, progress = null))
    val state: StateFlow<State> = current

    fun show(progress: ImportProgress?, now: Boolean = false) {
        if (now || due.ready()) current.value = State(true, progress)
    }

    /** The read ended or stopped: what it showed last is no longer how far reading is. */
    fun end() {
        current.value = State(false, null)
    }

    companion object {
        /** The one the app's own import publishes to and its screens read. */
        val shared = ImportLive()
    }
}

/**
 * The notification Android shows while past messages are being read (ui-design.md, "Reading past messages"). It holds
 * counts only: nothing from any message, and no sender, amount or card.
 */
class ImportNotification(context: Context) {
    private val context = context.applicationContext
    private val manager: NotificationManager? = this.context.getSystemService(NotificationManager::class.java)

    /** Whether the last [update] could show anything. Permission may be granted while the import runs. */
    private var couldNotify = SmsPermissions.canNotify(this.context)

    /** What [build], [foregroundInfo] and [update] say next. Set by the import's job, read on its thread. */
    @Volatile
    var phase: ImportPhase = ImportPhase.READING

    fun build(progress: ImportProgress?): Notification {
        ensureChannel()
        val counted = progress.takeIf { phase == ImportPhase.READING }
        return NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_brand_mark)
            .setContentTitle(TITLE)
            .setContentText(text(counted, phase))
            .setProgress(counted?.total ?: 0, counted?.done ?: 0, counted == null)
            .setContentIntent(openAppIntent(context, REQUEST_CODE))
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setOngoing(true)
            .setSilent(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .build()
    }

    fun foregroundInfo(progress: ImportProgress?): ForegroundInfo =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(NOTIFICATION_ID, build(progress), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            ForegroundInfo(NOTIFICATION_ID, build(progress))
        }

    /**
     * New counts in the notification the foreground service already shows. Once the user has swiped it away (Android 14
     * allows that) it stays away; when notifications were only allowed a moment ago it appears, if the import is [active]
     * in the foreground and so will take it down again.
     */
    @SuppressLint("MissingPermission") // checked through SmsPermissions.canNotify
    fun update(progress: ImportProgress?, active: Boolean) {
        val can = SmsPermissions.canNotify(context)
        val justAllowed = can && !couldNotify
        couldNotify = can
        if (!can || !(active && justAllowed || isShowing())) return
        try {
            NotificationManagerCompat.from(context).notify(NOTIFICATION_ID, build(progress))
        } catch (_: SecurityException) {
            // Permission revoked between the check and the call.
        }
    }

    private fun isShowing(): Boolean = manager?.activeNotifications.orEmpty().any { it.id == NOTIFICATION_ID }

    private fun ensureChannel() {
        manager?.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Reading past messages", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Shows how far we are while we read your past bank messages"
                setShowBadge(false)
            },
        )
    }

    companion object {
        const val CHANNEL_ID = "sms.import"
        const val NOTIFICATION_ID = 1002

        /** Its own: extras do not tell PendingIntents apart, and the new-card notification uses 0. */
        private const val REQUEST_CODE = 1

        internal const val TITLE = "Finding your spending"

        internal const val GETTING_READY = "Getting ready to read your bank messages"

        /** No count yet, or none to show: the inbox is not counted, or is being gone over once more at the end. */
        internal const val READING = "Reading your bank messages"

        internal fun text(progress: ImportProgress?, phase: ImportPhase = ImportPhase.READING): String = when {
            phase == ImportPhase.GETTING_READY -> GETTING_READY
            progress != null -> Format.messagesRead(progress.done, progress.total)
            else -> READING
        }
    }
}

/**
 * Keeps the import in the foreground, so closing the app does not end it. [start] is `setForeground` and [update]
 * changes the notification afterwards.
 *
 * [allowed] is asked first and not only the exception caught: when Android refuses, WorkManager has already marked the job
 * as a foreground one, holds a wake lock for it and ignores the system's requests to stop it. A run that is not allowed
 * stays an ordinary job, and [show] tries again each time, so it moves to the foreground once the app is on screen. It still
 * passes on the counts: after a crash Android brings the service and its notification back by itself, before the job runs again.
 */
internal class ImportForeground(
    private val allowed: () -> Boolean,
    private val start: suspend (ImportProgress?) -> Unit,
    private val update: (progress: ImportProgress?, active: Boolean) -> Unit,
) {
    var active = false
        private set

    suspend fun show(progress: ImportProgress?) {
        if (active || !allowed()) return update(progress, active)
        active = try {
            start(progress)
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // ForegroundServiceStartNotAllowedException on Android 12+, or a type or permission the system rejects.
            Log.w("InboxBackfill", "import stays in the background: ${e.javaClass.simpleName}")
            false
        }
    }

    companion object {
        /** Android 12+ lets an app start a foreground service only while it is on screen (with exceptions not relied on here). */
        fun allowedNow(sdk: Int = Build.VERSION.SDK_INT, importance: () -> Int = ::processImportance): Boolean =
            sdk < Build.VERSION_CODES.S || importance() == ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND

        private fun processImportance(): Int =
            ActivityManager.RunningAppProcessInfo().also(ActivityManager::getMyMemoryState).importance
    }
}

/** Lets through at most one call in [intervalMs]; the import handles far more messages a second than are worth showing. */
internal class Throttle(private val intervalMs: Long, private val now: () -> Long) {
    private var last: Long? = null

    fun ready(): Boolean {
        val t = now()
        if (last?.let { t - it < intervalMs } == true) return false
        last = t
        return true
    }
}

/** Opens the app as the launcher does, at whatever was open; [open] asks for a screen ([NotificationInstrumentNotifier.EXTRA_OPEN]). */
internal fun openAppIntent(context: Context, requestCode: Int, open: String? = null): PendingIntent? {
    val launch = context.packageManager.getLaunchIntentForPackage(context.packageName) ?: return null
    launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
    if (open != null) launch.putExtra(NotificationInstrumentNotifier.EXTRA_OPEN, open)
    return PendingIntent.getActivity(context, requestCode, launch, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
}
