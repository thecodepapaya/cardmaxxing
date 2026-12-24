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
}
