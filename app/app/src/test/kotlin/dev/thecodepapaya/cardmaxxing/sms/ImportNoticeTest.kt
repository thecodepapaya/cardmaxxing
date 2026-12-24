package dev.thecodepapaya.cardmaxxing.sms

import android.Manifest
import android.app.ActivityManager.RunningAppProcessInfo
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.WorkInfo
import dev.thecodepapaya.cardmaxxing.sms.SmsWork.backfillStatus
import dev.thecodepapaya.cardmaxxing.ui.source.AndroidUiHooks.Companion.toProgress
import dev.thecodepapaya.cardmaxxing.ui.source.BackfillProgress
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The first import as a foreground job: its notification, when it may be in the foreground, and how it is scheduled. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class ImportNoticeTest {
    private val app: Application = RuntimeEnvironment.getApplication()
    private val manager = app.getSystemService(NotificationManager::class.java)
    private val some = ImportProgress(1_240, 3_800)

    private fun Notification.text(key: String) = extras.getCharSequence(key)?.toString()
    private fun shown() = manager.activeNotifications.single { it.id == ImportNotification.NOTIFICATION_ID }.notification

    // ---------------------------------------------------------------- the notification

    @Test
    fun `it says how far reading is, with a bar`() {
        val n = ImportNotification(app).build(some)
        assertEquals("Finding your spending", n.text(Notification.EXTRA_TITLE))
        assertEquals("Read 1,240 of 3,800 messages", n.text(Notification.EXTRA_TEXT))
        assertEquals(3_800, n.extras.getInt(Notification.EXTRA_PROGRESS_MAX))
        assertEquals(1_240, n.extras.getInt(Notification.EXTRA_PROGRESS))
        assertFalse(n.extras.getBoolean(Notification.EXTRA_PROGRESS_INDETERMINATE))
        assertTrue(n.flags and Notification.FLAG_ONGOING_EVENT != 0)
        // Nothing else that a lock screen could show.
        assertNull(n.text(Notification.EXTRA_SUB_TEXT))
        assertNull(n.text(Notification.EXTRA_BIG_TEXT))
        assertNull(n.tickerText)
    }

    @Test
    fun `before the messages are counted the bar only moves`() {
        val n = ImportNotification(app).build(null)
        assertEquals("Reading your bank messages", n.text(Notification.EXTRA_TEXT))
        assertTrue(n.extras.getBoolean(Notification.EXTRA_PROGRESS_INDETERMINATE))
    }

    @Test
    fun `while it waits for the card list it does not claim to be reading, and shows no count`() {
        val notification = ImportNotification(app)
        notification.phase = ImportPhase.GETTING_READY
        val n = notification.build(some)
        assertEquals(ImportNotification.GETTING_READY, n.text(Notification.EXTRA_TEXT))
        assertFalse(n.text(Notification.EXTRA_TEXT)!!.contains("Read "))
        assertTrue(n.extras.getBoolean(Notification.EXTRA_PROGRESS_INDETERMINATE))
        notification.phase = ImportPhase.READING
        assertEquals(ImportNotification.text(some), notification.build(some).text(Notification.EXTRA_TEXT))
    }

    @Test
    fun `its channel is quiet and has no badge`() {
        ImportNotification(app).build(some)
        val channel = manager.getNotificationChannel(ImportNotification.CHANNEL_ID)
        assertEquals(NotificationManager.IMPORTANCE_LOW, channel.importance)
        assertFalse(channel.canShowBadge())
        assertNotEquals(NotificationInstrumentNotifier.CHANNEL_ID, ImportNotification.CHANNEL_ID)
    }

    @Test
    fun `a tap opens the app without sending the new-card notification elsewhere`() {
        shadowOf(app.packageManager).run {
            val main = android.content.ComponentName(app, "dev.thecodepapaya.cardmaxxing.MainActivity")
            addActivityIfNotPresent(main)
            addIntentFilterForActivity(
                main,
                android.content.IntentFilter(android.content.Intent.ACTION_MAIN).apply { addCategory(android.content.Intent.CATEGORY_LAUNCHER) },
            )
        }
        val cards = openAppIntent(app, 0, NotificationInstrumentNotifier.OPEN_CARDS)!!
        val import = ImportNotification(app).build(some).contentIntent!!
        fun target(p: android.app.PendingIntent) = shadowOf(p).savedIntent.getStringExtra(NotificationInstrumentNotifier.EXTRA_OPEN)
        assertNull(target(import))
        assertEquals(NotificationInstrumentNotifier.OPEN_CARDS, target(cards))
    }

    @Test
    fun `the service type is dataSync, declared with its permissions`() {
        assertEquals(ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC, ImportNotification(app).foregroundInfo(some).foregroundServiceType)
        val info = app.packageManager.getPackageInfo(app.packageName, PackageManager.GET_SERVICES or PackageManager.GET_PERMISSIONS)
        val service = info.services!!.single { it.name == "androidx.work.impl.foreground.SystemForegroundService" }
        assertEquals(ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC, service.foregroundServiceType)
        assertTrue(
            info.requestedPermissions!!.toList()
                .containsAll(listOf(Manifest.permission.FOREGROUND_SERVICE, Manifest.permission.FOREGROUND_SERVICE_DATA_SYNC)),
        )
    }

    @Test
    fun `updates change the notification, but one swiped away stays away`() {
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val notice = ImportNotification(app)
        manager.notify(ImportNotification.NOTIFICATION_ID, notice.build(null)) // as the foreground service does
        notice.update(some, active = false)
        assertEquals("Read 1,240 of 3,800 messages", shown().text(Notification.EXTRA_TEXT))
        manager.cancel(ImportNotification.NOTIFICATION_ID)
        notice.update(some, active = true)
        assertEquals(0, manager.activeNotifications.size)
    }

    @Test
    fun `without permission nothing is posted, and it appears once that is given`() {
        shadowOf(app).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val notice = ImportNotification(app)
        notice.update(some, active = true)
        assertEquals(0, manager.activeNotifications.size)
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        notice.update(some, active = true)
        assertEquals("Read 1,240 of 3,800 messages", shown().text(Notification.EXTRA_TEXT))
    }

    // ---------------------------------------------------------------- foreground or not

    @Test
    fun `Android 12 and later allow it only while the app is on screen`() {
        assertTrue(ImportForeground.allowedNow(30) { RunningAppProcessInfo.IMPORTANCE_CACHED })
        assertTrue(ImportForeground.allowedNow(31) { RunningAppProcessInfo.IMPORTANCE_FOREGROUND })
        // What an expedited job in the background has.
        assertFalse(ImportForeground.allowedNow(31) { RunningAppProcessInfo.IMPORTANCE_FOREGROUND_SERVICE })
        assertFalse(ImportForeground.allowedNow(37) { RunningAppProcessInfo.IMPORTANCE_CACHED })
    }

    @Test
    fun `in the background it is not asked for, and it moves to the foreground once the app is on screen`() = runTest {
        var visible = false
        val log = mutableListOf<String>()
        val f = ImportForeground({ visible }, { log += "start ${it?.done}" }, { p, active -> log += "update ${p?.done} $active" })
        f.show(null)
        assertFalse(f.active)
        visible = true
        f.show(some)
        visible = false // The user leaves again: it stays in the foreground.
        f.show(some.copy(done = 1_300))
        assertTrue(f.active)
        assertEquals(listOf("update null false", "start 1240", "update 1300 true"), log)
    }

    @Test
    fun `a refused start is not an error, a cancelled one still cancels`() = runTest {
        for (e in listOf(android.app.ForegroundServiceStartNotAllowedException("no"), SecurityException("no"))) {
            val f = ImportForeground({ true }, { throw e }, { _, _ -> error("not in the foreground") })
            f.show(some)
            assertFalse(f.active)
        }
        val stopped = ImportForeground({ true }, { throw CancellationException("stopped") }, { _, _ -> })
        assertTrue(runCatching { stopped.show(some) }.exceptionOrNull() is CancellationException)
    }

    @Test
    fun `a foreground run waits for the card list, a background one leaves it to a retry`() = runTest {
        var calls = 0
        assertEquals("ready", InboxBackfillWorker.whenReady({ true }) { if (++calls < 4) null else "ready" })
        assertEquals(3 * InboxBackfillWorker.READY_POLL_MS, currentTime)
        calls = 0
        assertNull(InboxBackfillWorker.whenReady<String>({ false }) { calls++; null })
        assertEquals(1, calls)
        val before = currentTime
        assertNull(InboxBackfillWorker.whenReady<String>({ true }) { null })
        assertEquals(120_000L, currentTime - before)
    }

    // ---------------------------------------------------------------- scheduling and progress

    @Test
    fun `the import starts at once and waits for no charger, battery or network`() {
        val spec = SmsWork.backfillRequest().workSpec
        assertTrue(spec.expedited)
        assertFalse(spec.constraints.requiresCharging())
        assertFalse(spec.constraints.requiresBatteryNotLow())
        assertFalse(spec.constraints.requiresDeviceIdle())
        assertEquals(NetworkType.NOT_REQUIRED, spec.constraints.requiredNetworkType)
    }

    @Test
    fun `coming back leaves a running import alone, only Try again replaces it`() {
        assertEquals(ExistingWorkPolicy.KEEP, SmsWork.backfillPolicy(again = false))
        assertEquals(ExistingWorkPolicy.REPLACE, SmsWork.backfillPolicy(again = true))
    }

    @Test
    fun `runs that only waited do not push the next try out to hours`() {
        val spec = SmsWork.backfillRequest().workSpec
        assertEquals(androidx.work.BackoffPolicy.LINEAR, spec.backoffPolicy)
        assertEquals(60_000L, spec.backoffDelayDuration)
    }

    @Test
    fun `a re-parse names the senders of the new templates, or none when there are too many to pass`() {
        val named = SmsWork.reparseData(listOf("NWBANK", "TDWTRB", "NWBANK"))
        assertTrue(named.getBoolean(SmsBatchWorker.KEY_REPARSE, false))
        assertEquals(listOf("NWBANK", "TDWTRB"), named.getStringArray(SmsBatchWorker.KEY_REPARSE_SENDERS)!!.toList())
        assertNull(SmsWork.reparseData(null).getStringArray(SmsBatchWorker.KEY_REPARSE_SENDERS))
        val many = SmsWork.reparseData((1..SmsWork.MAX_REPARSE_SENDERS + 1).map { "KEY$it" })
        assertTrue(many.getBoolean(SmsBatchWorker.KEY_REPARSE, false))
        assertNull("every structural parse is tried instead", many.getStringArray(SmsBatchWorker.KEY_REPARSE_SENDERS))
    }

    @Test
    fun `progress is let through at most once per interval`() {
        var now = 10_000L
        val t = Throttle(500) { now }
        assertTrue(t.ready())
        now += 499
        assertFalse(t.ready())
        now += 1
        assertTrue(t.ready())
        assertFalse(t.ready())
    }

    @Test
    fun `the app shows the job's progress, or the saved place until the job reports`() {
        val saved = BackfillStats(read = 9_000)
        fun progress(data: androidx.work.Data, place: ImportProgress?) =
            backfillStatus(WorkInfo.State.ENQUEUED, data, saved, place).toProgress()
        assertEquals(BackfillProgress.Running(1_240, 3_800), progress(saved.toData(some), ImportProgress(1_200, 3_800)))
        assertEquals(BackfillProgress.Running(1_200, 3_800), progress(androidx.work.Data.EMPTY, ImportProgress(1_200, 3_800)))
        assertEquals(BackfillProgress.Running(9_000, null), progress(androidx.work.Data.EMPTY, null))
    }

    @Test
    fun `the saved place survives the process`() {
        assertNull(PrefsBackfillCursorStore(app).progress())
        PrefsBackfillCursorStore(app).setProgress(some)
        assertEquals(some, PrefsBackfillCursorStore(app).progress())
        PrefsBackfillCursorStore(app).setProgress(null)
        assertNull(PrefsBackfillCursorStore(app).progress())
    }
}
