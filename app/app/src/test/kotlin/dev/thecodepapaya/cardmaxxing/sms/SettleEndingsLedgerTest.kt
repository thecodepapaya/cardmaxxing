package dev.thecodepapaya.cardmaxxing.sms

import dev.thecodepapaya.cardmaxxing.core.domain.DefaultBalanceTracker
import dev.thecodepapaya.cardmaxxing.core.domain.DefaultCrossSenderDeduplicator
import dev.thecodepapaya.cardmaxxing.core.domain.DefaultUpiDeduplicator
import dev.thecodepapaya.cardmaxxing.core.model.BalanceKind
import dev.thecodepapaya.cardmaxxing.core.model.BalanceReading
import dev.thecodepapaya.cardmaxxing.core.model.Event
import dev.thecodepapaya.cardmaxxing.core.model.EventId
import dev.thecodepapaya.cardmaxxing.core.model.EventSource
import dev.thecodepapaya.cardmaxxing.core.model.FundingSource
import dev.thecodepapaya.cardmaxxing.core.model.Instrument
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentId
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentKind
import dev.thecodepapaya.cardmaxxing.core.model.IssuerKeys
import dev.thecodepapaya.cardmaxxing.core.model.ManualEntry
import dev.thecodepapaya.cardmaxxing.core.model.Paise
import dev.thecodepapaya.cardmaxxing.core.model.ParseStatus
import dev.thecodepapaya.cardmaxxing.core.model.ParsedBy
import dev.thecodepapaya.cardmaxxing.core.model.ParserVersion
import dev.thecodepapaya.cardmaxxing.core.model.Rail
import dev.thecodepapaya.cardmaxxing.core.model.RawSms
import dev.thecodepapaya.cardmaxxing.core.model.RawSmsId
import dev.thecodepapaya.cardmaxxing.core.model.Spend
import dev.thecodepapaya.cardmaxxing.core.ports.ParsedFields
import dev.thecodepapaya.cardmaxxing.data.AppDatabase
import dev.thecodepapaya.cardmaxxing.data.DataModule
import dev.thecodepapaya.cardmaxxing.data.TestDatabase
import java.time.Instant
import kotlin.random.Random
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * P42 against the money: what a phone holds after its accounts were settled is what it would hold had there been one
 * account from the start, and which account a message is on follows from the endings alone. Invented bank and digits.
 */
class SettleEndingsLedgerTest {
    private val bank = "northwind"
    private val pv = ParserVersion(1, 5)

    private fun <T> onDatabase(block: suspend (AppDatabase, DataModule) -> T): T {
        val db = TestDatabase.open()
        try {
            return runBlocking { block(db, DataModule(db)) }
        } finally {
            db.close()
        }
    }

    private fun account(id: String, ending: String, at: Instant = T0, issuer: String = bank, kind: InstrumentKind = InstrumentKind.BANK_ACCOUNT) =
        Instrument(InstrumentId(id), kind, issuer, ending, null, null, at, RawSmsId("raw-$id"), null, null, false)

    private suspend fun DataModule.told(
        raw: String, printed: String, on: InstrumentId, minutes: Long, amount: Long,
        sender: String = "ZZTEST", ref: String? = null, balance: Long? = null,
    ) {
        val at = T0.plusSeconds(minutes * 60)
        rawSms.insertIfAbsent(
            RawSms(RawSmsId(raw), "AD-$sender-S", sender, at, "Rs $amount debited from A/c $printed at ACME STORE.", ParseStatus.PARSED, ParsedBy.STRUCTURAL, null, pv, at),
        )
        val reading = balance?.let { BalanceReading(BalanceKind.AVAILABLE_BALANCE, Paise(it)) }
        val rail = if (ref == null) Rail.CARD else Rail.UPI
        events.replaceForRawSms(
            RawSmsId(raw),
            listOf(Spend(EventId("sms:$raw:0"), on, at, EventSource.Sms(RawSmsId(raw), pv), Paise(amount), rail, "ACME STORE", "acme store", null, ref, reading)),
        )
    }

    private fun DataModule.derived() = DerivedViewsRefresher(
        RepositoryDerivedStore(this), DefaultUpiDeduplicator(), DefaultBalanceTracker(),
        crossSender = DefaultCrossSenderDeduplicator(), listedSenders = { syncState.listedSenders() },
    )

    /** The ledger with the account's id left out: counted payments, marks, balances. */
    private suspend fun ledger(db: AppDatabase, data: DataModule) = Triple(
        data.events.getCounted().map { it.id.value }.toSet(),
        db.eventDao().getAll().associate { it.id to it.duplicateOf },
        data.derivedCaches.anchors().map { Triple(it.kind, it.amount, it.observedAt) },
    )

    /** The messages of one account as a phone got them; [short] and [long] are the accounts each ending is on. */
    private suspend fun DataModule.messages(short: InstrumentId, long: InstrumentId) {
        syncState.setListedSenders(setOf("ZZTEST", "ZZALT"))
        told("a", "XXXX1301", short, 0, 10_000, balance = 500_000)
        told("b", "XX991301", long, 60, 20_000, balance = 480_000)
        // One UPI payment told twice with its reference, once per ending; and one that two listed senders report.
        told("c", "XXXX1301", short, 120, 30_000, ref = "412345678901")
        told("d", "XX991301", long, 121, 30_000, ref = "412345678901", sender = "ZZALT")
        told("e", "XXXX1301", short, 600, 40_000)
        told("f", "XX991301", long, 601, 40_000, sender = "ZZALT")
        told("g", "XXXX1301", short, 900, 5_000)
        val byHand: Event = Spend(EventId("m-1"), long, T0.plusSeconds(99), EventSource.Manual, Paise(700), Rail.OTHER, "TEA", "tea", null, null, null)
        events.saveManual(ManualEntry(EventId("m-1"), T0, byHand))
    }

    @Test
    fun `settled accounts hold the ledger one account would have had`() {
        val expected = onDatabase { db, data ->
            data.instruments.insert(account("one", "991301"))
            data.messages(InstrumentId("one"), InstrumentId("one"))
            data.derived().refresh()
            ledger(db, data)
        }
        for (shortFirst in listOf(true, false)) onDatabase { db, data ->
            data.instruments.insert(account("short", "1301", if (shortFirst) T0 else T0.plusSeconds(1)).copy(nickname = "Salary"))
            data.instruments.insert(account("long", "991301", if (shortFirst) T0.plusSeconds(1) else T0).copy(archived = true, dueDayOverride = 7, statementDayOverride = 3))
            data.messages(InstrumentId("short"), InstrumentId("long"))
            data.derived().refresh()
            val rows = db.eventDao().getAll().size

            assertTrue(data.instrumentMerger.settleEndings())
            data.derived().refresh()

            val one = data.instruments.getAll().single()
            assertEquals("the older row, which others may refer to, keeps its id", if (shortFirst) "short" else "long", one.id.value)
            assertEquals(listOf("991301", "Salary", 7, 3, false), listOf(one.last4, one.nickname, one.dueDayOverride, one.statementDayOverride, one.archived))
            assertEquals(rows, db.eventDao().getAll().size)
            assertEquals(expected, ledger(db, data))
            db.eventDao().getAll().forEach { assertEquals(one.id.value, it.instrumentId) }
            assertEquals(one.id, data.events.manualEntries().single().event.instrumentId)

            val again = Triple(data.instruments.getAll(), db.eventDao().getAll(), data.derivedCaches.anchors())
            assertFalse(data.instrumentMerger.settleEndings())
            data.derived().refresh()
            assertEquals(again, Triple(data.instruments.getAll(), db.eventDao().getAll(), data.derivedCaches.anchors()))
        }
    }

    @Test
    fun `settling that fails on a later bank leaves every bank as it was`() = onDatabase { db, data ->
        for (issuer in listOf("aaa", "zzz")) {
            data.instruments.insert(account("$issuer-s", "1301", issuer = issuer))
            data.instruments.insert(account("$issuer-l", "991301", T0.plusSeconds(1), issuer))
            data.told("$issuer-1", "XX1301", InstrumentId("$issuer-s"), 0, 100)
            data.told("$issuer-2", "XX991301", InstrumentId("$issuer-l"), 1, 200)
        }
        val good = db.eventDao().getAll().single { it.id == "sms:zzz-2:0" }
        db.eventDao().setInstrument(good.id, good.instrumentId, "{}")
        val before = data.instruments.getAll() to db.eventDao().getAll()
        assertTrue(runCatching { data.instrumentMerger.settleEndings() }.isFailure)
        assertEquals(before, data.instruments.getAll() to db.eventDao().getAll())

        db.eventDao().setInstrument(good.id, good.instrumentId, good.payloadJson)
        assertTrue(data.instrumentMerger.settleEndings())
        assertEquals(setOf("aaa-s", "zzz-s"), data.instruments.getAll().map { it.id.value }.toSet())
    }

    /** The ending of the account a message printing [digits] is on, from the endings alone. */
    private fun rule(digits: String, all: Set<String>): String {
        val longer = all.filter { it.length > digits.length && it.endsWith(digits) }
        val next = longer.minByOrNull { it.length } ?: return digits
        return if (longer.all { it.endsWith(next) }) rule(next, all) else digits
    }

    @Test
    fun `any set of endings, in any order, live or settled from one account per ending`() {
        val random = Random(42)
        repeat(120) { round ->
            val printed = List(random.nextInt(2, 8)) {
                val six = List(3) { random.nextInt(1, 3) }.joinToString("") + "301"
                six.takeLast(random.nextInt(3, 7))
            }
            val expected = printed.map { rule(it, printed.toSet()) }
            repeat(3) {
                val order = printed.indices.shuffled(random)
                onDatabase { _, data ->
                    val resolver = StoreInstrumentResolver(RepositoryInstrumentStore(data), RecordingNotifier())
                    for (n in order) {
                        val fields = extraction(FundingSource.BANK_ACCOUNT, ParsedFields(amount = Paise(100), accountSuffix = printed[n]))
                        val on = resolver.resolve(bank, fields, T0.plusSeconds(n * 60L), RawSmsId("r$n"))!!
                        data.told("r$n", "XX${printed[n]}", on.id, n.toLong(), 100L + n)
                    }
                    assertEquals("live, round $round, ${order.map { printed[it] }}", expected, data.filed(printed.size))
                    assertFalse("nothing left to settle, ${order.map { printed[it] }}", data.instrumentMerger.settleEndings())
                }
            }
            // Found under a sender key and under the bank, then the list names the sender's bank.
            onDatabase { _, data ->
                val key = IssuerKeys.forSender("ZZTEST")
                printed.distinct().shuffled(random).forEachIndexed { n, e ->
                    data.instruments.insert(account("acct-$e", e, T0.plusSeconds(n.toLong()), issuer = if (random.nextBoolean()) key else bank))
                }
                printed.forEachIndexed { n, e -> data.told("r$n", "XX$e", InstrumentId("acct-$e"), n.toLong(), 100L + n) }
                data.instrumentMerger.settleEndings()
                data.instrumentMerger.rekeyIssuer(key, bank)
                assertEquals("listed, round $round, $printed", expected, data.filed(printed.size))
                assertFalse("listed, $printed", data.instrumentMerger.settleEndings())
            }
            onDatabase { _, data ->
                printed.distinct().shuffled(random).forEachIndexed { n, e -> data.instruments.insert(account("acct-$e", e, T0.plusSeconds(n.toLong()))) }
                printed.forEachIndexed { n, e -> data.told("r$n", "XX$e", InstrumentId("acct-$e"), n.toLong(), 100L + n) }
                data.instrumentMerger.settleEndings()
                assertEquals("settled, round $round, $printed", expected, data.filed(printed.size))
                assertFalse(data.instrumentMerger.settleEndings())
            }
        }
    }

    private suspend fun DataModule.filed(messages: Int): List<String> {
        val endings = instruments.getAll().associate { it.id to it.last4 }
        return List(messages) { endings.getValue(events.forRawSms(RawSmsId("r$it")).single().instrumentId) }
    }
}
