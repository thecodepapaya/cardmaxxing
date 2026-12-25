package dev.thecodepapaya.cardmaxxing.sms

import dev.thecodepapaya.cardmaxxing.core.domain.DefaultBalanceTracker
import dev.thecodepapaya.cardmaxxing.core.domain.DefaultUpiDeduplicator
import dev.thecodepapaya.cardmaxxing.core.model.ParseStatus
import dev.thecodepapaya.cardmaxxing.core.model.ParsedBy
import dev.thecodepapaya.cardmaxxing.core.model.RawSmsId
import dev.thecodepapaya.cardmaxxing.core.model.ReviewReason
import dev.thecodepapaya.cardmaxxing.core.ports.LlmAvailability
import dev.thecodepapaya.cardmaxxing.core.ports.ParseMode
import dev.thecodepapaya.cardmaxxing.core.ports.ParseOutcome
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
    fun `a message that waits for its sender to be confirmed is not tried again`() = runTest {
        SmsBacklogProcessor(pipeline, queries, null, derived, isHeld = { it.id.value == "pending" }).run(reparse = true, canReadInbox = false)
        assertFalse(RawSmsId("pending") in pipeline.reparsed.flatten() + pipeline.retried.map { it.first })
        assertTrue(RawSmsId("review-consent") in pipeline.reparsed.flatten())
    }

    @Test
    fun `without new templates nothing is re-parsed`() = runTest {
        SmsBacklogProcessor(pipeline, queries, null, derived).run(reparse = false, canReadInbox = false)
        assertTrue(pipeline.reparsed.isEmpty())
    }

    @Test
    fun `slow stages run for pending, deferred and backend-failed items, backend failures have no attempt cap`() = runTest {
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
        val backfill = InboxBackfill(FakeInbox(listOf(InboxMessage(1, incoming(MATCHING_BODY)))), senderFilter(), pipeline, cursor, derived, { ACCEPTED_KEYS }, { true })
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

    @Test
    fun `deferred consent items get maxAttempts real retries after the deferral`() = runTest {
        val q = MemoryBacklogQueries(
            raws = mutableListOf(rawSms("c3", ParseStatus.IN_REVIEW), rawSms("c4", ParseStatus.IN_REVIEW)),
            reviews = mutableListOf(
                reviewItem("c3", ReviewReason.AWAITING_UPLOAD_CONSENT, attempts = 3),
                reviewItem("c4", ReviewReason.AWAITING_UPLOAD_CONSENT, attempts = 4),
            ),
        )
        SmsBacklogProcessor(pipeline, q, null, derived).run(reparse = false, canReadInbox = false)
        assertEquals(ids("c3"), pipeline.retried.map { it.first })
    }

    @Test
    fun `a retry that throws is counted and the others still run`() = runTest {
        pipeline.onRetry = { id, _ -> if (id == RawSmsId("review-consent")) error("db error") else FakePipeline.parsed(id) }
        val report = SmsBacklogProcessor(pipeline, queries, null, derived).run(reparse = false, canReadInbox = false)
        assertEquals(1, report.failed)
        assertEquals(4, pipeline.retried.size)
        assertEquals(3, report.parsed)
    }

    @Test
    fun `a re-parse that throws costs only that message`() = runTest {
        val bad = RawSmsId("review-backend")
        val throwing = object : SmsPipeline by pipeline {
            override suspend fun reparse(ids: List<RawSmsId>): List<ParseOutcome> {
                if (bad in ids) error("event factory failed")
                return pipeline.reparse(ids)
            }
        }
        val report = SmsBacklogProcessor(throwing, queries, null, derived).run(reparse = true, canReadInbox = false)
        assertEquals(6, report.reparsed)
        assertEquals(1, report.failed)
        assertEquals(
            ids("pending", "review-consent", "review-tired", "review-test-failed", "parsed-withdrawn"),
            pipeline.reparsed.flatten(),
        )
    }

    @Test
    fun `a backfill that throws on one row does not stop the batch`() = runTest {
        val cursor = MemoryCursor()
        val failing = FakePipeline { _, _ -> error("insert failed") }
        val backfill = InboxBackfill(FakeInbox(listOf(InboxMessage(1, incoming(MATCHING_BODY)))), senderFilter(), failing, cursor, derived, { ACCEPTED_KEYS }, { true })
        val report = SmsBacklogProcessor(pipeline, queries, backfill, derived).run(reparse = true, canReadInbox = true)
        assertEquals(1, report.catchUp?.failed)
        assertEquals(1L, cursor.row)
        assertEquals(6, report.reparsed)
        assertEquals(4, report.retried)
    }

    @Test
    fun `catch-up runs with an empty sender directory`() = runTest {
        val cursor = MemoryCursor()
        val backfill = InboxBackfill(FakeInbox(listOf(InboxMessage(1, incoming(MATCHING_BODY)))), senderFilter(), pipeline, cursor, derived, { emptySet() }, { true })
        val report = SmsBacklogProcessor(pipeline, queries, backfill, derived).run(reparse = false, canReadInbox = true)
        assertEquals(true, report.catchUp?.finished)
        assertEquals(1L, cursor.row)
        assertEquals(4, report.retried)
    }

    @Test
    fun `a re-parse also tries structural parses from the senders the new templates name`() = runTest {
        val queries = MemoryBacklogQueries(
            mutableListOf(
                rawSms("s1", ParseStatus.PARSED, parsedBy = ParsedBy.STRUCTURAL),
                rawSms("s2", ParseStatus.PARSED, parsedBy = ParsedBy.STRUCTURAL).copy(senderKey = "TDWTRB"),
                rawSms("llm", ParseStatus.PARSED, parsedBy = ParsedBy.ON_DEVICE_LLM),
                rawSms("tpl", ParseStatus.PARSED, templateId = "t", parsedBy = ParsedBy.TEMPLATE),
            ),
        )
        val pipeline = FakePipeline()
        fun processor() = SmsBacklogProcessor(pipeline, queries, null, derived)

        processor().run(reparse = true, canReadInbox = false, reparseSenders = setOf(SENDER_KEY))
        assertEquals(listOf("s1"), pipeline.reparsed.flatten().map { it.value })

        pipeline.reparsed.clear()
        processor().run(reparse = true, canReadInbox = false, reparseSenders = null)
        assertEquals("senders not known: every structural parse", listOf("s1", "s2"), pipeline.reparsed.flatten().map { it.value })

        pipeline.reparsed.clear()
        processor().run(reparse = true, canReadInbox = false, reparseSenders = emptySet())
        processor().run(reparse = false, canReadInbox = false, reparseSenders = setOf(SENDER_KEY))
        assertTrue(pipeline.reparsed.isEmpty())
    }

    @Test
    fun `messages in flight on the live path are not retried`() = runTest {
        val inFlight = InFlightIds()
        assertTrue(inFlight.tryAcquire(RawSmsId("pending")))
        val report = SmsBacklogProcessor(pipeline, queries, null, derived, inFlight = inFlight).run(reparse = false, canReadInbox = false)
        assertEquals(ids("review-consent", "review-backend", "review-tired"), pipeline.retried.map { it.first })
        assertEquals(1, report.skippedInFlight)
        assertTrue(RawSmsId("pending") in inFlight)
        assertFalse(RawSmsId("review-consent") in inFlight)
    }

    @Test
    fun `messages in flight on the live path are not re-parsed, and each is held while it is`() = runTest {
        val inFlight = InFlightIds().apply { tryAcquire(RawSmsId("review-consent")) }
        val held = mutableListOf<Boolean>()
        val watching = object : SmsPipeline by pipeline {
            override suspend fun reparse(ids: List<RawSmsId>): List<ParseOutcome> {
                held += ids.all { it in inFlight }
                return pipeline.reparse(ids)
            }
        }
        val report = SmsBacklogProcessor(watching, queries, null, derived, inFlight = inFlight).run(reparse = true, canReadInbox = false)
        assertFalse(RawSmsId("review-consent") in pipeline.reparsed.flatten())
        assertEquals(5, report.reparsed)
        assertEquals("the re-parse and the retry both left it alone", 2, report.skippedInFlight)
        assertTrue(held.all { it })
        assertFalse(RawSmsId("pending") in inFlight)
        assertTrue(RawSmsId("review-consent") in inFlight)
    }

    @Test
    fun `an inbox that cannot be read does not hold up the backlog, and the run is reported as failed`() = runTest {
        val backfill = InboxBackfill({ _, _ -> error("no cursor") }, senderFilter(), pipeline, MemoryCursor(), derived, { ACCEPTED_KEYS }, { true })
        val run = runCatching { SmsBacklogProcessor(pipeline, queries, backfill, derived).run(reparse = false, canReadInbox = true) }
        assertEquals("no cursor", run.exceptionOrNull()?.message)
        assertEquals(4, pipeline.retried.size)
    }

    @Test
    fun `only waiting and backend-failed items are retried while the model is not there`() = runTest {
        queries.reviews += reviewItem("waiting", ReviewReason.WAITING_FOR_PHONE_MODEL, attempts = 9)
        for (model in listOf(ModelAtStart(LlmAvailability.DOWNLOADABLE, missed = true), ModelAtStart(LlmAvailability.UNAVAILABLE, missed = false))) {
            pipeline.retried.clear()
            SmsBacklogProcessor(pipeline, queries, null, derived, modelAtStart = { model }).run(reparse = false, canReadInbox = false)
            assertEquals(ids("pending", "review-backend", "review-tired", "waiting"), pipeline.retried.map { it.first })
        }
        pipeline.retried.clear()
        val ready = ModelAtStart(LlmAvailability.AVAILABLE, missed = false)
        SmsBacklogProcessor(pipeline, queries, null, derived, modelAtStart = { ready }).run(reparse = false, canReadInbox = false)
        assertTrue(RawSmsId("review-consent") in pipeline.retried.map { it.first })
    }
}
