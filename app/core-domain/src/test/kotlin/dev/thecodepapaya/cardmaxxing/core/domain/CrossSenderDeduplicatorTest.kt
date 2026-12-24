package dev.thecodepapaya.cardmaxxing.core.domain

import dev.thecodepapaya.cardmaxxing.core.domain.TestData.BANK
import dev.thecodepapaya.cardmaxxing.core.domain.TestData.CARD
import dev.thecodepapaya.cardmaxxing.core.domain.TestData.at
import dev.thecodepapaya.cardmaxxing.core.domain.TestData.balance
import dev.thecodepapaya.cardmaxxing.core.domain.TestData.payment
import dev.thecodepapaya.cardmaxxing.core.domain.TestData.refund
import dev.thecodepapaya.cardmaxxing.core.domain.TestData.rupees
import dev.thecodepapaya.cardmaxxing.core.domain.TestData.spend
import dev.thecodepapaya.cardmaxxing.core.model.BalanceKind
import dev.thecodepapaya.cardmaxxing.core.model.BalanceReading
import dev.thecodepapaya.cardmaxxing.core.model.BalanceUpdate
import dev.thecodepapaya.cardmaxxing.core.model.Event
import dev.thecodepapaya.cardmaxxing.core.model.EventId
import dev.thecodepapaya.cardmaxxing.core.ports.DedupResult
import dev.thecodepapaya.cardmaxxing.core.ports.EventOrigin
import java.time.Instant
import kotlin.random.Random
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith

/** Sender keys are invented: NWBANK and TDWTRB stand for listed banks, MRDNBK, LKSHOR and ZZTEST for learned senders. */
@ExtendWith(ResetTestIds::class)
class CrossSenderDeduplicatorTest {
    private val dedupe = DefaultCrossSenderDeduplicator()
    private val origins = HashMap<EventId, EventOrigin>()
    private val day = "2026-12-05"

    /** Gives the event an origin: the sender, whether it is listed, and the minute and second it arrived after 10:00. */
    private fun <E : Event> E.from(sender: String, listed: Boolean, minute: Int, second: Int = 0): E {
        origins[id] = EventOrigin(sender, listed, at(day, "10:00").plusSeconds(minute * 60L + second))
        return this
    }

    private fun run(vararg events: Event): DedupResult = dedupe.dedupe(events.toList()) { origins[it] }

    private fun assertNothingRemoved(vararg events: Event) {
        val r = run(*events)
        assertEquals(events.toList(), r.kept)
        assertTrue(r.duplicateOf.isEmpty())
        assertTrue(r.readingsFromRemoved.isEmpty())
    }

    @Test
    fun `two listed senders are never grouped`() {
        assertNothingRemoved(
            spend(CARD, day, rupees(250), id = "a").from("NWBANK", listed = true, minute = 0),
            spend(CARD, day, rupees(250), id = "b").from("TDWTRB", listed = true, minute = 1),
        )
    }

    @Test
    fun `two listed senders stay apart even with a learned one between them`() {
        val a = spend(CARD, day, rupees(250), id = "a").from("NWBANK", listed = true, minute = 0)
        val shop = spend(CARD, day, rupees(250), id = "s").from("ZZTEST", listed = false, minute = 1)
        val b = spend(CARD, day, rupees(250), id = "b").from("TDWTRB", listed = true, minute = 2)
        val r = run(a, shop, b)
        assertEquals(listOf(a, b), r.kept)
        assertEquals(mapOf(EventId("s") to EventId("a")), r.duplicateOf)
    }

    @Test
    fun `listed and learned within ten minutes keeps the listed one, whichever came first`() {
        val shop = spend(CARD, day, rupees(250), id = "a").from("ZZTEST", listed = false, minute = 0)
        val bank = spend(CARD, day, rupees(250), id = "b").from("NWBANK", listed = true, minute = 4)
        val other = spend(CARD, day, rupees(99), id = "c").from("ZZTEST", listed = false, minute = 5)
        val r = run(shop, other, bank)
        assertEquals(listOf(other, bank), r.kept)
        assertEquals(mapOf(EventId("a") to EventId("b")), r.duplicateOf)
    }

    @Test
    fun `two learned senders keep the earliest by arrival, then id`() {
        val late = spend(CARD, day, rupees(250), id = "a").from("MRDNBK", listed = false, minute = 3)
        val early = spend(CARD, day, rupees(250), id = "b").from("LKSHOR", listed = false, minute = 1)
        assertEquals(listOf(early), run(late, early).kept)

        val x = spend(BANK, day, rupees(70), id = "y").from("MRDNBK", listed = false, minute = 0)
        val y = spend(BANK, day, rupees(70), id = "x").from("LKSHOR", listed = false, minute = 0)
        assertEquals(listOf(y), run(x, y).kept)
    }

    @Test
    fun `arrival time decides, not the time the message states`() {
        // The bank's message states the purchase time; the shop's arrives the same minute but states the next day.
        val bank = spend(CARD, day, rupees(250), time = "09:58", id = "a").from("NWBANK", listed = true, minute = 0)
        val shop = spend(CARD, "2026-12-06", rupees(250), id = "b").from("ZZTEST", listed = false, minute = 0, second = 30)
        assertEquals(listOf(bank), run(bank, shop).kept)
    }

    @Test
    fun `exactly ten minutes apart is grouped, a second more is not`() {
        val bank = spend(CARD, day, rupees(250), id = "a").from("NWBANK", listed = true, minute = 0)
        val atLimit = spend(CARD, day, rupees(250), id = "b").from("ZZTEST", listed = false, minute = 10)
        assertEquals(listOf(bank), run(bank, atLimit).kept)

        origins.clear()
        val bank2 = spend(CARD, day, rupees(250), id = "a").from("NWBANK", listed = true, minute = 0)
        val past = spend(CARD, day, rupees(250), id = "b").from("ZZTEST", listed = false, minute = 10, second = 1)
        assertNothingRemoved(bank2, past)
    }

    @Test
    fun `the window is chained from one message to the next`() {
        val a = spend(CARD, day, rupees(250), id = "a").from("MRDNBK", listed = false, minute = 0)
        val b = spend(CARD, day, rupees(250), id = "b").from("LKSHOR", listed = false, minute = 9)
        val c = spend(CARD, day, rupees(250), id = "c").from("NWBANK", listed = true, minute = 18)
        val d = spend(CARD, day, rupees(250), id = "d").from("ZZTEST", listed = false, minute = 29)
        val r = run(a, b, c, d)
        // a, b and c chain (9 minutes each) though a and c are 18 apart; d is 11 after c and stands alone.
        assertEquals(listOf(c, d), r.kept)
        assertEquals(mapOf(EventId("a") to EventId("c"), EventId("b") to EventId("c")), r.duplicateOf)
    }

    @Test
    fun `one sender's own messages are never grouped`() {
        assertNothingRemoved(
            spend(CARD, day, rupees(250), id = "a").from("ZZTEST", listed = false, minute = 0),
            spend(CARD, day, rupees(250), id = "b").from("ZZTEST", listed = false, minute = 2),
        )
        origins.clear()
        // Two equal purchases, each reported by the shop and by the bank: two payments remain.
        val shop1 = spend(CARD, day, rupees(250), id = "s1").from("ZZTEST", listed = false, minute = 0)
        val bank1 = spend(CARD, day, rupees(250), id = "b1").from("NWBANK", listed = true, minute = 1)
        val shop2 = spend(CARD, day, rupees(250), id = "s2").from("ZZTEST", listed = false, minute = 3)
        val bank2 = spend(CARD, day, rupees(250), id = "b2").from("NWBANK", listed = true, minute = 4)
        val r = run(shop1, bank1, shop2, bank2)
        assertEquals(listOf(bank1, bank2), r.kept)
        assertEquals(mapOf(EventId("s1") to EventId("b1"), EventId("s2") to EventId("b2")), r.duplicateOf)
    }

    @Test
    fun `differing upi references are never grouped, one missing reference is`() {
        assertNothingRemoved(
            spend(CARD, day, rupees(250), upiRef = "600000000001", id = "a").from("NWBANK", listed = true, minute = 0),
            spend(CARD, day, rupees(250), upiRef = "600000000002", id = "b").from("ZZTEST", listed = false, minute = 1),
        )
        origins.clear()
        val bank = spend(CARD, day, rupees(250), upiRef = "600000000001", id = "a").from("NWBANK", listed = true, minute = 0)
        val noRef = spend(CARD, day, rupees(250), id = "b").from("ZZTEST", listed = false, minute = 1)
        val sameRef = spend(CARD, day, rupees(250), upiRef = " 600000000001 ", id = "c").from("MRDNBK", listed = false, minute = 2)
        assertEquals(listOf(bank), run(bank, noRef, sameRef).kept)
    }

    @Test
    fun `instrument, type and amount must all match`() {
        assertNothingRemoved(
            spend(CARD, day, rupees(250), id = "a").from("NWBANK", listed = true, minute = 0),
            spend(BANK, day, rupees(250), id = "b").from("ZZTEST", listed = false, minute = 1),
            spend(CARD, day, rupees(251), id = "c").from("ZZTEST", listed = false, minute = 1),
            refund(CARD, day, rupees(250), id = "d").from("MRDNBK", listed = false, minute = 1),
            payment(CARD, day, rupees(250), id = "e").from("LKSHOR", listed = false, minute = 1),
        )
    }

    @Test
    fun `refunds and payments are grouped like spends`() {
        val r1 = refund(CARD, day, rupees(40), id = "r1").from("ZZTEST", listed = false, minute = 0)
        val r2 = refund(CARD, day, rupees(40), id = "r2").from("NWBANK", listed = true, minute = 1)
        val p1 = payment(CARD, day, rupees(900), id = "p1").from("NWBANK", listed = true, minute = 0)
        val p2 = payment(CARD, day, rupees(900), id = "p2").from("ZZTEST", listed = false, minute = 1)
        assertEquals(listOf(r2, p1), run(r1, r2, p1, p2).kept)
    }

    @Test
    fun `events without an origin and other event types are left alone`() {
        val manual = spend(CARD, day, rupees(250), id = "a")
        val learned = spend(CARD, day, rupees(250), id = "b").from("ZZTEST", listed = false, minute = 0)
        val b1 = balance(CARD, day, BalanceKind.OUTSTANDING, rupees(250), id = "c").from("ZZTEST", listed = false, minute = 0)
        val b2 = balance(CARD, day, BalanceKind.OUTSTANDING, rupees(250), id = "d").from("MRDNBK", listed = false, minute = 1)
        assertNothingRemoved(manual, learned, b1, b2)
    }

    @Test
    fun `a removed event's balance is re-emitted`() {
        val reading = BalanceReading(BalanceKind.AVAILABLE_CREDIT_LIMIT, rupees(9750))
        val shop = spend(CARD, day, rupees(250), id = "a", balanceAfter = reading).from("ZZTEST", listed = false, minute = 0)
        val bank = spend(CARD, day, rupees(250), id = "b").from("NWBANK", listed = true, minute = 1)
        val r = run(shop, bank)
        assertEquals(listOf(bank), r.kept)
        val reemitted = r.readingsFromRemoved.single() as BalanceUpdate
        assertEquals(EventId("a#balance"), reemitted.id)
        assertEquals(CARD, reemitted.instrumentId)
        assertEquals(shop.occurredAt, reemitted.occurredAt)
        assertEquals(shop.source, reemitted.source)
        assertEquals(reading, reemitted.reading)
    }

    @Test
    fun `empty input gives an empty result`() {
        val r = run()
        assertTrue(r.kept.isEmpty() && r.duplicateOf.isEmpty() && r.readingsFromRemoved.isEmpty())
    }

    /**
     * Random ledgers over a few senders, amounts and minutes. Whatever the order of the input: the same events are
     * removed for the same reasons, `kept` is the input minus the removed in input order, and every group the result
     * implies obeys the rules (distinct senders, at most one listed and it is the one kept, one instrument, type and
     * amount, no gap over ten minutes, no clash of UPI references).
     */
    @Test
    fun `result does not depend on input order and every group obeys the rules`() {
        val rnd = Random(20261225)
        val senders = listOf("NWBANK" to true, "TDWTRB" to true, "MRDNBK" to false, "LKSHOR" to false, "ZZTEST" to false)
        val base: Instant = at(day, "10:00")
        repeat(300) { round ->
            origins.clear()
            val events = List(rnd.nextInt(2, 14)) { i ->
                val on = if (rnd.nextInt(4) == 0) BANK else CARD
                val amount = rupees(listOf(100L, 250L).random(rnd))
                val ref = listOf(null, null, "600000000001", "600000000002").random(rnd)
                val reading = if (rnd.nextBoolean()) BalanceReading(BalanceKind.AVAILABLE_CREDIT_LIMIT, rupees(1000L + i)) else null
                val id = "r$round-$i"
                val e: Event = when (rnd.nextInt(5)) {
                    0 -> refund(on, day, amount, upiRef = ref, id = id, balanceAfter = reading)
                    1 -> payment(on, day, amount, id = id, balanceAfter = reading)
                    else -> spend(on, day, amount, upiRef = ref, id = id, balanceAfter = reading)
                }
                if (rnd.nextInt(8) != 0) {
                    val (key, listed) = senders.random(rnd)
                    origins[e.id] = EventOrigin(key, listed, base.plusSeconds(rnd.nextLong(0, 45 * 60)))
                }
                e
            }
            val expected = dedupe.dedupe(events) { origins[it] }
            checkGroups(events, expected)
            repeat(5) {
                val shuffled = events.shuffled(rnd)
                val r = dedupe.dedupe(shuffled) { origins[it] }
                assertEquals(expected.duplicateOf, r.duplicateOf, "round $round")
                assertEquals(shuffled.filter { it.id !in expected.duplicateOf }, r.kept, "round $round")
                assertEquals(expected.readingsFromRemoved.toSet(), r.readingsFromRemoved.toSet(), "round $round")
            }
        }
    }

    private fun checkGroups(events: List<Event>, r: DedupResult) {
        val byId = events.associateBy { it.id }
        assertEquals(events.filter { it.id !in r.duplicateOf }, r.kept)
        assertEquals(
            events.filter { it.id in r.duplicateOf && it.reading != null }.map { EventId("${it.id.value}#balance") },
            r.readingsFromRemoved.map { it.id },
        )
        for ((keptId, removedIds) in r.duplicateOf.entries.groupBy({ it.value }, { it.key })) {
            assertTrue(keptId !in r.duplicateOf, "the kept event is itself removed")
            val members = (removedIds + keptId).map { byId.getValue(it) }
            val origin = members.associateWith { origins.getValue(it.id) }
            assertEquals(1, members.map { Triple(it.instrumentId, it::class, amountOf(it)) }.distinct().size)
            assertEquals(members.size, origin.values.map { it.senderKey }.distinct().size, "a sender twice in a group")
            val listed = members.filter { origin.getValue(it).listed }
            assertTrue(listed.size <= 1, "two listed senders grouped")
            val arrival = compareBy<Event>({ origin.getValue(it).receivedAt }, { it.id.value })
            assertEquals(listed.singleOrNull() ?: members.minWith(arrival), byId.getValue(keptId))
            val times = origin.values.map { it.receivedAt }.sorted()
            assertTrue(times.zipWithNext().all { (a, b) -> !b.isAfter(a.plusSeconds(600)) }, "gap over ten minutes")
            assertTrue(members.mapNotNull { upiRefOf(it) }.distinct().size <= 1, "clashing UPI references")
        }
    }

    private fun amountOf(e: Event) = when (e) {
        is dev.thecodepapaya.cardmaxxing.core.model.Spend -> e.amount
        is dev.thecodepapaya.cardmaxxing.core.model.Refund -> e.amount
        is dev.thecodepapaya.cardmaxxing.core.model.PaymentReceived -> e.amount
        else -> error("not a payment event: $e")
    }

    private fun upiRefOf(e: Event) = when (e) {
        is dev.thecodepapaya.cardmaxxing.core.model.Spend -> e.upiRef
        is dev.thecodepapaya.cardmaxxing.core.model.Refund -> e.upiRef
        else -> null
    }
}
