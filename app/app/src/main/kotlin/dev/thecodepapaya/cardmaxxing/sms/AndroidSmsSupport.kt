package dev.thecodepapaya.cardmaxxing.sms

import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.edit
import dev.thecodepapaya.cardmaxxing.R
import dev.thecodepapaya.cardmaxxing.core.model.Instrument
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentKind
import java.time.Instant

/**
 * Backfill cursor in SharedPreferences. Holds an inbox row id and counts only, nothing from any message, so it does
 * not need the encrypted database.
 */
class PrefsBackfillCursorStore(context: Context) : BackfillCursorStore {
    private val prefs: SharedPreferences = context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    override fun lastRowId(): Long {
        val row = prefs.getLong(K_ROW, 0L)
        // Older versions kept only the lowest failed row and moved past the others: read on from it.
        return if (prefs.contains(K_OLD_FAILED_ROW)) minOf(row, prefs.getLong(K_OLD_FAILED_ROW, 0L) - 1) else row
    }

    override fun setLastRowId(rowId: Long) {
        prefs.edit { putLong(K_ROW, rowId).remove(K_OLD_FAILED_ROW).remove(K_OLD_FAILED_ATTEMPTS) }
    }

    override fun stats(): BackfillStats = BackfillStats(
        read = prefs.getInt(K_READ, 0),
        accepted = prefs.getInt(K_ACCEPTED, 0),
        parsed = prefs.getInt(K_PARSED, 0),
        queued = prefs.getInt(K_QUEUED, 0),
        finished = prefs.getBoolean(K_FINISHED, false),
        failed = prefs.getInt(K_FAILED, 0),
        missed = prefs.getInt(K_MISSED, 0),
    )

    override fun setStats(stats: BackfillStats) {
        prefs.edit()
            .putInt(K_READ, stats.read)
            .putInt(K_ACCEPTED, stats.accepted)
            .putInt(K_PARSED, stats.parsed)
            .putInt(K_QUEUED, stats.queued)
            .putBoolean(K_FINISHED, stats.finished)
            .putInt(K_FAILED, stats.failed)
            .putInt(K_MISSED, stats.missed)
            .apply()
    }

    override fun progress(): ImportProgress? =
        prefs.getInt(K_TOTAL_ROWS, 0).takeIf { it > 0 }?.let { ImportProgress(prefs.getInt(K_DONE_ROWS, 0), it) }

    override fun setProgress(progress: ImportProgress?) {
        prefs.edit { putInt(K_DONE_ROWS, progress?.done ?: 0).putInt(K_TOTAL_ROWS, progress?.total ?: 0) }
    }

    override fun senderKeys(): Set<String>? = prefs.getStringSet(K_KEYS, null)?.toSet()

    override fun setSenderKeys(keys: Set<String>) {
        prefs.edit().putStringSet(K_KEYS, HashSet(keys)).remove(K_OLD_KEYS).apply()
    }

    override fun rereading(): Boolean = prefs.getBoolean(K_REREADING, false)

    override fun setRereading(rereading: Boolean) {
        prefs.edit { putBoolean(K_REREADING, rereading) }
    }

    override fun lastRereadAt(): Instant? = prefs.getLong(K_REREAD_AT, 0L).takeIf { it > 0 }?.let(Instant::ofEpochMilli)

    override fun setLastRereadAt(at: Instant) {
        prefs.edit { putLong(K_REREAD_AT, at.toEpochMilli()) }
    }

    override fun rules(): String? = prefs.getString(K_RULES, null)

    override fun setRules(rules: String) {
        prefs.edit { putString(K_RULES, rules) }
    }

    /** Stored as "row:attempts:millis" items joined by commas, in order; no millis when no attempt was counted yet. */
    override fun failedRows(): List<FailedRow> =
        prefs.getString(K_FAILED_ROWS, null).orEmpty().split(',').filter { it.isNotEmpty() }.map { item ->
            val (row, attempts, at) = item.split(':')
            FailedRow(row.toLong(), attempts.toInt(), at.toLongOrNull()?.let(Instant::ofEpochMilli))
        }

    override fun setFailedRows(rows: List<FailedRow>) {
        prefs.edit {
            putString(K_FAILED_ROWS, rows.joinToString(",") { "${it.rowId}:${it.attempts}:${it.lastAttemptAt?.toEpochMilli() ?: ""}" })
        }
    }

    /** The import worker's run number [runAttempt] (0 for the first) only waited, for example for the database to open, or was stopped by the system. */
    fun setWaited(runAttempt: Int) {
        prefs.edit { putInt(K_WAITED_RUNS, runAttempt + 1) }
    }

    /** [runAttempt] without the runs up to the last one that only waited or was stopped ([setWaited]). Run 0 starts a new count. */
    fun countedAttempt(runAttempt: Int): Int {
        if (runAttempt == 0) prefs.edit { remove(K_WAITED_RUNS) }
        return (runAttempt - prefs.getInt(K_WAITED_RUNS, 0)).coerceAtLeast(0)
    }

    /** True once a backfill has been started at least once (row cursor moved or a run finished). */
    fun everStarted(): Boolean = prefs.contains(K_ROW) || prefs.contains(K_FINISHED)

    /**
     * The database is deleted: nothing is read any more. That an import was once started stays known, so that the next app
     * start queues it again ([SmsModule.mustReadAgain]). Written at once, before the database goes.
     */
    fun forget() {
        val started = everStarted()
        prefs.edit(commit = true) {
            clear()
            if (started) putLong(K_ROW, 0L)
        }
    }

    private companion object {
        const val FILE = "sms_backfill"
        const val K_ROW = "last_row_id"
        const val K_READ = "read"
        const val K_ACCEPTED = "accepted"
        const val K_PARSED = "parsed"
        const val K_QUEUED = "queued"
        const val K_FINISHED = "finished"
        const val K_FAILED = "failed"
        const val K_MISSED = "missed"
        const val K_DONE_ROWS = "done_rows"
        const val K_TOTAL_ROWS = "total_rows"
        const val K_FAILED_ROWS = "failed_rows"
        const val K_OLD_FAILED_ROW = "failed_row_id"
        const val K_OLD_FAILED_ATTEMPTS = "failed_attempts"
        const val K_WAITED_RUNS = "waited_runs"
        /** "sender_keys" held the catalog's keys only, before P34; a cursor that has just that is read again once. */
        const val K_KEYS = "directory_keys"
        const val K_OLD_KEYS = "sender_keys"
        const val K_REREADING = "rereading"
        const val K_REREAD_AT = "reread_at"
        const val K_RULES = "rules"
    }
}

/**
 * Posts one notification asking the user to map a newly discovered card to a catalog product (D37). Bank accounts
 * need no mapping, so they are not announced. Without POST_NOTIFICATIONS nothing is shown; the cards screen still
 * lists unmapped cards.
 */
class NotificationInstrumentNotifier(context: Context) : NewInstrumentNotifier {
    private val context = context.applicationContext

    @SuppressLint("MissingPermission") // checked through SmsPermissions.canNotify
    override fun onDiscovered(instrument: Instrument) {
        if (!instrument.isCard || instrument.productId != null) return
        if (!SmsPermissions.canNotify(context)) return
        ensureChannel()
        val pending = openAppIntent(context, requestCode = 0, open = OPEN_CARDS)
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_brand_mark)
            .setContentTitle(title(instrument))
            .setContentText(TEXT)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setAutoCancel(true)
            .apply { if (pending != null) setContentIntent(pending) }
            .build()
        try {
            NotificationManagerCompat.from(context).notify(instrument.id.value, NOTIFICATION_ID, notification)
        } catch (_: SecurityException) {
            // Permission revoked between the check and the call.
        }
    }

    /** Creating a channel that exists updates its name and description, so older installs get today's wording too. */
    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "New cards", NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = "Tells you when we find a card in your bank SMS"
            },
        )
    }

    companion object {
        const val CHANNEL_ID = "sms.new_instruments"
        private const val NOTIFICATION_ID = 1001

        internal const val TEXT = "Tap to see its benefits."

        internal fun title(instrument: Instrument): String {
            val kind = if (instrument.kind == InstrumentKind.CREDIT_CARD) "credit card" else "debit card"
            return "New $kind found, ending ${instrument.last4}"
        }

        /** Intent extra MainActivity reads to open the cards screen (shell/LaunchTarget.kt). */
        const val EXTRA_OPEN = "dev.thecodepapaya.cardmaxxing.open"
        const val OPEN_CARDS = "cards"
    }
}
