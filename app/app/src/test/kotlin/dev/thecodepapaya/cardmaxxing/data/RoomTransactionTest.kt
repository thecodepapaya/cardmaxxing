package dev.thecodepapaya.cardmaxxing.data

import android.content.ContextWrapper
import androidx.room3.Room
import androidx.room3.withWriteTransaction
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteDriver
import androidx.sqlite.SQLiteStatement
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.driver.bundled.SQLITE_OPEN_CREATE
import androidx.sqlite.driver.bundled.SQLITE_OPEN_FULLMUTEX
import androidx.sqlite.driver.bundled.SQLITE_OPEN_READWRITE
import androidx.sqlite.execSQL
import dev.thecodepapaya.cardmaxxing.net.Fixtures
import dev.thecodepapaya.cardmaxxing.net.RepositoryCatalogStore
import dev.thecodepapaya.cardmaxxing.net.RepositoryTemplateStore
import dev.thecodepapaya.cardmaxxing.sms.RepositoryPipelineTemplateStore
import dev.thecodepapaya.cardmaxxing.sms.RepositoryRawSmsStore
import dev.thecodepapaya.cardmaxxing.sms.T0
import dev.thecodepapaya.cardmaxxing.sms.card
import dev.thecodepapaya.cardmaxxing.sms.rawSms
import dev.thecodepapaya.cardmaxxing.sms.reviewItem
import dev.thecodepapaya.cardmaxxing.sms.spendTemplate
import dev.thecodepapaya.cardmaxxing.ui.preview.FakeData
import dev.thecodepapaya.cardmaxxing.ui.source.RepositoryUiStore
import dev.thecodepapaya.cardmaxxing.core.model.EventId
import dev.thecodepapaya.cardmaxxing.core.model.EventSource
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentId
import dev.thecodepapaya.cardmaxxing.core.model.Paise
import dev.thecodepapaya.cardmaxxing.core.model.ParseStatus
import dev.thecodepapaya.cardmaxxing.core.model.ParserVersion
import dev.thecodepapaya.cardmaxxing.core.model.Rail
import dev.thecodepapaya.cardmaxxing.core.model.RawSmsId
import dev.thecodepapaya.cardmaxxing.core.model.ReviewReason
import dev.thecodepapaya.cardmaxxing.core.model.ReviewResolution
import dev.thecodepapaya.cardmaxxing.core.model.Spend
import dev.thecodepapaya.cardmaxxing.core.model.TemplateLocalState
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/**
 * The two-step writes nest a repository's own write transaction (and every DAO write, which Room runs in a
 * transaction of its own) inside an outer one. Room 3.0.3 supports that on both of its connection paths:
 *
 * - drivers without their own pool (here the bundled SQLite driver) go through Room's pool, which turns a nested
 *   transaction into a SAVEPOINT on the same connection;
 * - drivers that pool connections themselves, as SQLCipher's SQLCipherDriver does (hasConnectionPool() is true), go
 *   through Room's pass-through connection, which counts the nesting and sends BEGIN/END/ROLLBACK for each level.
 *   SQLCipher hands those to its SQLiteSession, which nests them like the Android framework does: only the
 *   outermost level commits, and a failed inner level rolls the whole transaction back. [SessionNestingDriver]
 *   reproduces that so this test runs the pass-through path too; the real SQLCipher library needs a device.
 *
 * Every call site is run on both paths: it commits as a whole, and a failure inside the inner step undoes the
 * outer step's earlier write as well. Synthetic data only.
 */
@RunWith(Parameterized::class)
class RoomTransactionTest(private val path: String) {
    companion object {
        @JvmStatic
        @Parameterized.Parameters(name = "{0}")
        fun paths() = listOf("room-pool", "driver-pool")
    }

    /** A file, as on the phone: a driver that pools its own connections opens more than one. */
    private val file = File.createTempFile("cardmaxxing-tx", ".db").also { it.delete() }
    private val db: AppDatabase = Room.databaseBuilder(ContextWrapper(null), AppDatabase::class.java, file.absolutePath)
        .setDriver(if (path == "driver-pool") SessionNestingDriver(BundledSQLiteDriver()) else BundledSQLiteDriver())
        .setQueryCoroutineContext(Dispatchers.IO)
        .build()

    @After
    fun close() {
        db.close()
        listOf("", "-wal", "-shm", "-journal").forEach { File(file.absolutePath + it).delete() }
    }
    private val data = DataModule(db)
    private val instrument = card()
    private val pv = ParserVersion(1, 11)

    private fun spend(raw: String, instrumentId: InstrumentId = instrument.id) = Spend(
        EventId("sms:$raw:0"), instrumentId, T0, EventSource.Sms(RawSmsId(raw), pv), Paise(1_000), Rail.CARD,
        "SAMPLE STORE", "sample store", null, null, null,
    )

    private fun <T> run(block: suspend () -> T): T = runBlocking { block() }

    @Test
    fun parsingAMessageWritesTheMessageItsEventsAndTheResolvedReviewTogether() = run {
        data.instruments.insert(instrument)
        val store = RepositoryRawSmsStore(data)
        val raw = rawSms("m1", ParseStatus.IN_REVIEW)
        store.insertPending(raw)
        store.saveQueued(raw, reviewItem("m1", ReviewReason.AWAITING_UPLOAD_CONSENT))
        assertEquals(1, data.reviewQueue.get(RawSmsId("m1"))?.attempts)

        val resolved = reviewItem("m1", ReviewReason.AWAITING_UPLOAD_CONSENT).copy(resolvedAt = T0, resolution = ReviewResolution.PARSED_BY_NEW_TEMPLATE)
        store.saveParsed(raw.copy(status = ParseStatus.PARSED), listOf(spend("m1")), resolved)

        assertEquals(ParseStatus.PARSED, data.rawSms.get(RawSmsId("m1"))?.status)
        assertEquals(listOf(EventId("sms:m1:0")), data.events.forRawSms(RawSmsId("m1")).map { it.id })
        assertNotNull(data.reviewQueue.get(RawSmsId("m1"))?.resolvedAt)
    }

    @Test
    fun aFailureInTheInnerStepUndoesTheWholeParse() = run {
        data.instruments.insert(instrument)
        val store = RepositoryRawSmsStore(data)
        val raw = rawSms("m2", ParseStatus.PENDING)
        store.insertPending(raw)
        try {
            // The event names an instrument that does not exist: the events foreign key fails inside
            // replaceForRawSms, after the outer transaction already updated the message.
            store.saveParsed(raw.copy(status = ParseStatus.PARSED), listOf(spend("m2", InstrumentId("no-such-card"))), null)
            fail("a broken foreign key was stored")
        } catch (expected: Exception) {
        }
        assertEquals(ParseStatus.PENDING, data.rawSms.get(RawSmsId("m2"))?.status)
        assertTrue(data.events.forRawSms(RawSmsId("m2")).isEmpty())
    }

    @Test
    fun anOuterFailureAfterACompletedInnerTransactionUndoesTheInnerWork() = run {
        data.instruments.insert(instrument)
        data.rawSms.insertIfAbsent(rawSms("m3", ParseStatus.PENDING))
        try {
            db.withWriteTransaction {
                data.events.replaceForRawSms(RawSmsId("m3"), listOf(spend("m3")))
                data.reviewQueue.enqueue(reviewItem("m3", ReviewReason.BACKEND_UNAVAILABLE))
                error("fails after both inner transactions completed")
            }
        } catch (expected: IllegalStateException) {
        }
        assertTrue(data.events.forRawSms(RawSmsId("m3")).isEmpty())
        assertNull(data.reviewQueue.get(RawSmsId("m3")))
    }

    @Test
    fun changingAReviewReasonKeepsItsAttemptsInOneTransaction() = run {
        data.rawSms.insertIfAbsent(rawSms("m4", ParseStatus.IN_REVIEW))
        data.reviewQueue.enqueue(reviewItem("m4", ReviewReason.AWAITING_UPLOAD_CONSENT, attempts = 3))
        val ui = RepositoryUiStore(data)
        ui.setReviewReason(RawSmsId("m4"), ReviewReason.UPLOAD_DECLINED)
        val item = data.reviewQueue.get(RawSmsId("m4"))!!
        assertEquals(ReviewReason.UPLOAD_DECLINED, item.reason)
        assertEquals(3, item.attempts)

        ui.dismiss(RawSmsId("m4"), T0.plusSeconds(60))
        assertEquals(ReviewResolution.DISMISSED, data.reviewQueue.get(RawSmsId("m4"))?.resolution)
        assertEquals(ParseStatus.DISMISSED, data.rawSms.get(RawSmsId("m4"))?.status)
    }

    @Test
    fun catalogInstallAndTemplateWritesCommitWithTheirVersions() = run {
        val catalog = RepositoryCatalogStore(data)
        catalog.install(Fixtures.snapshotBytes, Fixtures.envelope, FakeData.catalog.copy(snapshotVersion = 7), T0)
        assertEquals(7L, data.syncState.catalogVersion())
        assertEquals(Fixtures.envelope.snapshotVersion, data.catalog.active()?.version)

        RepositoryTemplateStore(data).apply(listOf(spendTemplate()), datasetVersion = 11, now = T0)
        assertEquals(11L, data.syncState.templateSetVersion())
        assertEquals(1, data.templates.all().size)

        val direct = spendTemplate(id = "gen-direct-1")
        RepositoryPipelineTemplateStore(data).saveDirect(direct, TemplateLocalState(direct.id, T0, T0.plusSeconds(5)))
        val stored = data.templates.get(direct.id)!!
        assertEquals(T0.plusSeconds(5), stored.state.lastMatchedAt)
        assertEquals(11L, data.syncState.templateSetVersion())
    }

    @Test
    fun theDriverPoolPathReallyNestsWhereThisTestSaysItDoes() = run {
        if (path != "driver-pool") return@run
        val probeFile = File.createTempFile("cardmaxxing-probe", ".db").also { it.delete() }
        val driver = SessionNestingDriver(BundledSQLiteDriver())
        val probe = Room.databaseBuilder(ContextWrapper(null), AppDatabase::class.java, probeFile.absolutePath)
            .setDriver(driver).setQueryCoroutineContext(Dispatchers.IO).build()
        probe.withWriteTransaction { DataModule(probe).syncState.setCatalogVersion(1) }
        assertTrue("Room sent a nested BEGIN for the DAO write", driver.maxDepth >= 2)
        probe.close()
        listOf("", "-wal", "-shm", "-journal").forEach { File(probeFile.absolutePath + it).delete() }
    }
}

/**
 * A driver that pools its own connections, like SQLCipherDriver, and nests BEGIN/END/ROLLBACK the way SQLCipher's
 * SQLiteSession (and the Android framework) does: only the outermost BEGIN and END reach SQLite, and a level that
 * rolls back makes the outermost END roll back too.
 */
private class SessionNestingDriver(private val delegate: BundledSQLiteDriver) : SQLiteDriver {
    @Volatile
    var maxDepth = 0

    override val hasConnectionPool: Boolean get() = true

    // Room shares a pass-through connection between threads (SQLCipher's is thread-safe), so serialise this one.
    override fun open(fileName: String): SQLiteConnection =
        Connection(delegate.open(fileName, SQLITE_OPEN_READWRITE or SQLITE_OPEN_CREATE or SQLITE_OPEN_FULLMUTEX))

    private inner class Connection(private val c: SQLiteConnection) : SQLiteConnection {
        private var depth = 0
        private var failed = false

        override fun inTransaction(): Boolean = depth > 0

        override fun prepare(sql: String): SQLiteStatement {
            val s = sql.trim().uppercase()
            return when {
                s.startsWith("BEGIN") -> Control(this) {
                    if (depth == 0) c.execSQL("BEGIN IMMEDIATE TRANSACTION")
                    depth++
                    maxDepth = maxOf(maxDepth, depth)
                }
                s.startsWith("END") || s.startsWith("COMMIT") -> Control(this) { end(success = true) }
                s.startsWith("ROLLBACK") && " TO " !in s -> Control(this) { end(success = false) }
                else -> c.prepare(sql)
            }
        }

        private fun end(success: Boolean) {
            check(depth > 0) { "not in a transaction" }
            if (!success) failed = true
            depth--
            if (depth == 0) {
                c.execSQL(if (failed) "ROLLBACK" else "COMMIT")
                failed = false
            }
        }

        override fun close() = c.close()
    }

    /** A transaction-control statement: runs [action] on step(), returns no rows. */
    private class Control(private val lock: Any, private val action: () -> Unit) : SQLiteStatement {
        override fun step(): Boolean {
            synchronized(lock) { action() }
            return false
        }
        override fun bindBlob(index: Int, value: ByteArray) = unsupported()
        override fun bindDouble(index: Int, value: Double) = unsupported()
        override fun bindLong(index: Int, value: Long) = unsupported()
        override fun bindText(index: Int, value: String) = unsupported()
        override fun bindNull(index: Int) = unsupported()
        override fun getBlob(index: Int): ByteArray = unsupported()
        override fun getDouble(index: Int): Double = unsupported()
        override fun getLong(index: Int): Long = unsupported()
        override fun getText(index: Int): String = unsupported()
        override fun isNull(index: Int): Boolean = unsupported()
        override fun getColumnCount(): Int = 0
        override fun getColumnName(index: Int): String = unsupported()
        override fun getColumnType(index: Int): Int = unsupported()
        override fun reset() = Unit
        override fun clearBindings() = Unit
        override fun close() = Unit
        private fun unsupported(): Nothing = throw UnsupportedOperationException("transaction control statement")
    }
}
