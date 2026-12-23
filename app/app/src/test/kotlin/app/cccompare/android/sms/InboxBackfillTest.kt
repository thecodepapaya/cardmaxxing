package app.cccompare.android.sms

import app.cccompare.core.domain.DefaultBalanceTracker
import app.cccompare.core.domain.DefaultUpiDeduplicator
import app.cccompare.core.model.ParsedBy
import app.cccompare.core.model.RawSmsId
import app.cccompare.core.model.ReviewReason
import app.cccompare.core.ports.IgnoreReason
import app.cccompare.core.ports.ParseMode
import app.cccompare.core.ports.ParseOutcome
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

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

    private fun backfill(batch: Int = 2) = InboxBackfill(inbox, senderFilter(), pipeline, cursor, derived, batch)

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
        val run = InboxBackfill(FakeInbox(emptyList()), senderFilter(), pipeline, cursor, derived).run()
        assertTrue(run.finished)
        assertTrue(pipeline.processed.isEmpty())
        assertEquals(0, derivedStore.refreshes)
    }
}
