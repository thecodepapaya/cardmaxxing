package dev.thecodepapaya.cardmaxxing.sms

import androidx.work.Data
import androidx.work.WorkInfo
import dev.thecodepapaya.cardmaxxing.core.domain.DefaultBalanceTracker
import dev.thecodepapaya.cardmaxxing.core.domain.DefaultUpiDeduplicator
import dev.thecodepapaya.cardmaxxing.core.model.ParsedBy
import dev.thecodepapaya.cardmaxxing.core.model.RawSmsId
import dev.thecodepapaya.cardmaxxing.core.model.ReviewReason
import dev.thecodepapaya.cardmaxxing.core.parsing.detect.RegistrySenderFilter
import dev.thecodepapaya.cardmaxxing.core.parsing.pipeline.RawSmsIds
import dev.thecodepapaya.cardmaxxing.core.ports.IgnoreReason
import dev.thecodepapaya.cardmaxxing.core.ports.ParseMode
import dev.thecodepapaya.cardmaxxing.core.ports.ParseOutcome
import dev.thecodepapaya.cardmaxxing.core.ports.SenderFilter
import dev.thecodepapaya.cardmaxxing.ui.source.AndroidUiHooks.Companion.toProgress
import dev.thecodepapaya.cardmaxxing.ui.source.BackfillProgress
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class InboxBackfillTest {
    private val rows = listOf(
        InboxMessage(3, incoming(MATCHING_BODY)),
        InboxMessage(5, incoming("Your OTP is 123456", header = "VM-NWBOFR-P")),
        InboxMessage(8, incoming(UNMATCHED_BODY)),
        InboxMessage(9, incoming("Hi, see you at 6?", header = "+919000000001")),
        InboxMessage(12, incoming("Rs 10.00 balance note")),
    )
    private val inbox = FakeInbox(rows)
    private val cursor = MemoryCursor()
    private val derivedStore = MemoryDerivedStore()
    private val derived = DerivedViewsRefresher(derivedStore, DefaultUpiDeduplicator(), DefaultBalanceTracker())
    private val pipeline = FakePipeline { sms, _ ->
        when (sms.body) {
            MATCHING_BODY -> ParseOutcome.Parsed(RawSmsId("p"), ParsedBy.TEMPLATE, "t", emptyList())
            UNMATCHED_BODY -> ParseOutcome.Queued(RawSmsId("q"), reviewItem("q", ReviewReason.AWAITING_UPLOAD_CONSENT))
            else -> ParseOutcome.Ignored(IgnoreReason.NOT_AN_EVENT)
        }
    }

    private var keys: Set<String>? = ACCEPTED_KEYS

    private fun backfill(batch: Int = 2, filter: SenderFilter = senderFilter()) =
        InboxBackfill(inbox, filter, pipeline, cursor, derived, { keys }, batch)

    @Test
    fun `only registered senders reach the pipeline, in backfill mode with slow stages deferred`() = runTest {
        val run = backfill().run()!!

        assertEquals(listOf(MATCHING_BODY, UNMATCHED_BODY, "Rs 10.00 balance note"), pipeline.processed.map { it.first.body })
        assertTrue(pipeline.processed.all { it.second == ParseMode.BACKFILL })
        assertTrue(pipeline.processed.all { it.third })
        assertEquals(BackfillStats(read = 5, accepted = 3, parsed = 1, queued = 1, finished = true), run)
        assertEquals(12L, cursor.row)
        assertEquals(BackfillStats(read = 5, accepted = 3, parsed = 1, queued = 1, finished = true), cursor.saved)
        assertTrue(derivedStore.refreshes > 0)
    }

    @Test
    fun `reads in batches from the saved cursor and reports cumulative progress`() = runTest {
        val progress = mutableListOf<BackfillStats>()
        backfill(batch = 2).run(onBatch = { progress += it })
        assertEquals(listOf(0L to 2, 5L to 2, 9L to 2, 12L to 2), inbox.calls)
        assertEquals(listOf(2, 4, 5), progress.map { it.read })
    }

    @Test
    fun `a stopped run resumes where it left off without redoing messages`() = runTest {
        var batches = 0
        backfill(batch = 2).run(shouldStop = { batches >= 1 }, onBatch = { batches++ })
        assertEquals(5L, cursor.row)
        assertEquals(1, pipeline.processed.size)

        backfill(batch = 2).run()
        assertEquals(3, pipeline.processed.size)
        assertEquals(listOf(MATCHING_BODY, UNMATCHED_BODY, "Rs 10.00 balance note"), pipeline.processed.map { it.first.body })
        assertEquals(5, cursor.saved.read)
        assertTrue(cursor.saved.finished)
    }

    @Test
    fun `an empty inbox finishes at once`() = runTest {
        val run = InboxBackfill(FakeInbox(emptyList()), senderFilter(), pipeline, cursor, derived, { keys }).run()!!
        assertTrue(run.finished)
        assertTrue(pipeline.processed.isEmpty())
        assertEquals(0, derivedStore.refreshes)
    }

    @Test
    fun `nothing is read or skipped while no sender registry is loaded`() = runTest {
        keys = null
        assertNull(backfill().run())
        assertTrue(inbox.calls.isEmpty())
        assertTrue(pipeline.processed.isEmpty())
        assertEquals(0L, cursor.row)
        assertFalse(cursor.saved.finished)

        keys = ACCEPTED_KEYS
        backfill().run()
        assertEquals(3, pipeline.processed.size)
    }

    @Test
    fun `a message that throws is counted, the others go through and the run is not finished`() = runTest {
        pipeline.onProcess = { sms, _ ->
            if (sms.body == UNMATCHED_BODY) error("store failed") else ParseOutcome.Ignored(IgnoreReason.NOT_AN_EVENT)
        }
        val run = backfill(batch = 2).run()!!
        assertEquals(1, run.failed)
        assertFalse(run.finished)
        assertFalse(cursor.saved.finished)
        assertEquals(FailedRow(8, 1), cursor.failed)
        assertEquals(12L, cursor.row)
        assertEquals(1, cursor.saved.failed)
        assertEquals(listOf(MATCHING_BODY, UNMATCHED_BODY, "Rs 10.00 balance note"), pipeline.processed.map { it.first.body })
    }

    @Test
    fun `a fault on every message loses nothing - the next run imports them all`() = runTest {
        val healthy = pipeline.onProcess
        pipeline.onProcess = { _, _ -> error("disk full") }
        val broken = backfill().run()!!
        assertEquals(3, broken.failed)
        assertFalse(broken.finished)
        assertEquals(FailedRow(3, 1), cursor.failed)

        pipeline.processed.clear()
        pipeline.onProcess = healthy
        val run = backfill().run()!!
        assertEquals(listOf(MATCHING_BODY, UNMATCHED_BODY, "Rs 10.00 balance note"), pipeline.processed.map { it.first.body })
        assertTrue(run.finished)
        assertNull(cursor.failed)
        assertEquals(0, cursor.saved.failed)
        assertEquals(1 to 1, cursor.saved.parsed to cursor.saved.queued)
        assertTrue(cursor.saved.finished)
    }

    @Test
    fun `a row that keeps failing is given up after three runs and counted`() = runTest {
        pipeline.onProcess = { sms, _ ->
            if (sms.body == UNMATCHED_BODY) error("bad row") else ParseOutcome.Ignored(IgnoreReason.NOT_AN_EVENT)
        }
        assertFalse(backfill().run()!!.finished)
        assertFalse(backfill().run()!!.finished)
        assertEquals(FailedRow(8, 2), cursor.failed)
        val third = backfill().run()!!
        assertTrue(third.finished)
        assertEquals(0 to 1, third.failed to third.missed)
        assertNull(cursor.failed)
        assertEquals(0 to 1, cursor.saved.failed to cursor.saved.missed)

        pipeline.processed.clear()
        assertTrue(backfill().run()!!.finished)
        assertTrue(pipeline.processed.isEmpty())
        assertEquals(1, cursor.saved.missed)
    }

    @Test
    fun `giving up one row goes back to the next failed one, not past it`() = runTest {
        pipeline.onProcess = { _, _ -> error("still broken") }
        repeat(3) { backfill().run() }
        assertEquals(FailedRow(8, 1), cursor.failed)
        assertEquals(1 to 2, cursor.saved.missed to cursor.saved.failed)
        pipeline.processed.clear()
        pipeline.onProcess = { _, _ -> ParseOutcome.Ignored(IgnoreReason.NOT_AN_EVENT) }
        assertTrue(backfill().run()!!.finished)
        assertEquals(listOf(UNMATCHED_BODY, "Rs 10.00 balance note"), pipeline.processed.map { it.first.body })
    }

    @Test
    fun `a retry stopped half way keeps the failed rows it has not reached`() = runTest {
        pipeline.onProcess = { _, _ -> error("disk full") }
        backfill().run()
        var batches = 0
        pipeline.onProcess = { _, _ -> ParseOutcome.Ignored(IgnoreReason.NOT_AN_EVENT) }
        backfill(batch = 2).run(shouldStop = { batches >= 1 }, onBatch = { batches++ })
        assertFalse(cursor.saved.finished)
        pipeline.processed.clear()
        backfill().run()
        assertEquals(listOf(UNMATCHED_BODY, "Rs 10.00 balance note"), pipeline.processed.map { it.first.body })
    }

    @Test
    fun `a failed row deleted from the inbox does not hold up the import`() = runTest {
        cursor.keys = ACCEPTED_KEYS
        cursor.row = 20L
        cursor.failed = FailedRow(15, 1)
        assertTrue(backfill().run()!!.finished)
        assertNull(cursor.failed)
    }

    @Test
    fun `setup is not shown as done while failed messages wait`() {
        val waiting = BackfillStats(read = 3, accepted = 3, failed = 3)
        for (state in listOf(null, WorkInfo.State.SUCCEEDED, WorkInfo.State.FAILED)) {
            val status = SmsWork.backfillStatus(state, Data.EMPTY, waiting)
            assertEquals(BackfillStatus.State.FAILED, status.state)
            assertTrue(status.toProgress() is BackfillProgress.Failed)
        }
        assertEquals(BackfillStatus.State.RUNNING, SmsWork.backfillStatus(WorkInfo.State.ENQUEUED, Data.EMPTY, waiting).state)
        val done = SmsWork.backfillStatus(WorkInfo.State.SUCCEEDED, Data.EMPTY, BackfillStats(read = 3, finished = true, missed = 2))
        assertEquals(BackfillProgress.Done(3, 0, 0, missed = 2), done.toProgress())
        assertEquals(BackfillStatus.State.NOT_STARTED, SmsWork.backfillStatus(null, Data.EMPTY, BackfillStats()).state)
    }

    @Test
    fun `a message another run is working on is waited for, then handled`() = runTest {
        val id = RawSmsIds.of(SENDER_KEY, T0, UNMATCHED_BODY)
        val inFlight = InFlightIds().apply { tryAcquire(id) }
        val heldWhileProcessing = mutableListOf<Boolean>()
        pipeline.onProcess = { sms, _ ->
            heldWhileProcessing += RawSmsIds.of(SENDER_KEY, sms.receivedAt, sms.body) in inFlight
            ParseOutcome.Ignored(IgnoreReason.NOT_AN_EVENT)
        }
        val job = launch { InboxBackfill(inbox, senderFilter(), pipeline, cursor, derived, { keys }, 2, inFlight).run() }
        advanceTimeBy(5_000)
        assertEquals(listOf(MATCHING_BODY), pipeline.processed.map { it.first.body })
        assertEquals("not moved past the busy message", 5L, cursor.row)

        // The other run failed before it stored anything: the backfill still imports the message.
        inFlight.release(id)
        job.join()
        assertEquals(listOf(MATCHING_BODY, UNMATCHED_BODY, "Rs 10.00 balance note"), pipeline.processed.map { it.first.body })
        assertEquals(listOf(true, true, true), heldWhileProcessing)
        assertFalse(id in inFlight)
    }

    @Test
    fun `a run told to stop while it waits leaves the busy message for the next one`() = runTest {
        val id = RawSmsIds.of(SENDER_KEY, T0, MATCHING_BODY)
        val inFlight = InFlightIds().apply { tryAcquire(id) }
        var stop = false
        val backfill = InboxBackfill(inbox, senderFilter(), pipeline, cursor, derived, { keys }, 2, inFlight)
        val job = launch { backfill.run(shouldStop = { stop }) }
        advanceTimeBy(1_000)
        stop = true
        job.join()
        assertEquals(0L, cursor.row)
        assertEquals(0, cursor.saved.read)
        assertTrue("the other run still holds it", id in inFlight)

        inFlight.release(id)
        backfill.run()
        assertEquals(3, pipeline.processed.size)
    }

    @Test
    fun `a catalog that adds a sender rescans the inbox from the start`() = runTest {
        // An earlier catalog without this bank's sender: every row is passed over.
        keys = emptySet()
        backfill(filter = RegistrySenderFilter(emptyList())).run()
        assertEquals(12L, cursor.row)
        assertTrue(pipeline.processed.isEmpty())

        keys = ACCEPTED_KEYS
        val run = backfill().run()!!
        assertEquals(3, pipeline.processed.size)
        assertEquals(5, run.read)
        assertEquals(5, cursor.saved.read)
        assertEquals(ACCEPTED_KEYS, cursor.keys)
    }

    @Test
    fun `the same or a smaller registry does not rescan`() = runTest {
        backfill().run()
        backfill().run()
        keys = emptySet()
        backfill(filter = RegistrySenderFilter(emptyList())).run()
        assertEquals(3, pipeline.processed.size)
    }

    @Test
    fun `a cursor saved without sender keys is rescanned once`() = runTest {
        cursor.row = 12L
        backfill().run()
        assertEquals(3, pipeline.processed.size)
        backfill().run()
        assertEquals(3, pipeline.processed.size)
    }
}
