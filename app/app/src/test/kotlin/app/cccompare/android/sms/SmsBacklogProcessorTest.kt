package app.cccompare.android.sms

import app.cccompare.core.domain.DefaultBalanceTracker
import app.cccompare.core.domain.DefaultUpiDeduplicator
import app.cccompare.core.model.ParseStatus
import app.cccompare.core.model.ParsedBy
import app.cccompare.core.model.RawSmsId
import app.cccompare.core.model.ReviewReason
import app.cccompare.core.ports.ParseMode
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SmsBacklogProcessorTest {
    private val queries = MemoryBacklogQueries(
        raws = mutableListOf(
            rawSms("pending", ParseStatus.PENDING),
            rawSms("review-consent", ParseStatus.IN_REVIEW),
            rawSms("review-backend", ParseStatus.IN_REVIEW),
            rawSms("review-tired", ParseStatus.IN_REVIEW),
            rawSms("review-test-failed", ParseStatus.IN_REVIEW),
            rawSms("parsed-withdrawn", ParseStatus.PARSED, templateId = "old-1", parsedBy = ParsedBy.TEMPLATE),
            rawSms("parsed-active", ParseStatus.PARSED, templateId = "live-1", parsedBy = ParsedBy.TEMPLATE),
            rawSms("dismissed", ParseStatus.DISMISSED),
        ),
        reviews = mutableListOf(
            reviewItem("review-consent", ReviewReason.AWAITING_UPLOAD_CONSENT),
            reviewItem("review-backend", ReviewReason.BACKEND_UNAVAILABLE, attempts = 2),
            reviewItem("review-tired", ReviewReason.BACKEND_UNAVAILABLE, attempts = 3),
            reviewItem("review-test-failed", ReviewReason.TEMPLATE_TEST_FAILED),
        ),
        withdrawn = listOf("old-1"),
    )
    private val pipeline = FakePipeline()
    private val derivedStore = MemoryDerivedStore()
    private val derived = DerivedViewsRefresher(derivedStore, DefaultUpiDeduplicator(), DefaultBalanceTracker())

    private fun ids(vararg s: String) = s.map { RawSmsId(it) }

    @Test
    fun `after new templates, pending, in-review and withdrawn-template messages are re-parsed`() = runTest {
        val report = SmsBacklogProcessor(pipeline, queries, null, derived).run(reparse = true, canReadInbox = false)

        assertEquals(
            ids("pending", "review-consent", "review-backend", "review-tired", "review-test-failed", "parsed-withdrawn"),
            pipeline.reparsed.flatten(),
        )
        assertEquals(6, report.reparsed)
        assertNull(report.catchUp)
        assertTrue(derivedStore.refreshes > 0)
    }

    @Test
    fun `without new templates nothing is re-parsed`() = runTest {
        SmsBacklogProcessor(pipeline, queries, null, derived).run(reparse = false, canReadInbox = false)
        assertTrue(pipeline.reparsed.isEmpty())
    }

    @Test
    fun `slow stages run for pending, deferred and backend-failed items; backend failures have no attempt cap`() = runTest {
        val report = SmsBacklogProcessor(pipeline, queries, null, derived).run(reparse = false, canReadInbox = false)

        assertEquals(ids("pending", "review-consent", "review-backend", "review-tired"), pipeline.retried.map { it.first })
        assertTrue(pipeline.retried.all { it.second == ParseMode.BACKFILL })
        assertEquals(4, report.retried)
        assertEquals(4, report.parsed)
        assertFalse(report.stoppedEarly)
    }

    @Test
    fun `the catch-up runs first when the inbox can be read`() = runTest {
        val cursor = MemoryCursor()
        val backfill = InboxBackfill(FakeInbox(listOf(InboxMessage(1, incoming(MATCHING_BODY)))), senderFilter(), pipeline, cursor, derived, { ACCEPTED_KEYS })
        val report = SmsBacklogProcessor(pipeline, queries, backfill, derived).run(reparse = false, canReadInbox = true)
        assertEquals(1, report.catchUp?.accepted)
        assertEquals(1, pipeline.processed.size)

        SmsBacklogProcessor(pipeline, queries, backfill, derived).run(reparse = false, canReadInbox = false)
        assertEquals(1, pipeline.processed.size)
    }

    @Test
    fun `a stop request ends the run early`() = runTest {
        var calls = 0
        pipeline.onRetry = { id, _ ->
            calls++
            FakePipeline.parsed(id)
        }
        val report = SmsBacklogProcessor(pipeline, queries, null, derived)
            .run(reparse = true, canReadInbox = false, shouldStop = { calls >= 1 || pipeline.reparsed.isNotEmpty() })
        assertTrue(report.stoppedEarly)
        assertEquals(0, report.retried)
    }

    @Test
    fun `nothing parsed or queued means no refresh`() = runTest {
        pipeline.onRetry = { _, _ -> null }
        SmsBacklogProcessor(pipeline, MemoryBacklogQueries(), null, derived).run(reparse = true, canReadInbox = false)
        assertEquals(0, derivedStore.refreshes)
    }
}
