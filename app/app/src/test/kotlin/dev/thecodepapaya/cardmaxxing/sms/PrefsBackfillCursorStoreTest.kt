package dev.thecodepapaya.cardmaxxing.sms

import android.app.Application
import android.content.Context
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class PrefsBackfillCursorStoreTest {
    private val context: Context = RuntimeEnvironment.getApplication()

    @Test
    fun `failed rows come back in order, with and without a counted attempt`() {
        assertTrue(PrefsBackfillCursorStore(context).failedRows().isEmpty())
        val rows = listOf(FailedRow(80, 2, T0), FailedRow(3, 0, null), FailedRow(41, 1, T0.plusMillis(7)))
        PrefsBackfillCursorStore(context).setFailedRows(rows)
        assertEquals(rows, PrefsBackfillCursorStore(context).failedRows())
        PrefsBackfillCursorStore(context).setFailedRows(emptyList())
        assertTrue(PrefsBackfillCursorStore(context).failedRows().isEmpty())
    }

    @Test
    fun `a failed row saved by an older version is read again, with everything after it`() {
        context.getSharedPreferences("sms_backfill", Context.MODE_PRIVATE).edit()
            .putLong("last_row_id", 50).putLong("failed_row_id", 8).putInt("failed_attempts", 2).commit()
        val store = PrefsBackfillCursorStore(context)
        assertEquals(7L, store.lastRowId())
        store.setLastRowId(20)
        assertEquals(20L, store.lastRowId())
    }

    @Test
    fun `runs that only waited for the card list do not use up the retries`() {
        val store = PrefsBackfillCursorStore(context)
        for (run in 0..4) {
            assertEquals(0, store.countedAttempt(run))
            store.setWaited(run)
        }
        assertEquals(listOf(0, 1, 2, 3), (5..8).map { PrefsBackfillCursorStore(context).countedAttempt(it) })
        // New work starts at run 0 with a new count.
        assertEquals(listOf(0, 1), (0..1).map(store::countedAttempt))
    }

    @Test
    fun `a cursor from version 0_1_0 has no directory keys, so its inbox is read once more`() {
        // What 0.1.0 left after its import: the cursor at the end and the catalog's keys under the older name.
        context.getSharedPreferences("sms_backfill", Context.MODE_PRIVATE).edit()
            .putLong("last_row_id", 4_000).putBoolean("finished", true).putStringSet("sender_keys", setOf("NWBANK")).commit()
        val store = PrefsBackfillCursorStore(context)
        assertEquals(null, store.senderKeys())

        store.setSenderKeys(setOf("NWBANK", "TDWTRB"))
        assertEquals(setOf("NWBANK", "TDWTRB"), PrefsBackfillCursorStore(context).senderKeys())
        assertEquals(false, context.getSharedPreferences("sms_backfill", Context.MODE_PRIVATE).contains("sender_keys"))
    }

    @Test
    fun `the rules the inbox was read by are remembered across the process`() {
        assertEquals(null, PrefsBackfillCursorStore(context).rules())
        PrefsBackfillCursorStore(context).setRules("8 abc")
        assertEquals("8 abc", PrefsBackfillCursorStore(context).rules())
    }

    @Test
    fun `when the inbox was last read again is remembered`() {
        assertEquals(null, PrefsBackfillCursorStore(context).lastRereadAt())
        PrefsBackfillCursorStore(context).setLastRereadAt(T0)
        assertEquals(T0, PrefsBackfillCursorStore(context).lastRereadAt())
    }

    @Test
    fun `the read for learned senders waits for others and for a charger`() {
        val spec = SmsWork.readAgainRequest().workSpec
        assertEquals(InboxBackfill.REREAD_SPACING.toMillis(), spec.initialDelay)
        assertTrue(spec.constraints.requiresCharging())
    }

    @Test
    fun `reading again is remembered across the process`() {
        assertEquals(false, PrefsBackfillCursorStore(context).rereading())
        PrefsBackfillCursorStore(context).setRereading(true)
        assertTrue(PrefsBackfillCursorStore(context).rereading())
        PrefsBackfillCursorStore(context).setRereading(false)
        assertEquals(false, PrefsBackfillCursorStore(context).rereading())
    }
}
