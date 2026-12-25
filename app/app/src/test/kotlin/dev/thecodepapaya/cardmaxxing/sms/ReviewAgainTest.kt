package dev.thecodepapaya.cardmaxxing.sms

import dev.thecodepapaya.cardmaxxing.core.domain.DefaultBalanceTracker
import dev.thecodepapaya.cardmaxxing.core.domain.DefaultUpiDeduplicator
import dev.thecodepapaya.cardmaxxing.core.model.RawSmsId
import dev.thecodepapaya.cardmaxxing.core.model.ReviewReason
import dev.thecodepapaya.cardmaxxing.core.ports.ParseOutcome
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** An update's new parsing rules see every message left in review, once (phone-data-model.md 8.1). */
class ReviewAgainTest {
    private val derivedStore = MemoryDerivedStore()
    private val derived = DerivedViewsRefresher(derivedStore, DefaultUpiDeduplicator(), DefaultBalanceTracker())
    private val queries = MemoryBacklogQueries(
        reviews = ReviewReason.entries.mapIndexedTo(mutableListOf()) { n, reason -> reviewItem("r$n", reason, attempts = 1 + n * 3) }
            .apply { add(reviewItem("done", ReviewReason.UPLOAD_DECLINED).copy(resolvedAt = T0)) },
    )
    private val inFlight = InFlightIds()
    private var offered = 0
    private var fails: (String) -> Boolean = { false }
    private val fake = FakePipeline()
    private val pipeline = object : SmsPipeline by fake {
        override suspend fun reparse(ids: List<RawSmsId>): List<ParseOutcome> {
            fake.reparse(ids)
            if (ids.any { fails(it.value) }) error("database is locked")
            // Only the first is understood by the new rules.
            return ids.map { if (it.value == "r0") FakePipeline.parsed(it) else ParseOutcome.Queued(it, reviewItem(it.value, ReviewReason.UPLOAD_DECLINED)) }
        }
    }

    private fun again(version: Int = 3) = ReviewAgain(pipeline, queries, derived, inFlight, { offered }, { offered = it }, version)

    private val open = ReviewReason.entries.indices.map { listOf(RawSmsId("r$it")) }

    @Test
    fun `every message in review is offered to a new version once, whatever its reason and attempts`() = runTest {
        assertEquals(1, again().run())
        assertEquals(open, fake.reparsed)
        assertEquals(3, offered)
        assertEquals(1, derivedStore.refreshes)
        // As a re-parse, the one mode that never asks for or sends anything.
        assertTrue(fake.processed.isEmpty() && fake.retried.isEmpty())

        assertEquals(0, again().run())
        assertEquals("once", open.size, fake.reparsed.size)
        again(version = 4).run()
        assertEquals("the next version again", open.size * 2, fake.reparsed.size)
    }

    @Test
    fun `a run that was stopped, or in which storage failed, does not count`() = runTest {
        var asked = 0
        again().run(shouldStop = { asked++ >= 2 })
        assertEquals(2, fake.reparsed.size)
        assertEquals(0, offered)

        fails = { true }
        assertEquals(0, again().run())
        assertEquals(0, offered)

        // One bad message does not hold the others back for ever.
        fails = { it == "r1" }
        assertEquals(1, again().run())
        assertEquals(3, offered)
    }

    @Test
    fun `a message another run is reading is left to it`() = runTest {
        assertTrue(inFlight.tryAcquire(RawSmsId("r1")))
        again().run()
        assertEquals(open - listOf(listOf(RawSmsId("r1"))), fake.reparsed)
        assertTrue(RawSmsId("r1") in inFlight)
        assertEquals(3, offered)
    }
}
