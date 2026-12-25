package dev.thecodepapaya.cardmaxxing.sms

import androidx.work.Data
import androidx.work.ListenableWorker
import androidx.work.WorkInfo
import dev.thecodepapaya.cardmaxxing.core.domain.DefaultBalanceTracker
import dev.thecodepapaya.cardmaxxing.core.domain.DefaultUpiDeduplicator
import dev.thecodepapaya.cardmaxxing.core.model.ParsedBy
import dev.thecodepapaya.cardmaxxing.core.model.RawSmsId
import dev.thecodepapaya.cardmaxxing.core.model.ReviewReason
import dev.thecodepapaya.cardmaxxing.core.parsing.detect.DirectorySenderFilter
import dev.thecodepapaya.cardmaxxing.core.parsing.pipeline.RawSmsIds
import dev.thecodepapaya.cardmaxxing.core.ports.IgnoreReason
import dev.thecodepapaya.cardmaxxing.core.ports.ParseMode
import dev.thecodepapaya.cardmaxxing.core.ports.ParseOutcome
import dev.thecodepapaya.cardmaxxing.core.ports.IncomingSms
import dev.thecodepapaya.cardmaxxing.core.ports.SenderFilter
import dev.thecodepapaya.cardmaxxing.core.ports.SenderVerdict
import dev.thecodepapaya.cardmaxxing.ui.source.AndroidUiHooks.Companion.toProgress
import dev.thecodepapaya.cardmaxxing.ui.source.BackfillProgress
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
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

    private var keys: Set<String> = ACCEPTED_KEYS
    private var now: Instant = T0

    /** What the storage check says; false is an outage. */
    private var storageWorks = false
    private var storageChecks = 0
    private val clock = object : Clock() {
        override fun instant(): Instant = now
        override fun getZone(): ZoneId = ZoneOffset.UTC
        override fun withZone(zone: ZoneId): Clock = this
    }

    private fun backfill(batch: Int = 2, filter: SenderFilter = senderFilter()) =
        InboxBackfill(inbox, filter, pipeline, cursor, derived, { keys }, { storageChecks++; storageWorks }, batch, clock = clock)

    @Test
    fun `only registered senders reach the pipeline, in backfill mode with slow stages deferred`() = runTest {
        val run = backfill().run()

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
        val run = InboxBackfill(FakeInbox(emptyList()), senderFilter(), pipeline, cursor, derived, { keys }, { true }).run()
        assertTrue(run.finished)
        assertTrue(pipeline.processed.isEmpty())
        assertEquals(0, derivedStore.refreshes)
    }

    @Test
    fun `with no catalog the inbox is still read - every business sender goes to the pipeline, which decides`() = runTest {
        keys = emptySet()
        // What the pipeline's admission gate does with a sender in no directory: one message is let in, the rest are not.
        pipeline.onProcess = { sms, _ ->
            if (sms.body == MATCHING_BODY) ParseOutcome.Parsed(RawSmsId("p"), ParsedBy.STRUCTURAL, null, emptyList())
            else ParseOutcome.Ignored(IgnoreReason.UNREGISTERED_SENDER)
        }
        val run = backfill(filter = DirectorySenderFilter()).run()

        assertEquals(listOf(MATCHING_BODY, UNMATCHED_BODY, "Rs 10.00 balance note"), pipeline.processed.map { it.first.body })
        assertEquals("the promotional sender and the phone number never reach it", 3, pipeline.processed.size)
        assertEquals(BackfillStats(read = 5, accepted = 1, parsed = 1, finished = true), run)
        assertEquals(12L, cursor.row)
    }

    @Test
    fun `a message that throws is counted, the others go through and the run is not finished`() = runTest {
        pipeline.onProcess = { sms, _ ->
            if (sms.body == UNMATCHED_BODY) error("store failed") else ParseOutcome.Ignored(IgnoreReason.NOT_AN_EVENT)
        }
        val run = backfill(batch = 2).run()
        assertEquals(1, run.failed)
        assertFalse(run.finished)
        assertFalse(cursor.saved.finished)
        assertEquals(listOf(FailedRow(8, 0, null)), cursor.failed)
        assertEquals(12L, cursor.row)
        assertEquals(1, cursor.saved.failed)
        assertEquals(listOf(MATCHING_BODY, UNMATCHED_BODY, "Rs 10.00 balance note"), pipeline.processed.map { it.first.body })
    }

    @Test
    fun `a fault on every message loses nothing - the next run imports them all`() = runTest {
        val healthy = pipeline.onProcess
        pipeline.onProcess = { _, _ -> error("disk full") }
        val broken = backfill().run()
        assertEquals(3, broken.failed)
        assertFalse(broken.finished)
        assertEquals(listOf(3L, 8L, 12L).map { FailedRow(it, 0, null) }, cursor.failed)

        pipeline.processed.clear()
        pipeline.onProcess = healthy
        val run = backfill().run()
        assertEquals(listOf(MATCHING_BODY, UNMATCHED_BODY, "Rs 10.00 balance note"), pipeline.processed.map { it.first.body })
        assertTrue(run.finished)
        assertTrue(cursor.failed.isEmpty())
        assertEquals(0, cursor.saved.failed)
        assertEquals(1 to 1, cursor.saved.parsed to cursor.saved.queued)
        assertTrue(cursor.saved.finished)
    }

    /** A message no other test row has, with its own text, so its own RawSmsId. */
    private fun row(id: Long, text: String) = InboxMessage(id, incoming("$text $id"))

    private fun later(hours: Long) { now = now.plus(Duration.ofHours(hours)) }

    /** "good" rows are stored, "bad" ones throw. */
    private fun healthy() {
        pipeline.onProcess = { sms, _ -> if (sms.body.startsWith("bad")) error("bad row") else FakePipeline.parsed(RawSmsId(sms.body)) }
    }

    @Test
    fun `a bad row is given up after three attempts a day apart, while later rows are imported`() = runTest {
        healthy()
        inbox.rows = listOf(row(1, "bad"), row(2, "good"))
        assertFalse(backfill().run().finished)
        assertEquals(listOf(FailedRow(1, 1, now)), cursor.failed)
        assertEquals(2L, cursor.row)

        later(25)
        inbox.rows += row(3, "good")
        assertFalse(backfill().run().finished)
        assertEquals(listOf(FailedRow(1, 2, now)), cursor.failed)
        assertEquals(0, cursor.saved.missed)

        later(25)
        inbox.rows += row(4, "good")
        val third = backfill().run()
        assertTrue(third.finished)
        assertEquals(0 to 1, third.failed to third.missed)
        assertTrue(cursor.failed.isEmpty())
        assertEquals(0 to 1, cursor.saved.failed to cursor.saved.missed)
        assertEquals(3, cursor.saved.parsed)

        pipeline.processed.clear()
        assertTrue(backfill().run().finished)
        assertTrue(pipeline.processed.isEmpty())
        assertEquals(1, cursor.saved.missed)
    }

    @Test
    fun `at most one attempt a day counts, and none in a run that stored nothing`() = runTest {
        healthy()
        inbox.rows = listOf(row(1, "bad"), row(2, "good"))
        val first = now
        backfill().run()
        repeat(5) { n ->
            later(1)
            inbox.rows += row(3L + n, "good")
            backfill().run()
        }
        assertEquals(listOf(FailedRow(1, 1, first)), cursor.failed)

        // Nothing new to store: the row is tried but proves nothing. Messages that are only ignored prove nothing either.
        repeat(5) { n ->
            later(48)
            pipeline.onProcess = { sms, _ -> if (sms.body.startsWith("bad")) error("bad") else ParseOutcome.Ignored(IgnoreReason.NOT_AN_EVENT) }
            inbox.rows += row(100L + n, "good")
            backfill().run()
        }
        assertEquals(listOf(FailedRow(1, 1, first)), cursor.failed)
        assertEquals(0, cursor.saved.missed)
    }

    @Test
    fun `an outage loses none of twenty good messages, however many runs it lasts`() = runTest {
        inbox.rows = (1L..20L).map { row(it, "good") }
        pipeline.onProcess = { _, _ -> error("disk full") }
        repeat(12) { n ->
            pipeline.processed.clear()
            assertFalse(backfill(batch = 7).run().finished)
            assertEquals("run $n stops early", InboxBackfill.MAX_FAILURES_IN_A_ROW, pipeline.processed.size)
            later(if (n % 2 == 0) 0 else 30)
        }
        assertEquals(0, cursor.saved.missed)

        healthy()
        assertTrue(backfill(batch = 7).run().finished)
        assertEquals(20 to 0, cursor.saved.parsed to cursor.saved.missed)
        assertTrue(cursor.saved.finished)
    }

    @Test
    fun `several bad rows are counted side by side and given up together`() = runTest {
        healthy()
        inbox.rows = (1L..12L).map { row(it, if (it % 2 == 0L) "bad" else "good") }
        repeat(3) { n ->
            backfill().run()
            later(25)
            inbox.rows += row(20L + n, "good")
        }
        assertEquals(6, cursor.saved.missed)
        assertTrue(cursor.failed.isEmpty())
    }

    @Test
    fun `rows that always fail do not keep the ones behind them from being tried`() = runTest {
        inbox.rows = (1L..12L).map { row(it, "bad") } + row(13, "good")
        pipeline.onProcess = { _, _ -> error("disk full") }
        repeat(2) { backfill().run() }
        assertEquals(13, cursor.failed.size)
        healthy()
        repeat(2) { backfill().run() }
        assertEquals(1, cursor.saved.parsed)
        assertEquals((1L..12L).toSet(), cursor.failed.map { it.rowId }.toSet())
    }

    @Test
    fun `a full list of waiting rows stops the import instead of moving past a failed one`() = runTest {
        val count = InboxBackfill.MAX_WAITING + 25
        inbox.rows = (1L..count.toLong()).map { row(it, "good") }
        pipeline.onProcess = { _, _ -> error("disk full") }
        repeat(count / InboxBackfill.MAX_FAILURES_IN_A_ROW + 5) { backfill(batch = 50).run() }
        assertEquals(InboxBackfill.MAX_WAITING, cursor.failed.size)
        assertEquals(InboxBackfill.MAX_WAITING.toLong(), cursor.row)
        healthy()
        assertTrue(backfill().run().finished)
        assertEquals(count, cursor.saved.parsed)
    }

    @Test
    fun `the worker succeeds only when everything is read, retries three times, then fails`() {
        val done = BackfillStats(read = 3, finished = true)
        val waiting = BackfillStats(read = 3, failed = 3)
        assertEquals(ListenableWorker.Result.success(done.toData()), InboxBackfillWorker.result(done, 0))
        for (attempt in 0..2) assertEquals(ListenableWorker.Result.retry(), InboxBackfillWorker.result(waiting, attempt))
        assertEquals(ListenableWorker.Result.failure(waiting.toData()), InboxBackfillWorker.result(waiting, 3))
        // Stopped early and gave its rows up: nothing waits, but the inbox is not read.
        assertEquals(ListenableWorker.Result.retry(), InboxBackfillWorker.result(BackfillStats(missed = 10), 0))

        assertFalse("a batch would only repeat the failure", InboxBackfillWorker.needsBatch(waiting))
        assertTrue(InboxBackfillWorker.needsBatch(waiting.copy(queued = 1)))
        assertTrue(InboxBackfillWorker.needsBatch(done))
    }

    @Test
    fun `a retry stopped half way keeps the failed rows it has not reached`() = runTest {
        pipeline.onProcess = { _, _ -> error("disk full") }
        backfill().run()
        var batches = 0
        pipeline.onProcess = { _, _ -> ParseOutcome.Ignored(IgnoreReason.NOT_AN_EVENT) }
        backfill(batch = 1).run(shouldStop = { batches >= 1 }, onBatch = { batches++ })
        assertFalse(cursor.saved.finished)
        pipeline.processed.clear()
        backfill().run()
        assertEquals(listOf(UNMATCHED_BODY, "Rs 10.00 balance note"), pipeline.processed.map { it.first.body })
    }

    @Test
    fun `a failed row deleted from the inbox does not hold up the import`() = runTest {
        cursor.keys = ACCEPTED_KEYS
        cursor.row = 20L
        cursor.failed = listOf(FailedRow(15, 1, null))
        assertTrue(backfill().run().finished)
        assertTrue(cursor.failed.isEmpty())
    }

    @Test
    fun `progress is counted once, follows every row and ends full`() = runTest {
        val seen = mutableListOf<ImportProgress?>()
        backfill(batch = 2).run(onProgress = { seen += it })
        assertEquals((0..5).map { ImportProgress(it, 5) }, seen.distinct())
        assertEquals("the whole inbox and what is left of it, and the whole inbox at the end", 3, inbox.counts)
        assertEquals(ImportProgress(5, 5), cursor.savedProgress)
    }

    @Test
    fun `a new run shows the place the last one saved`() = runTest {
        var batches = 0
        backfill(batch = 2).run(shouldStop = { batches >= 1 }, onBatch = { batches++ })
        assertEquals(ImportProgress(2, 5), cursor.savedProgress)
        val seen = mutableListOf<ImportProgress?>()
        backfill(batch = 2).run(onProgress = { seen += it })
        assertEquals(ImportProgress(2, 5), seen.first())
        // An older app version saved a cursor but no progress.
        cursor.savedProgress = null
        cursor.row = 8
        seen.clear()
        backfill().run(onProgress = { seen += it })
        assertEquals(ImportProgress(3, 5), seen.first())
    }

    @Test
    fun `an inbox that cannot be counted is still read`() = runTest {
        val uncounted = InboxReader(inbox::readBatch)
        val run = InboxBackfill(uncounted, senderFilter(), pipeline, cursor, derived, { keys }, { true })
            .run(onProgress = { assertNull("no count to show", it) })
        assertTrue(run.finished)
        assertNull(cursor.savedProgress)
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
        val job = launch { InboxBackfill(inbox, senderFilter(), pipeline, cursor, derived, { keys }, { true }, 2, inFlight).run() }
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
        val backfill = InboxBackfill(inbox, senderFilter(), pipeline, cursor, derived, { keys }, { true }, 2, inFlight)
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

    /** A pipeline whose admission gate lets nothing in: senders are kept only when the directory knows them. */
    private fun onlyKnownSenders(filter: () -> SenderFilter) {
        val inner = pipeline.onProcess
        pipeline.onProcess = { sms, mode ->
            if (filter().classify(sms.senderHeader) is SenderVerdict.Known) inner(sms, mode) else ParseOutcome.Ignored(IgnoreReason.UNREGISTERED_SENDER)
        }
    }

    @Test
    fun `a catalog that adds a sender has the inbox read once more, and no row is counted twice`() = runTest {
        var filter: SenderFilter = DirectorySenderFilter()
        onlyKnownSenders { filter }
        // No catalog yet: every row is passed over.
        keys = emptySet()
        val first = backfill(filter = filter).run()
        assertEquals(12L, cursor.row)
        assertEquals(BackfillStats(read = 5, finished = true), first)
        pipeline.processed.clear()

        filter = senderFilter()
        keys = ACCEPTED_KEYS
        val seen = mutableListOf<ImportProgress?>()
        val run = backfill().run(onProgress = { seen += it })
        assertEquals(3, pipeline.processed.size)
        assertEquals("only what is new to the ledger is counted", BackfillStats(accepted = 2, parsed = 1, queued = 1, finished = true), run)
        assertEquals(BackfillStats(read = 5, accepted = 2, parsed = 1, queued = 1, finished = true), cursor.saved)
        assertEquals(ACCEPTED_KEYS, cursor.keys)
        assertFalse(cursor.reread)
        // The count never goes back to zero: the place it had, then no count while reading again, then the full one.
        assertEquals(listOf(ImportProgress(5, 5), null, ImportProgress(5, 5)), seen.fold(mutableListOf<ImportProgress?>()) { l, p -> if (l.lastOrNull() != p || l.isEmpty()) l += p; l })
    }

    @Test
    fun `a finished import stays finished while the inbox is read again`() = runTest {
        newSenderAt(3)
        backfill().run()
        assertTrue(cursor.saved.finished)
        keys = ACCEPTED_KEYS + "TDWTRB"
        val finishedAtEachBatch = mutableListOf<Boolean>()
        backfill().run(onBatch = { finishedAtEachBatch += it.finished })
        assertTrue(finishedAtEachBatch.isNotEmpty() && finishedAtEachBatch.all { it })
        assertEquals(5, cursor.saved.read)
    }

    /** The row [rowId] comes from TDWTRB, a key no test's directory holds at first. */
    private fun newSenderAt(rowId: Long) {
        inbox.rows = rows.map { if (it.rowId == rowId) it.copy(sms = it.sms.copy(senderHeader = "AD-TDWTRB-S")) else it }
    }

    @Test
    fun `the read for a new sender starts at its first message, and there is none when all of them are newer`() = runTest {
        newSenderAt(8)
        backfill().run()
        inbox.calls.clear()
        keys = ACCEPTED_KEYS + "TDWTRB"
        backfill().run()
        assertEquals("rows 3 and 5 are not read again", 7L, inbox.calls.filter { it.first < 12L }.minOf { it.first })

        // LKSHOR first writes after the import: the receiver or the next catch-up has all it ever sent.
        inbox.rows = inbox.rows + InboxMessage(20, incoming(MATCHING_BODY, header = "JD-LKSHOR-S"))
        inbox.calls.clear()
        keys = keys + "LKSHOR"
        backfill().run()
        assertEquals(listOf(12L, 20L), inbox.calls.map { it.first })
        assertEquals(keys, cursor.keys)
        assertTrue(cursor.saved.finished)
    }

    @Test
    fun `senders the phone learned one after another share a read of the inbox, a listed one does not wait`() = runTest {
        inbox.rows = rows + listOf("TDWTRB", "LKSHOR", "MRDNBK").mapIndexed { n, k -> InboxMessage(13L + n, incoming("Rs 10.00 balance note", header = "AD-$k-S")) }
        var learned = emptySet<String>()
        suspend fun reads(): Int {
            inbox.calls.clear()
            InboxBackfill(inbox, senderFilter(), pipeline, cursor, derived, { keys }, { true }, 2, clock = clock, isLearned = { it in learned }).run()
            return inbox.calls.count { it.first < 15L }.coerceAtMost(1)
        }
        reads()
        later(48)
        fun learn(key: String) { learned = learned + key; keys = keys + key }

        learn("TDWTRB")
        assertEquals("the first is read for", 1, reads())
        later(1)
        learn("LKSHOR")
        assertEquals("the next one waits", 0, reads())
        assertTrue("and the import is still done", cursor.saved.finished)
        later(1)
        learn("MRDNBK")
        assertEquals(0, reads())
        later(6)
        assertEquals("both in one read", 1, reads())
        assertEquals(keys, cursor.keys)

        later(1)
        inbox.rows = inbox.rows + InboxMessage(16, incoming("Rs 10.00 balance note", header = "AD-QWERTB-S"))
        reads()
        keys = keys + "QWERTB"
        inbox.calls.clear()
        backfill().run()
        assertEquals("a catalog names it: at once", 15L, inbox.calls.filter { it.first < 16L }.minOf { it.first })
    }

    @Test
    fun `senders learned while reading cause one more read, not one each`() = runTest {
        keys = emptySet()
        // The pipeline learns a sender at two different rows of the first read.
        pipeline.onProcess = { sms, _ ->
            if (sms.body == MATCHING_BODY) keys = keys + "NWBANK"
            if (sms.body == "Rs 10.00 balance note") keys = keys + "TDWTRB"
            ParseOutcome.Ignored(IgnoreReason.NOT_AN_EVENT)
        }
        val run = backfill(filter = DirectorySenderFilter()).run()
        assertEquals("three rows reach the pipeline in each of two reads", 6, pipeline.processed.size)
        assertTrue(run.finished)
        assertEquals(setOf("NWBANK", "TDWTRB"), cursor.keys)
        assertEquals(5, cursor.saved.read)

        backfill(filter = DirectorySenderFilter()).run()
        assertEquals("nothing new: no further read", 6, pipeline.processed.size)
    }

    @Test
    fun `a read that was stopped goes on from its place even though a sender was learned, then reads once more`() = runTest {
        keys = emptySet()
        pipeline.onProcess = { sms, _ ->
            if (sms.body == MATCHING_BODY) keys = keys + "NWBANK"
            ParseOutcome.Ignored(IgnoreReason.NOT_AN_EVENT)
        }
        var batches = 0
        backfill(batch = 2, filter = DirectorySenderFilter()).run(shouldStop = { batches >= 1 }, onBatch = { batches++ })
        assertEquals(5L, cursor.row)
        assertEquals(ImportProgress(2, 5), cursor.savedProgress)

        val seen = mutableListOf<ImportProgress?>()
        backfill(batch = 2, filter = DirectorySenderFilter()).run(onProgress = { seen += it })
        assertEquals("not a restart from zero", ImportProgress(2, 5), seen.first())
        assertFalse(ImportProgress(0, 5) in seen)
        assertEquals(ImportProgress(5, 5), seen.last())
        assertEquals("1 before the stop, 2 after it, 3 in the one more read", 6, pipeline.processed.size)
        assertTrue(cursor.saved.finished)
    }

    @Test
    fun `a read again that was stopped goes on as one, without a count`() = runTest {
        newSenderAt(3)
        backfill().run()
        keys = ACCEPTED_KEYS + "TDWTRB"
        var batches = 0
        backfill(batch = 2).run(shouldStop = { batches >= 1 }, onBatch = { batches++ })
        assertTrue(cursor.reread)
        assertNull(cursor.savedProgress)
        assertEquals(5L, cursor.row)

        val seen = mutableListOf<ImportProgress?>()
        backfill(batch = 2).run(onProgress = { seen += it })
        assertNull(seen.first())
        assertEquals(ImportProgress(5, 5), seen.last())
        assertFalse(cursor.reread)
        assertEquals(5, cursor.saved.read)
    }

    @Test
    fun `the same or a smaller directory does not read again`() = runTest {
        backfill().run()
        backfill().run()
        keys = emptySet()
        backfill().run()
        assertEquals(3, pipeline.processed.size)
    }

    @Test
    fun `a cursor from before senders were admitted by the phone is read again once`() = runTest {
        // Version 0.1.0 after its import: the cursor at the end, no directory keys saved.
        cursor.row = 12L
        cursor.saved = BackfillStats(read = 5, accepted = 3, parsed = 1, queued = 1, finished = true)
        backfill().run()
        assertEquals(3, pipeline.processed.size)
        assertEquals(ACCEPTED_KEYS, cursor.keys)
        assertTrue(cursor.saved.finished)
        backfill().run()
        assertEquals(3, pipeline.processed.size)
    }

    @Test
    fun `rows that failed and are waiting show no count, not a full one`() = runTest {
        pipeline.onProcess = { sms, _ -> if (sms.body == UNMATCHED_BODY) error("store failed") else ParseOutcome.Ignored(IgnoreReason.NOT_AN_EVENT) }
        val seen = mutableListOf<ImportProgress?>()
        val run = backfill().run(onProgress = { seen += it })
        assertFalse(run.finished)
        assertNull("a full count would look stuck", seen.last())
        assertNull(cursor.savedProgress)
        assertEquals(BackfillStatus.State.RUNNING, SmsWork.backfillStatus(WorkInfo.State.ENQUEUED, Data.EMPTY, cursor.saved, cursor.savedProgress).state)
        assertNull(SmsWork.backfillStatus(WorkInfo.State.ENQUEUED, Data.EMPTY, cursor.saved, cursor.savedProgress).progress)
    }

    @Test
    fun `an import waiting for the batch that has the inbox shows the batch's progress, then goes on after it`() = runTest {
        val live = ImportLive(intervalMs = 0, now = { 0L })
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val slow = object : SmsPipeline by pipeline {
            override suspend fun process(sms: IncomingSms, mode: ParseMode): ParseOutcome {
                if (sms.body == UNMATCHED_BODY) gate.await()
                return pipeline.process(sms, mode)
            }
        }
        val shared = InboxBackfill(inbox, senderFilter(), slow, cursor, derived, { keys }, { true }, 2, live = live)
        // The charging batch reads the inbox first, with nobody to show its progress to.
        val batch = launch { shared.run() }
        advanceTimeBy(1)
        val seen = mutableListOf<ImportProgress?>()
        val import = launch { shared.run(onProgress = { seen += it }) }
        advanceTimeBy(1)
        assertEquals("what the batch has read so far", ImportProgress(2, 5), seen.last())
        assertTrue(live.state.value.active)
        gate.complete(Unit)
        batch.join()
        import.join()
        assertEquals(ImportProgress(5, 5), seen.last())
        assertEquals("the import read nothing twice", 3, pipeline.processed.size)
        assertFalse(live.state.value.active)
    }

    @Test
    fun `the screen follows the read that is running, whoever runs it`() {
        val saved = BackfillStats(read = 2)
        val running = SmsWork.backfillStatus(WorkInfo.State.ENQUEUED, Data.EMPTY, saved, ImportProgress(2, 5), ImportLive.State(true, ImportProgress(4, 5)))
        assertEquals(ImportProgress(4, 5), running.progress)
        val reading = SmsWork.backfillStatus(WorkInfo.State.RUNNING, saved.toData(ImportProgress(3, 5)), saved, ImportProgress(2, 5), ImportLive.State(true, null))
        assertNull("no count while the inbox is read again", reading.progress)
        val idle = SmsWork.backfillStatus(WorkInfo.State.RUNNING, saved.toData(ImportProgress(3, 5)), saved, ImportProgress(2, 5), ImportLive.State(false, null))
        assertEquals(ImportProgress(3, 5), idle.progress)
    }

    @Test
    fun `every second row bad - all good rows are imported and the bad ones given up after three spaced attempts`() = runTest {
        healthy()
        storageWorks = true
        inbox.rows = (1L..400L).map { row(it, if (it % 2 == 0L) "bad" else "good") }
        assertFalse(backfill(batch = 50).run().finished)
        assertEquals(200, cursor.saved.parsed)
        assertEquals(200, cursor.failed.size)
        later(25)
        assertFalse(backfill(batch = 50).run().finished)
        assertEquals(0, cursor.saved.missed)
        later(25)
        assertTrue(backfill(batch = 50).run().finished)
        assertEquals(200 to 200, cursor.saved.parsed to cursor.saved.missed)
    }

    @Test
    fun `more bad rows than the list holds do not block the good ones behind them`() = runTest {
        healthy()
        storageWorks = true
        val bad = InboxBackfill.MAX_WAITING + 50
        inbox.rows = (1L..bad.toLong()).map { row(it, "bad") } + row(bad + 1L, "good")
        repeat(6) {
            backfill(batch = 200).run()
            assertTrue(cursor.failed.size <= InboxBackfill.MAX_WAITING)
            later(25)
        }
        assertEquals(1 to bad, cursor.saved.parsed to cursor.saved.missed)
        assertTrue(cursor.saved.finished)
    }

    @Test
    fun `an outage that starts after something was stored counts no attempts and stops the run`() = runTest {
        inbox.rows = (1L..40L).map { row(it, "good") }
        var left = 5
        pipeline.onProcess = { sms, _ -> if (left-- > 0) FakePipeline.parsed(RawSmsId(sms.body)) else error("disk full") }
        backfill(batch = 50).run()
        assertEquals(15, pipeline.processed.size)
        assertEquals(1, storageChecks)
        assertTrue(cursor.failed.all { it.attempts == 0 })
    }

    @Test
    fun `one bad row is given up after three daily runs that store nothing themselves`() = runTest {
        healthy()
        storageWorks = true
        inbox.rows = listOf(row(1, "good"), row(2, "bad"))
        cursor.keys = ACCEPTED_KEYS
        cursor.row = 2
        cursor.failed = listOf(FailedRow(2, 0, null))
        repeat(2) {
            assertFalse(backfill().run().finished)
            later(25)
        }
        assertEquals(0, cursor.saved.parsed)
        assertTrue(backfill().run().finished)
        assertTrue(cursor.saved.finished)
        assertEquals(1, cursor.saved.missed)
    }

    @Test
    fun `a storage check that throws counts as an outage`() = runTest {
        healthy()
        inbox.rows = listOf(row(1, "bad"))
        InboxBackfill(inbox, senderFilter(), pipeline, cursor, derived, { keys }, { error("database is full") }, clock = clock).run()
        assertEquals(listOf(FailedRow(1, 0, null)), cursor.failed)
    }

    @Test
    fun `an attempt dated in the future, after the clock was set back, does not hold the row up`() = runTest {
        healthy()
        storageWorks = true
        inbox.rows = listOf(row(1, "bad"))
        cursor.keys = ACCEPTED_KEYS
        cursor.row = 1
        cursor.failed = listOf(FailedRow(1, 1, now.plus(Duration.ofDays(400))))
        backfill().run()
        assertEquals(listOf(FailedRow(1, 2, now)), cursor.failed)
    }

    @Test
    fun `an inbox that cannot be read keeps the waiting rows and does not finish`() = runTest {
        healthy()
        cursor.keys = ACCEPTED_KEYS
        cursor.row = 20
        val waiting = listOf(FailedRow(15, 1, null))
        // The first read fails; then the read of new rows works and the one of the waiting row fails.
        for (goodReads in 0..1) {
            cursor.failed = waiting
            var reads = 0
            val reader = InboxReader { _, _ -> if (reads++ < goodReads) emptyList() else error("no cursor") }
            val run = runCatching { InboxBackfill(reader, senderFilter(), pipeline, cursor, derived, { keys }, { true }).run() }
            assertTrue(run.isFailure)
            assertEquals(waiting, cursor.failed)
            assertFalse(cursor.saved.finished)
        }
    }

    @Test
    fun `failed rows are saved before the cursor moves past them`() = runTest {
        val calls = mutableListOf<String>()
        val recording = object : BackfillCursorStore by cursor {
            override fun setFailedRows(rows: List<FailedRow>) {
                calls += "waiting ${rows.map { it.rowId }}"
                cursor.setFailedRows(rows)
            }
            override fun setLastRowId(rowId: Long) {
                calls += "cursor $rowId"
                cursor.setLastRowId(rowId)
            }
        }
        healthy()
        inbox.rows = listOf(row(1, "good"), row(2, "bad"))
        InboxBackfill(inbox, senderFilter(), pipeline, recording, derived, { keys }, { true }).run()
        assertEquals(listOf("waiting [2]", "cursor 2"), calls.take(2))
    }

    @Test
    fun `waiting rows stored before a read fails are saved and shown`() = runTest {
        healthy()
        cursor.keys = ACCEPTED_KEYS
        cursor.row = 20
        cursor.failed = listOf(FailedRow(8, 1, null), FailedRow(15, 1, null))
        pipeline.onProcess = { sms, _ -> FakePipeline.parsed(RawSmsId(sms.body)) }
        val reader = InboxReader { after, limit -> if (after == 14L) error("no cursor") else inbox.readBatch(after, limit) }
        inbox.rows = listOf(row(8, "good"), row(15, "unreadable"))
        val run = runCatching { InboxBackfill(reader, senderFilter(), pipeline, cursor, derived, { keys }, { true }).run() }
        assertEquals("no cursor", run.exceptionOrNull()?.message)
        assertEquals(listOf(15L), cursor.failed.map { it.rowId })
        assertEquals(1, cursor.saved.parsed)
        assertEquals(1, derivedStore.refreshes)
    }

    @Test
    fun `a run cancelled among the waiting rows does no more work`() = runTest {
        healthy()
        cursor.keys = ACCEPTED_KEYS
        cursor.row = 20
        cursor.failed = listOf(FailedRow(8, 1, null), FailedRow(15, 1, null))
        pipeline.onProcess = { sms, _ -> FakePipeline.parsed(RawSmsId(sms.body)) }
        val reader = InboxReader { after, limit -> if (after == 14L) throw java.util.concurrent.CancellationException() else inbox.readBatch(after, limit) }
        inbox.rows = listOf(row(8, "good"))
        runCatching { InboxBackfill(reader, senderFilter(), pipeline, cursor, derived, { keys }, { true }).run() }
        assertEquals(0, derivedStore.refreshes)
        assertEquals("both are tried again; the stored one is recognised", 2, cursor.failed.size)
    }
}
