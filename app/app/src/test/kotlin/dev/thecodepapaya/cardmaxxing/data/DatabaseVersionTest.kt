package dev.thecodepapaya.cardmaxxing.data

import android.Manifest
import android.app.Application
import android.content.Context
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteDriver
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import androidx.work.Configuration
import androidx.work.CoroutineWorker
import androidx.work.WorkManager
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import androidx.work.impl.WorkManagerImpl
import dev.thecodepapaya.cardmaxxing.AppContainer
import dev.thecodepapaya.cardmaxxing.EmptyInbox
import dev.thecodepapaya.cardmaxxing.core.model.ParseStatus
import dev.thecodepapaya.cardmaxxing.pack.CurrentPack
import dev.thecodepapaya.cardmaxxing.pack.TestPacks
import dev.thecodepapaya.cardmaxxing.sms.BackfillStats
import dev.thecodepapaya.cardmaxxing.sms.FailedRow
import dev.thecodepapaya.cardmaxxing.sms.ImportProgress
import dev.thecodepapaya.cardmaxxing.sms.PrefsBackfillCursorStore
import dev.thecodepapaya.cardmaxxing.sms.SmsWork
import dev.thecodepapaya.cardmaxxing.sms.T0
import dev.thecodepapaya.cardmaxxing.sms.card
import dev.thecodepapaya.cardmaxxing.sms.rawSms
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import net.zetetic.database.sqlcipher.SQLiteNotADatabaseException
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowContentResolver

/**
 * An app updated in place over a database of another version (P102): the path of [DatabaseFactory] on a real file, but
 * for SQLCipher, which does not load on the JVM. The driver is the bundled SQLite.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class DatabaseVersionTest {
    private val app = RuntimeEnvironment.getApplication()
    private val file = app.getDatabasePath(AppDatabase.FILE_NAME)
    private val cursor = PrefsBackfillCursorStore(app)
    private val ui = app.getSharedPreferences("ui", Context.MODE_PRIVATE)

    @Before
    fun phone() {
        // Work is only queued here: a worker that never ends.
        val idle = object : WorkerFactory() {
            override fun createWorker(context: Context, name: String, params: WorkerParameters) = object : CoroutineWorker(context, params) {
                override suspend fun doWork(): Result = awaitCancellation()
            }
        }
        // One per test and not WorkManager.initialize, which works once per process and keeps the first test's jobs.
        WorkManagerImpl.setDelegate(WorkManagerImpl(app, Configuration.Builder().setWorkerFactory(idle).build()))
        shadowOf(app).grantPermissions(Manifest.permission.READ_SMS)
        ShadowContentResolver.registerProviderInternal("sms", EmptyInbox())
    }

    @After
    fun noWorkManager() = WorkManagerImpl.setDelegate(null)

    private fun container(driver: SQLiteDriver = BundledSQLiteDriver()) =
        AppContainer(app, CurrentPack(TestPacks.pack(3, TestPacks.parts()))) { DatabaseFactory.open(it, driver) }

    private fun importsQueued() = WorkManager.getInstance(app).getWorkInfosForUniqueWork(SmsWork.BACKFILL_WORK).get().size

    /** A phone whose import is done by today's rules, with a card, a message and an answer; then [change] is made to the file. */
    private fun usedPhone(vararg change: String) = runBlocking {
        ui.edit().putBoolean("onboarding_done", true).putString("theme_mode", "Light").commit()
        val before = container()
        assertTrue(before.sms!!.runBackfill({ false }, {}, {}).finished)
        before.data.instruments.insert(card("4821"))
        before.data.rawSms.insertIfAbsent(rawSms("raw-1", ParseStatus.PARSED))
        before.database.saidSpendDao().upsert(SaidSpendEntity("sms:raw-1:0", T0.toEpochMilli()))
        cursor.setLastRowId(900)
        cursor.setStats(BackfillStats(read = 900, accepted = 40, parsed = 30, queued = 2, finished = true, failed = 1, missed = 1))
        cursor.setProgress(ImportProgress(900, 900))
        cursor.setFailedRows(listOf(FailedRow(7, 1, T0)))
        cursor.setLastRereadAt(T0)
        before.database.close()
        BundledSQLiteDriver().open(file.path).let { db ->
            change.forEach(db::execSQL)
            db.close()
        }
    }

    private fun startsClean(vararg change: String) = runBlocking {
        usedPhone(*change)
        val after = container()
        after.warmUp()

        assertEquals(emptyList<Any>(), after.data.instruments.getAll())
        assertEquals(emptyList<Any>(), after.data.rawSms.getAll())
        assertEquals(emptyList<Any>(), after.data.events.getAll())
        assertNull("no sync is done: the next daily one fetches the pack again", after.data.syncState.lastDailySyncAt())

        assertEquals(0L, cursor.lastRowId())
        assertEquals(BackfillStats(), cursor.stats())
        assertNull(cursor.progress())
        assertTrue(cursor.failedRows().isEmpty())
        assertNull(cursor.lastRereadAt())
        assertNull(cursor.rules())
        assertEquals("the import is queued by itself", 1, importsQueued())
        assertTrue("onboarding is not shown again", ui.getBoolean("onboarding_done", false))
        assertEquals("Light", ui.getString("theme_mode", null))

        // The import reads from the first row to the end, and then nothing is owed any more.
        assertTrue(after.sms!!.runBackfill({ false }, {}, {}).finished)
        assertFalse(after.sms!!.mustReadAgain())

        // The new database is an ordinary one: the next start keeps what is in it.
        after.data.instruments.insert(card("1111"))
        after.database.close()
        assertEquals(1, container().data.instruments.getAll().size)
    }

    @Test
    fun `an older database starts clean and the inbox is read again`() =
        startsClean("ALTER TABLE instruments DROP COLUMN account_kind", "PRAGMA user_version = ${AppDatabase.VERSION - 1}")

    @Test
    fun `a newer database starts clean too`() =
        startsClean("ALTER TABLE instruments ADD COLUMN later TEXT", "PRAGMA user_version = ${AppDatabase.VERSION + 1}")

    @Test
    fun `a database of this version is kept with everything in it`() = runBlocking {
        usedPhone()
        val after = container()
        after.warmUp()
        assertEquals(1, after.data.instruments.getAll().size)
        assertEquals(1, after.data.rawSms.getAll().size)
        assertEquals(listOf("sms:raw-1:0"), after.database.saidSpendDao().observeIds().first())
        assertEquals(900L, cursor.lastRowId())
        assertEquals(0, importsQueued())
    }

    @Test
    fun `an import that was never started is not started by a clean start`() = runBlocking {
        container().run {
            data.instruments.insert(card("4821"))
            database.close()
        }
        BundledSQLiteDriver().open(file.path).let { db ->
            db.execSQL("PRAGMA user_version = ${AppDatabase.VERSION - 1}")
            db.close()
        }
        val after = container()
        after.warmUp()
        assertEquals(emptyList<Any>(), after.data.instruments.getAll())
        assertEquals("it waits for onboarding, as on a new phone", 0, importsQueued())
    }

    @Test
    fun `a file whose tables were never made starts clean once`() = startsClean("PRAGMA user_version = 0")

    @Test
    fun `a new phone keeps what its first start stored`() = runBlocking {
        assertFalse(file.exists())
        container().run {
            warmUp()
            data.instruments.insert(card("4821"))
            database.close()
        }
        val after = container()
        after.warmUp()
        assertEquals(1, after.data.instruments.getAll().size)
        assertFalse(cursor.everStarted())
        assertEquals(0, importsQueued())
    }

    @Test
    fun `a process killed after the cursor was emptied does both at the next start`() = runBlocking {
        usedPhone("PRAGMA user_version = ${AppDatabase.VERSION - 1}")
        cursor.forget()
        val after = container()
        after.warmUp()
        assertEquals(emptyList<Any>(), after.data.instruments.getAll())
        assertEquals(1, importsQueued())
    }

    @Test
    fun `a process killed after the new tables were made still queues the import and deletes nothing more`() = runBlocking {
        usedPhone("PRAGMA user_version = ${AppDatabase.VERSION - 1}")
        container().run {
            data.instruments.insert(card("1111"))
            database.close()
        }
        assertEquals(0, importsQueued())
        val after = container()
        after.warmUp()
        assertEquals(1, after.data.instruments.getAll().size)
        assertEquals(1, importsQueued())
    }

    @Test
    fun `the connection that reads the version is closed before the file is deleted`() {
        usedPhone("PRAGMA user_version = ${AppDatabase.VERSION - 1}")
        val closedWhileFileThere = mutableListOf<Boolean>()
        var opened = 0
        val watched = object : SQLiteDriver {
            override fun open(fileName: String): SQLiteConnection {
                opened++
                val real = BundledSQLiteDriver().open(fileName)
                return object : SQLiteConnection by real {
                    override fun close() {
                        real.close()
                        closedWhileFileThere += file.exists()
                    }
                }
            }
        }
        // Room opens its own connections only at the first query.
        DatabaseFactory.open(app, watched)
        assertEquals(1, opened)
        assertEquals(listOf(true), closedWhileFileThere)
        assertFalse(file.exists())
    }

    /** The first open fails with [failure], as SQLCipher's would; the ones after it work. */
    private fun failingOnce(failure: RuntimeException) = object : SQLiteDriver {
        private var failed = false
        override fun open(fileName: String): SQLiteConnection {
            if (!failed) {
                failed = true
                throw failure
            }
            return BundledSQLiteDriver().open(fileName)
        }
    }

    @Test
    fun `a file the key does not open starts clean`() = runBlocking {
        usedPhone()
        val after = container(failingOnce(SQLiteNotADatabaseException("file is not a database (code 26)")))
        after.warmUp()
        assertEquals(emptyList<Any>(), after.data.instruments.getAll())
        assertEquals(1, importsQueued())
    }

    @Test
    fun `any other failure to open deletes nothing and the next use works`() = runBlocking {
        usedPhone()
        val after = container(failingOnce(android.database.sqlite.SQLiteDiskIOException("disk I/O error")))
        assertNull(after.sms)
        assertEquals(900L, cursor.lastRowId())
        after.warmUp()
        assertEquals(1, after.data.instruments.getAll().size)
        assertEquals(0, importsQueued())
    }
}
