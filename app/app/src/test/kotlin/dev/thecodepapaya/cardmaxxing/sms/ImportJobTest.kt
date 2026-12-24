package dev.thecodepapaya.cardmaxxing.sms

import android.app.Application
import androidx.work.Data
import androidx.work.ListenableWorker.Result
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** One run of the import's job ([InboxBackfillWorker.doWork]): waiting, progress, stops and failures. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class ImportJobTest {
    private val app: Application = RuntimeEnvironment.getApplication()
    private val store = PrefsBackfillCursorStore(app)

    private var onScreen = true
    private var stopped = false
    private var clock = 0L
    private val shown = mutableListOf<ImportProgress?>()
    private val phases = mutableListOf<ImportPhase>()
    private val published = mutableListOf<Data>()
    private var publishFails = false
    private var batches = 0

    private class Source(
        var cardListAfter: Int = 0,
        val read: suspend (onProgress: suspend (ImportProgress?) -> Unit) -> BackfillStats = { BackfillStats(finished = true) },
    ) : ImportSource {
        var asked = 0
        var runs = 0
        override suspend fun hasCardList(): Boolean = asked++ >= cardListAfter
        override suspend fun runBackfill(
            shouldStop: () -> Boolean,
            onProgress: suspend (ImportProgress?) -> Unit,
            onBatch: suspend (BackfillStats) -> Unit,
        ): BackfillStats {
            runs++
            return read(onProgress)
        }
    }

    private fun job(source: ImportSource?) = ImportJob(
        store = store,
        source = { source },
        foreground = ImportForeground({ onScreen }, { shown += it }, { p, _ -> shown += p }),
        setPhase = { phases += it },
        publish = {
            if (publishFails) error("the job was stopped")
            published += it
        },
        isStopped = { stopped },
        enqueueBatch = { batches++ },
        now = { clock },
    )

    @Test
    fun `a finished import succeeds and starts the charging batch`() = runTest {
        val source = Source()
        assertTrue(job(source).run(0) is Result.Success)
        assertEquals(1, source.runs)
        assertEquals(1, batches)
        assertTrue("the card list was there: no waiting", phases.isEmpty())
    }

    @Test
    fun `while the database does not open the job retries without using up an attempt`() = runTest {
        assertEquals(Result.retry(), job(null).run(0))
        assertEquals(Result.retry(), job(null).run(1))
        assertEquals("both runs only waited", 0, store.countedAttempt(2))
        assertEquals(0, batches)
    }

    @Test
    fun `on screen it gives the card list two minutes, says so, and then reads without it`() = runTest {
        val source = Source(cardListAfter = Int.MAX_VALUE)
        assertTrue(job(source).run(0) is Result.Success)
        assertEquals(120_000L, currentTime)
        assertEquals(1, source.runs)
        assertEquals(listOf(ImportPhase.GETTING_READY, ImportPhase.READING), phases)
    }

    @Test
    fun `it starts reading as soon as the card list arrives`() = runTest {
        val source = Source(cardListAfter = 3)
        job(source).run(0)
        assertEquals(2 * InboxBackfillWorker.READY_POLL_MS, currentTime)
        assertEquals(1, source.runs)
    }

    @Test
    fun `in the background it does not wait for the card list at all`() = runTest {
        onScreen = false
        val source = Source(cardListAfter = Int.MAX_VALUE)
        assertTrue(job(source).run(0) is Result.Success)
        assertEquals(0L, currentTime)
        assertEquals(1, source.runs)
        assertTrue(phases.isEmpty())
    }

    @Test
    fun `progress is shown at most twice a second, but a change of state and the end always`() = runTest {
        val source = Source { onProgress ->
            onProgress(ImportProgress(0, 900))
            for (done in 1..899) {
                clock += 1
                onProgress(ImportProgress(done, 900))
            }
            onProgress(null)
            onProgress(null)
            onProgress(ImportProgress(900, 900))
            BackfillStats(read = 900, finished = true)
        }
        job(source).run(0)
        val progress = published.map { it.toImportProgress() }
        assertEquals(ImportProgress(0, 900), progress.first())
        assertEquals(listOf(null, ImportProgress(900, 900)), progress.takeLast(2))
        assertEquals("0, 500, then no count, then the end", 4, progress.size)
        assertEquals(progress, shown.drop(1))
    }

    @Test
    fun `a display that fails does not fail the import`() = runTest {
        publishFails = true
        val source = Source { onProgress ->
            onProgress(ImportProgress(1, 2))
            onProgress(ImportProgress(2, 2))
            BackfillStats(read = 2, finished = true)
        }
        assertTrue(job(source).run(0) is Result.Success)
    }

    @Test
    fun `a run the system stopped is not counted as a failed attempt`() = runTest {
        val source = Source {
            stopped = true
            BackfillStats(read = 10)
        }
        assertEquals(Result.retry(), job(source).run(0))
        assertEquals(0, store.countedAttempt(1))
        assertEquals("nothing stored and not finished: the batch would only repeat it", 0, batches)
    }

    @Test
    fun `a stop while it waits for the card list ends the wait and is not counted`() = runTest {
        val source = Source(cardListAfter = Int.MAX_VALUE) { throw CancellationException("stopped") }
        var polls = 0
        val waiting = object : ImportSource by source {
            override suspend fun hasCardList(): Boolean {
                if (++polls == 3) stopped = true
                return false
            }
        }
        assertTrue(runCatching { job(waiting).run(0) }.exceptionOrNull() is CancellationException)
        assertEquals(InboxBackfillWorker.READY_POLL_MS, currentTime)
        assertEquals(0, store.countedAttempt(1))
        assertEquals(ImportPhase.READING, phases.last())
    }

    @Test
    fun `rows still waiting are retried three times, then left to the daily batch`() = runTest {
        val source = Source { BackfillStats(read = 5, parsed = 1, failed = 2) }
        assertEquals(Result.retry(), job(source).run(0))
        assertEquals(Result.retry(), job(source).run(1))
        assertEquals(Result.retry(), job(source).run(2))
        assertTrue(job(source).run(3) is Result.Failure)
        assertEquals("something was stored each time", 4, batches)
    }

    @Test
    fun `an inbox that cannot be read is a failed attempt`() = runTest {
        val source = Source { error("the provider gave no cursor") }
        assertEquals(Result.retry(), job(source).run(0))
        assertTrue(job(source).run(3) is Result.Failure)
        assertFalse(stopped)
        assertNull(store.progress())
    }
}
