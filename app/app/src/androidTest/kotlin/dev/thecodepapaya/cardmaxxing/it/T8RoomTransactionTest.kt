package dev.thecodepapaya.cardmaxxing.it

import androidx.room3.withWriteTransaction
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.thecodepapaya.cardmaxxing.data.repository.CategoryOverrideRepository
import dev.thecodepapaya.cardmaxxing.data.repository.RoomCategoryOverrideStorage
import dev.thecodepapaya.cardmaxxing.core.merchant.CategoryOverride
import dev.thecodepapaya.cardmaxxing.core.merchant.MerchantText
import dev.thecodepapaya.cardmaxxing.core.model.Instrument
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentId
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentKind
import dev.thecodepapaya.cardmaxxing.core.model.Spend
import dev.thecodepapaya.cardmaxxing.core.ports.IncomingSms
import dev.thecodepapaya.cardmaxxing.core.ports.ParseOutcome
import java.time.Instant
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Test 8: nested write transactions on the real SQLCipher driver. Room runs every DAO write in its own transaction;
 * the app calls DAO writes inside an outer write transaction. (a) The outer transaction commits all of them;
 * (b) a throw after an inner DAO write rolls everything back. Uses the real call site that saves a category
 * correction and re-categorises stored spends in one transaction (RoomCategoryOverrideStorage).
 */
@RunWith(AndroidJUnit4::class)
class T8RoomTransactionTest {

    @Before
    fun setUp() = It.blocking {
        It.initTestWorkManager()
        It.ensureCatalog()
        It.ensureBaseTemplate()
    }

    /** Two parsed spends of one synthetic merchant, through the real pipeline. */
    private suspend fun spendsOf(merchant: String): List<Spend> {
        val c = It.container
        val outcomes = c.sms!!.onArrival(
            listOf("12.00", "34.00").mapIndexed { i, amt ->
                IncomingSms(It.CARD_SENDER_HEADER, It.baseSpendSms(merchant, amount = amt), Instant.now().plusMillis(i * 1000L))
            },
        ).outcomes
        return outcomes.flatMap { (it as ParseOutcome.Parsed).events }.map { it as Spend }
    }

    @Test
    fun outerTransactionCommitsEveryInnerDaoWrite() = It.blocking {
        val c = It.container
        val spends = spendsOf("SYNTH GROCER ${It.token()}")
        assertEquals(2, spends.size)
        val key = MerchantText.basicKey(spends.first().merchantKey)!!
        val category = if (spends.first().category == "dining") "groceries" else "dining"

        // Real call site: the override row and both re-categorised events, in one outer transaction.
        val repo = CategoryOverrideRepository(c.database, CoroutineScope(Dispatchers.IO))
        assertEquals(2, repo.save(CategoryOverride(key, category)))
        for (s in spends) assertEquals(category, (c.data.events.getAll().single { it.id == s.id } as Spend).category)
        val reloaded = CategoryOverrideRepository(c.database, CoroutineScope(Dispatchers.IO)).also { it.load() }
        assertEquals(category, reloaded.get(key)?.category)

        // And plain DAO writes of several tables inside one outer transaction.
        val version = c.data.syncState.templateSetVersion()
        val instrument = instrument()
        c.database.withWriteTransaction {
            c.data.instruments.insert(instrument)
            c.data.syncState.setLastDailySyncAt(Instant.ofEpochMilli(1_000))
            c.data.syncState.setTemplateSetVersion(version)
        }
        assertEquals(instrument.id, c.data.instruments.get(instrument.id)?.id)
        assertEquals(Instant.ofEpochMilli(1_000), c.data.syncState.lastDailySyncAt())
    }

    @Test
    fun throwAfterAnInnerDaoWriteRollsEverythingBack() = It.blocking {
        val c = It.container
        val spends = spendsOf("SYNTH BAKERY ${It.token()}")
        val key = MerchantText.basicKey(spends.first().merchantKey)!!
        val before = spends.map { s -> (c.data.events.getAll().single { it.id == s.id } as Spend).category }

        // Real call site: the override row is upserted first, then the matcher throws while events are scanned.
        val storage = RoomCategoryOverrideStorage(c.database)
        try {
            storage.saveAndRecategorise(CategoryOverride(key, "it-rolled-back"), 1L) { throw IllegalStateException("boom") }
            fail("expected the transaction to throw")
        } catch (expected: IllegalStateException) {
        }
        assertNull("override row survived the rollback", storage.loadAll().firstOrNull { it.merchantKey == key })
        assertEquals(before, spends.map { s -> (c.data.events.getAll().single { it.id == s.id } as Spend).category })

        // Plain DAO writes followed by a throw: none of them is visible afterwards.
        val instrument = instrument()
        val versionBefore = c.data.syncState.templateSetVersion()
        try {
            c.database.withWriteTransaction {
                c.data.instruments.insert(instrument)
                c.data.syncState.setTemplateSetVersion(versionBefore + 1_000)
                throw IllegalStateException("after inner writes")
            }
        } catch (expected: IllegalStateException) {
        }
        assertNull(c.data.instruments.get(instrument.id))
        assertEquals(versionBefore, c.data.syncState.templateSetVersion())
        // The connection is usable afterwards (no transaction left open).
        c.data.syncState.setTemplateSetVersion(versionBefore)
        assertTrue(c.data.instruments.getAll().none { it.id == instrument.id })
    }

    private fun instrument(): Instrument {
        val digits = (1000..9999).random().toString()
        return Instrument(
            id = InstrumentId("dc:it-${It.lower(It.token())}:$digits"),
            kind = InstrumentKind.DEBIT_CARD,
            issuerId = null,
            last4 = digits,
            productId = null,
            nickname = "instrumented test",
            discoveredAt = Instant.now(),
            discoveredFrom = null,
            cardSince = null,
            statementDayOverride = null,
            archived = false,
        )
    }
}
