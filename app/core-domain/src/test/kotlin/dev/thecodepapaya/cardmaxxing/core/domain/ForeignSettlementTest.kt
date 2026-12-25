package dev.thecodepapaya.cardmaxxing.core.domain

import dev.thecodepapaya.cardmaxxing.core.domain.TestData.CARD
import dev.thecodepapaya.cardmaxxing.core.domain.TestData.CARD2
import dev.thecodepapaya.cardmaxxing.core.domain.TestData.at
import dev.thecodepapaya.cardmaxxing.core.domain.TestData.balance
import dev.thecodepapaya.cardmaxxing.core.domain.TestData.instrument
import dev.thecodepapaya.cardmaxxing.core.domain.TestData.refund
import dev.thecodepapaya.cardmaxxing.core.domain.TestData.rupees
import dev.thecodepapaya.cardmaxxing.core.domain.TestData.spend
import dev.thecodepapaya.cardmaxxing.core.model.BalanceBasis
import dev.thecodepapaya.cardmaxxing.core.model.BalanceKind
import dev.thecodepapaya.cardmaxxing.core.model.BalanceReading
import dev.thecodepapaya.cardmaxxing.core.model.Event
import dev.thecodepapaya.cardmaxxing.core.model.EventId
import dev.thecodepapaya.cardmaxxing.core.model.ForeignAmount
import dev.thecodepapaya.cardmaxxing.core.model.Paise
import dev.thecodepapaya.cardmaxxing.core.model.Rail
import dev.thecodepapaya.cardmaxxing.core.model.RupeeSource
import dev.thecodepapaya.cardmaxxing.core.model.Spend
import dev.thecodepapaya.cardmaxxing.core.ports.DedupResult
import dev.thecodepapaya.cardmaxxing.core.ports.EventOrigin
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith

/** A payment told in dollars and posted in rupees is one payment (phone-data-model.md 8.8). Everything is invented. */
@ExtendWith(ResetTestIds::class)
class ForeignSettlementTest {
    private val origins = HashMap<EventId, EventOrigin>()
    private val usd = ForeignAmount(2500, "USD")
    private val stated = usd.copy(rupees = RupeeSource.STATED)
    private val limit = BalanceKind.AVAILABLE_CREDIT_LIMIT

    private fun <E : Event> E.arrived(date: String, time: String = "12:00", sender: String = "NWBANK", listed: Boolean = true): E {
        origins[id] = EventOrigin(sender, listed, at(date, time))
        return this
    }

    private fun counted(vararg events: Event): DedupResult {
        val c = CountedEvents(DefaultUpiDeduplicator(), DefaultCrossSenderDeduplicator())
        val cards = listOf(instrument(CARD), instrument(CARD2, last4 = "9999"))
        val out = c.of(events.toList(), cards) { origins[it] }
        val back = c.of(events.reversed(), cards) { origins[it] }
        assertEquals(out.kept.toSet() to out.duplicateOf, back.kept.toSet() to back.duplicateOf, "the order of the input does not matter")
        return out
    }

    private fun alert(date: String = "2026-12-05", merchant: String? = "acme", foreign: ForeignAmount = usd, on: String = date, balanceAfter: BalanceReading? = null) =
        spend(CARD, date, Paise.ZERO, merchantKey = merchant, foreign = foreign, balanceAfter = balanceAfter).arrived(on)

    @Test
    fun `a posting that states the same dollars settles the alert, days later and under no other name`() {
        val a = alert()
        val p = spend(CARD, "2026-12-07", Paise(210455), merchantKey = null, foreign = stated).arrived("2026-12-07")
        val out = counted(a, p)
        val one = out.kept.single() as Spend
        assertEquals(p.id to Paise(210455), one.id to one.amount)
        assertEquals(RupeeSource.POSTED, one.foreign?.rupees)
        assertEquals("acme" to a.occurredAt, one.merchantKey to one.occurredAt)
        assertEquals(mapOf(a.id to p.id), out.duplicateOf)
    }

    @Test
    fun `a posting in rupees only settles it when shop, card, day and rail agree and there is one of each`() {
        val a = alert()
        fun posting(merchant: String = "acme", date: String = "2026-12-05", time: String = "18:00", rail: Rail = Rail.CARD, amount: Long = 2104) =
            spend(CARD, date, rupees(amount), merchantKey = merchant, rail = rail).copy(international = true).arrived("2026-12-06", time)
        val p = posting()
        assertEquals(listOf(p.id), counted(a, p).kept.map { it.id })
        for (other in listOf(posting(merchant = "other"), posting(date = "2026-12-06"), posting(rail = Rail.UPI))) assertEquals(2, counted(a, other).kept.size)
        assertEquals(3, counted(a, p, posting(time = "19:00", amount = 90)).kept.size, "two that could be it: neither is taken")
        assertEquals(3, counted(a, alert(foreign = ForeignAmount(900, "USD")), p).kept.size, "two alerts")
        val before = spend(CARD, "2026-12-05", rupees(2104), merchantKey = "acme").copy(international = true).arrived("2026-12-04")
        assertEquals(2, counted(a, before).kept.size, "a posting does not come first")
    }

    @Test
    fun `an unrelated rupee purchase at the same shop on the same day is not taken for the posting`() {
        val a = alert()
        val chai = spend(CARD, "2026-12-05", rupees(500), merchantKey = "acme").arrived("2026-12-05", "18:00")
        val out = counted(a, chai)
        assertEquals(setOf(a.id, chai.id), out.kept.map { it.id }.toSet())
        assertEquals(listOf(ForeignSum("USD", 2500)), notInRupees(out.kept))
        // The real posting still finds its alert with that purchase about.
        val p = spend(CARD, "2026-12-05", rupees(2104), merchantKey = "acme", foreign = stated).arrived("2026-12-06")
        assertEquals(mapOf(a.id to p.id), counted(a, chai, p).duplicateOf)
    }

    @Test
    fun `a posting goes to the alert of its own date, also when an earlier one is open`() {
        val a = alert("2026-12-05")
        val b = alert("2026-12-07")
        val p = spend(CARD, "2026-12-07", Paise(210455), merchantKey = "acme", foreign = stated).arrived("2026-12-08")
        assertEquals(mapOf(b.id to p.id), counted(a, b, p).duplicateOf)
    }

    @Test
    fun `what is not certain is not joined`() {
        val a = alert()
        fun posting(date: String, merchant: String? = "acme", foreign: ForeignAmount = stated) =
            spend(CARD, date, Paise(210455), merchantKey = merchant, foreign = foreign).arrived(date)
        assertEquals(2, counted(a, posting("2026-12-16")).kept.size, "eleven days later")
        assertEquals(1, counted(a, posting("2026-12-15")).kept.size, "ten days later")
        assertEquals(2, counted(a, posting("2026-12-07", merchant = "other")).kept.size)
        assertEquals(2, counted(a, posting("2026-12-07", foreign = stated.copy(hundredths = 2600))).kept.size)
        assertEquals(2, counted(a, posting("2026-12-07", foreign = stated.copy(currency = "EUR"))).kept.size)
        val back = refund(CARD, "2026-12-07", Paise(210455), foreign = stated).arrived("2026-12-07")
        assertEquals(2, counted(a, back).kept.size, "a refund does not post a spend")
    }

    @Test
    fun `two equal purchases take one posting each`() {
        val a = alert("2026-12-05")
        val b = alert("2026-12-06")
        val p = spend(CARD, "2026-12-08", Paise(210455), merchantKey = "acme", foreign = stated).arrived("2026-12-08")
        val q = spend(CARD, "2026-12-08", Paise(210500), merchantKey = "acme", foreign = stated).arrived("2026-12-09")
        assertEquals(mapOf(a.id to p.id, b.id to q.id), counted(a, b, p, q).duplicateOf)
        assertEquals(listOf(ForeignSum("USD", 2500)), notInRupees(counted(a, b, p).kept))
    }

    @Test
    fun `the bank's posting wins over what the user typed`() {
        val a = alert().copy(amount = rupees(2000), foreign = usd.copy(rupees = RupeeSource.USER))
        assertEquals(rupees(2000), (counted(a).kept.single() as Spend).amount)
        val p = spend(CARD, "2026-12-07", Paise(210455), merchantKey = "acme", foreign = stated).arrived("2026-12-07")
        assertEquals(Paise(210455), (counted(a, p).kept.single() as Spend).amount)
    }

    @Test
    fun `the limit is an estimate until the bank states it, and a settled payment is taken off once`() {
        val before = balance(CARD, "2026-12-04", limit, rupees(50_000))
        val a = alert()
        fun left(r: DedupResult) = DefaultBalanceTracker().estimate(CARD, limit, r.kept + r.readingsFromRemoved)!!
        assertEquals(rupees(50_000) to BalanceBasis.ESTIMATED, left(counted(before, a)).let { it.amount to it.basis })
        // The bank's next reading includes the payment; the posting that follows must not take it off again.
        val reading = balance(CARD, "2026-12-06", limit, rupees(47_900))
        val p = spend(CARD, "2026-12-07", rupees(2_100), merchantKey = "acme", foreign = stated).arrived("2026-12-07")
        assertEquals(rupees(47_900) to BalanceBasis.OBSERVED, left(counted(before, a, reading, p)).let { it.amount to it.basis })
        assertEquals(rupees(47_900), left(counted(before, a, p)).amount)
        // Readings of both messages are kept, each at its own time.
        val r1 = alert(balanceAfter = BalanceReading(limit, rupees(48_000)))
        val p2 = p.copy(balanceAfter = BalanceReading(limit, rupees(40_000)))
        assertEquals(rupees(40_000), left(counted(before, r1, p2)).amount)
        assertEquals(rupees(48_000), left(counted(before, r1, p)).amount)
    }

    @Test
    fun `a shop's copy in dollars and the bank's are one payment`() {
        val bank = alert(on = "2026-12-05").arrived("2026-12-05", "12:00")
        val shop = alert(merchant = null).arrived("2026-12-05", "12:03", sender = "SHOPPE", listed = false)
        val rupees = spend(CARD, "2026-12-05", rupees(2_104), merchantKey = null, foreign = stated).arrived("2026-12-05", "12:04", "SHOPPE", listed = false)
        val cross = DefaultCrossSenderDeduplicator()
        assertEquals(listOf(bank.id), cross.dedupe(listOf(bank, shop)) { origins[it] }.kept.map { it.id })
        assertEquals(listOf(bank.id), cross.dedupe(listOf(bank, rupees)) { origins[it] }.kept.map { it.id })
        val other = alert(foreign = ForeignAmount(2500, "EUR")).arrived("2026-12-05", "12:03", sender = "SHOPPE", listed = false)
        assertEquals(2, cross.dedupe(listOf(bank, other)) { origins[it] }.kept.size, "25 dollars are not 25 euros, though both have no rupees")
    }

    @Test
    fun `what is not in rupees is summed per currency, refunds taken off, and in no rupee total`() {
        val events = listOf<Event>(
            alert(), alert(), refund(CARD, "2026-12-06", Paise.ZERO, foreign = ForeignAmount(1000, "USD")),
            alert(foreign = ForeignAmount(1450, "EUR")), refund(CARD, "2026-12-06", Paise.ZERO, foreign = ForeignAmount(1450, "EUR")),
            refund(CARD, "2026-12-06", Paise.ZERO, foreign = ForeignAmount(300, "GBP")),
            spend(CARD, "2026-12-06", rupees(100)), spend(CARD, "2026-12-06", rupees(200), foreign = stated),
        )
        assertEquals(listOf(ForeignSum("USD", 4000), ForeignSum("GBP", -300)), notInRupees(events))
        assertTrue(notInRupees(emptyList()).isEmpty())
        assertEquals(rupees(300).value, events.filterIsInstance<Spend>().sumOf { it.amount.value })
    }
}
