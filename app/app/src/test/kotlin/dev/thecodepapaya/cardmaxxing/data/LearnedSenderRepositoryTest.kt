package dev.thecodepapaya.cardmaxxing.data

import java.time.Instant
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The LearnedSenders port on the real schema. Invented sender keys only. */
class LearnedSenderRepositoryTest {
    private val db = TestDatabase.open()
    private val senders = DataModule(db).learnedSenders
    private val t0 = Instant.parse("2026-12-20T09:15:00Z")

    @After
    fun close() = db.close()

    @Test
    fun aKeyIsNewOnceAndThenCounted() = runBlocking {
        assertEquals(emptySet<String>(), senders.keys())
        assertTrue(senders.learn("ZZTEST", t0))
        assertFalse(senders.learn("ZZTEST", t0.plusSeconds(60)))
        assertTrue(senders.learn("LKSHOR", t0.plusSeconds(120)))
        assertEquals(setOf("ZZTEST", "LKSHOR"), senders.keys())
        assertEquals(
            listOf(
                LearnedSenderEntity("LKSHOR", t0.plusSeconds(120).toEpochMilli(), t0.plusSeconds(120).toEpochMilli(), 1),
                LearnedSenderEntity("ZZTEST", t0.toEpochMilli(), t0.plusSeconds(60).toEpochMilli(), 2),
            ),
            db.learnedSenderDao().getAll(),
        )
    }

    /** The inbox import reads newest first: the first and last times widen, they do not follow the reading order. */
    @Test
    fun messagesReadOutOfOrderWidenTheTimes() = runBlocking {
        senders.learn("ZZTEST", t0)
        senders.learn("ZZTEST", t0.minusSeconds(3_600))
        senders.learn("ZZTEST", t0.minusSeconds(60))
        assertEquals(
            LearnedSenderEntity("ZZTEST", t0.minusSeconds(3_600).toEpochMilli(), t0.toEpochMilli(), 3),
            db.learnedSenderDao().getAll().single(),
        )
    }

    /** A rebuild drops derived tables only; what the phone learned stays. */
    @Test
    fun aRebuildOfTheDerivedTablesKeepsLearnedSenders() = runBlocking {
        senders.learn("ZZTEST", t0)
        val data = DataModule(db)
        data.events.resetDerived()
        data.derivedCaches.replaceAnchors(emptyList())
        data.derivedCaches.replaceBillingCycles(emptyList(), t0)
        assertEquals(setOf("ZZTEST"), senders.keys())
    }
}
