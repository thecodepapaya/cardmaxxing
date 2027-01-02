package dev.thecodepapaya.cardmaxxing.core.domain

import dev.thecodepapaya.cardmaxxing.core.domain.TestData.CARD
import dev.thecodepapaya.cardmaxxing.core.domain.TestData.CARD2
import dev.thecodepapaya.cardmaxxing.core.domain.TestData.at
import dev.thecodepapaya.cardmaxxing.core.domain.TestData.balance
import dev.thecodepapaya.cardmaxxing.core.domain.TestData.instrument
import dev.thecodepapaya.cardmaxxing.core.domain.TestData.refund
import dev.thecodepapaya.cardmaxxing.core.domain.TestData.rupees
import dev.thecodepapaya.cardmaxxing.core.domain.TestData.spend
import dev.thecodepapaya.cardmaxxing.core.model.Abroad
import dev.thecodepapaya.cardmaxxing.core.model.BalanceBasis
import dev.thecodepapaya.cardmaxxing.core.model.BalanceKind
import dev.thecodepapaya.cardmaxxing.core.model.BalanceReading
import dev.thecodepapaya.cardmaxxing.core.model.Event
import dev.thecodepapaya.cardmaxxing.core.model.EventId
import dev.thecodepapaya.cardmaxxing.core.model.EventSource
import dev.thecodepapaya.cardmaxxing.core.model.FeeKind
import dev.thecodepapaya.cardmaxxing.core.model.ForeignAmount
import dev.thecodepapaya.cardmaxxing.core.model.Instrument
import dev.thecodepapaya.cardmaxxing.core.model.MoneyEvent
import dev.thecodepapaya.cardmaxxing.core.model.Paise
import dev.thecodepapaya.cardmaxxing.core.model.ParserVersion
import dev.thecodepapaya.cardmaxxing.core.model.Rail
import dev.thecodepapaya.cardmaxxing.core.model.RawSmsId
import dev.thecodepapaya.cardmaxxing.core.model.RupeeEstimate
import dev.thecodepapaya.cardmaxxing.core.model.RupeeSource
import dev.thecodepapaya.cardmaxxing.core.model.Spend
import dev.thecodepapaya.cardmaxxing.core.model.estimated
import dev.thecodepapaya.cardmaxxing.core.model.withRupees
import dev.thecodepapaya.cardmaxxing.core.ports.DedupResult
import dev.thecodepapaya.cardmaxxing.core.ports.EventOrigin
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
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
    fun `a posting stands where its alert stood among events of one time`() {
        fun told(time: String) = EventSource.Sms(RawSmsId("0".repeat(64)), ParserVersion(1, 1), at("2026-12-05", time))
        val a = alert(on = "2026-12-05").copy(source = told("12:01"))
        val reading = balance(CARD, "2026-12-05", limit, rupees(40_000), id = "limit").copy(source = told("12:02")).arrived("2026-12-05", "12:02")
        val p = spend(CARD, "2026-12-07", Paise(210455), merchantKey = null, foreign = stated).copy(source = told("23:00")).arrived("2026-12-07")
        val now = DefaultBalanceTracker().estimate(CARD, limit, counted(a, reading, p).kept)!!
        assertEquals(rupees(40_000) to 0, now.amount to now.eventsApplied, "the bank's figure already has the payment in it")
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
        assertEquals(1, counted(a, posting("2026-12-15", merchant = null)).kept.size, "ten days later")
        assertEquals(2, counted(a, posting("2026-12-16", merchant = null)).kept.size, "eleven, and no shop named")
        assertEquals(1, counted(a, posting("2026-12-30")).kept.size, "25 days later, from the same shop")
        assertEquals(2, counted(a, posting("2026-12-31")).kept.size, "26")
        assertEquals(3, counted(a, posting("2026-12-20"), posting("2026-12-21")).kept.size, "two late ones: neither is taken")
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

    /** The alert with its estimate: 84 rupees a unit and the default fee with GST, so 25 dollars are ₹2,186.73. */
    private fun estimated(date: String = "2026-12-05", merchant: String? = "acme", on: String = date, hundredths: Long = 2500): Spend {
        val a = alert(date, merchant, ForeignAmount(hundredths, "USD"), on)
        return a.estimated(RupeeEstimate(84_000_000, a.date, RupeeEstimate.DEFAULT_MARKUP_BP, markupAssumed = true)) as Spend
    }

    @Test
    fun `the bank's posting takes the place of the estimate, and without one the estimate stays`() {
        val a = estimated()
        assertEquals(Paise(218_673), (counted(a).kept.single() as Spend).amount)
        fun posting(date: String, shop: String? = "acme") = spend(CARD, date, Paise(210_455), merchantKey = shop, foreign = stated).arrived(date)
        val one = counted(a, posting("2026-12-15")).kept.single() as Spend
        assertEquals(Paise(210_455) to ForeignAmount(2500, "USD", RupeeSource.POSTED), one.amount to one.foreign)
        assertTrue(a in counted(a, posting("2026-12-16", shop = null)).kept, "eleven days later and no shop: the estimate is kept as it was")
    }

    @Test
    fun `rupees alone post an estimate when they fit it and one more thing agrees`() {
        val a = estimated()
        fun posting(amount: Long, date: String = "2026-12-05", merchant: String = "acme", international: Boolean = false) =
            spend(CARD, date, Paise(amount), merchantKey = merchant).copy(international = international).arrived("2026-12-08", "18:00")
        fun joined(vararg p: Spend) = counted(a, *p).kept.size == p.size
        assertTrue(joined(posting(210_000)), "the same day; a card that adds no fee")
        assertTrue(joined(posting(210_000, "2026-12-08", international = true)), "another day, called international")
        assertFalse(joined(posting(210_000, "2026-12-08")), "another day and not called so: it may be another purchase")
        assertTrue(joined(posting(218_673)) && joined(posting(217_350)), "the fee with GST, and without: it may be a line of its own")
        assertTrue(joined(posting(205_553)) && joined(posting(229_606)), "from 6% below to 5% above")
        assertFalse(joined(posting(205_552)) || joined(posting(229_607)))
        assertFalse(joined(posting(50_000, international = true)), "what does not fit is another payment, whatever it is called")
        assertFalse(joined(posting(210_000, merchant = "other")))
        assertFalse(joined(posting(210_000), posting(211_000)), "two that fit: neither is taken")
        val twin = estimated().arrived("2026-12-05", "12:05")
        assertEquals(mapOf(a.id to "p"), counted(a, twin, posting(210_000)).duplicateOf.mapValues { "p" }, "two equal payments, one posted: one estimate is left")
        val both = counted(a, twin, posting(210_000), posting(211_000))
        assertEquals(421_000L, both.kept.sumOf { (it as Spend).amount.value }, "two equal payments, two postings: counted twice, not four times")
        assertEquals(5, counted(a, twin, posting(210_000), posting(211_000), posting(212_000)).kept.size, "one posting too many")
        assertEquals(3, counted(a, estimated(hundredths = 2510), posting(210_000)).kept.size, "two different payments it fits")
        // Two payments of one day, each posted in rupees: told apart by the amount.
        val b = estimated(hundredths = 4000)
        val (p, q) = posting(210_000) to posting(340_000)
        assertEquals(mapOf(a.id to p.id, b.id to q.id), counted(a, b, p, q).duplicateOf)
    }

    @Test
    fun `a late posting in rupees only must fit the estimate`() {
        val a = estimated()
        fun late(amount: Long, on: String = "2026-12-20", date: String = "2026-12-05", international: Boolean = false) =
            spend(CARD, date, Paise(amount), merchantKey = "acme").copy(international = international).arrived(on)
        assertEquals(1, counted(a, late(210_000)).kept.size, "the date of the payment")
        assertEquals(1, counted(a, late(210_000, date = "2026-12-20", international = true)).kept.size)
        assertEquals(2, counted(a, late(210_000, date = "2026-12-20")).kept.size, "neither its date nor called international")
        assertEquals(2, counted(a, late(210_000, on = "2026-12-31")).kept.size, "26 days")
        assertEquals(2, counted(alert(), late(210_000, international = true)).kept.size, "no value to compare with")
        // A monthly payment: last month's stays an estimate, this month's takes its own posting.
        val next = estimated("2027-01-05")
        val p = spend(CARD, "2027-01-06", Paise(211_000), merchantKey = "acme").copy(international = true).arrived("2027-01-06")
        assertEquals(mapOf(next.id to p.id), counted(a, next, p).duplicateOf)
    }

    @Test
    fun `what is on a card of another country has no rupees, whoever said them`() {
        fun on(abroad: Boolean, event: Spend, issuer: String = "sender:CORALISAE"): Spend {
            val card = instrument(CARD).copy(issuerId = issuer, abroad = Abroad("AED", "Coralis").takeIf { abroad })
            return CountedEvents(DefaultUpiDeduplicator(), DefaultCrossSenderDeduplicator()).of(listOf(event), listOf(card)) { origins[it] }.kept.single() as Spend
        }
        val told = estimated()
        val plain = told.copy(amount = Paise.ZERO, foreign = told.foreign!!.copy(rupees = null, estimate = null))
        assertEquals(plain, on(true, told))
        assertEquals(plain, on(true, told.withRupees(rupees(1_999), RupeeSource.USER) as Spend))
        assertEquals(plain, on(true, told.withRupees(rupees(1_999), RupeeSource.STATED) as Spend))
        val here = told.copy(foreign = null)
        assertEquals(here, on(true, here), "a payment in rupees is in the currency its message printed")
        assertEquals(told, on(false, told), "a card of this country")
        assertEquals(told, on(true, told, issuer = "northwind"), "its bank has been named")
    }

    @Test
    fun `a payment in rupees on a card of another country is never the posting of another one`() {
        val (a, p) = alert() to spend(CARD, "2026-12-05", rupees(2104), merchantKey = "acme").copy(international = true).arrived("2026-12-06", "18:00")
        val card = instrument(CARD).copy(issuerId = "sender:CORALISAE", abroad = Abroad("AED", "Coralis"))
        fun of(i: Instrument) = CountedEvents(DefaultUpiDeduplicator(), DefaultCrossSenderDeduplicator()).of(listOf(a, p), listOf(i)) { origins[it] }
        assertEquals(mapOf(a.id to p.id), of(card.copy(abroad = null)).duplicateOf)
        assertEquals(listOf<Event>(a, p), of(card).kept)
    }

    @Test
    fun `a fee the bank reports by itself is not in the estimate too`() {
        val a = estimated()
        fun fee(amount: Long, on: String = "2026-12-06", kind: FeeKind = FeeKind.FOREX_MARKUP) = TestData.fee(CARD, on, Paise(amount), kind).arrived(on)
        fun value(vararg e: Event) = (counted(a, *e).kept.first { it.id == a.id } as Spend).amount
        assertEquals(rupees(2100), value(fee(7_350)), "3.5%")
        assertEquals(rupees(2100), value(fee(8_673)), "3.5% and the tax on it")
        assertEquals(rupees(2100), value(fee(4_200)), "the card's own fee, not known, is 2%")
        assertTrue((counted(a, fee(7_350)).kept.first { it.id == a.id } as Spend).foreign!!.estimate!!.feeApart)
        // The tax on it as a line of its own, under either name: both lines count, and the estimate holds neither.
        for (kind in listOf(FeeKind.TAX, FeeKind.FOREX_MARKUP)) {
            val all = counted(a, fee(7_350), fee(1_323, kind = kind)).kept.filterIsInstance<MoneyEvent>()
            assertEquals(Paise(218_673), Paise(all.sumOf { it.amount.value }), "what the estimate was with the fee in it")
        }
        for (other in listOf(fee(50_000), fee(1_000), fee(7_350, on = "2026-12-16"), fee(7_350, on = "2026-12-04"), fee(7_350, kind = FeeKind.OTHER))) {
            assertEquals(a.amount, value(other))
        }
        assertEquals(a.amount, value(fee(7_350), fee(7_400)), "two that could be it")
        assertEquals(a.amount, value(estimated().arrived("2026-12-05", "12:05"), fee(7_350)), "two payments it could be of")
        val posted = spend(CARD, "2026-12-05", rupees(2_100), merchantKey = "other", foreign = stated).arrived("2026-12-05")
        assertEquals(a.amount, value(posted, fee(7_350)), "one of them told in rupees")
        // A fee the catalog states is known: another figure is another fee.
        val known = alert().let { it.estimated(RupeeEstimate(84_000_000, it.date, 200)) } as Spend
        fun own(amount: Long) = (counted(known, fee(amount)).kept.first { it.id == known.id } as Spend).amount
        assertEquals(rupees(2100), own(4_956))
        assertEquals(known.amount, own(7_350))
    }

    @Test
    fun `an estimate is told apart from rupees when one payment is told twice`() {
        val bank = estimated()
        val shop = estimated(merchant = null).arrived("2026-12-05", "12:03", "SHOPPE", listed = false)
        val cross = DefaultCrossSenderDeduplicator()
        assertEquals(listOf(bank.id), cross.dedupe(listOf(bank, shop)) { origins[it] }.kept.map { it.id })
        val same = spend(CARD, "2026-12-05", bank.amount, merchantKey = null).arrived("2026-12-05", "12:03", "SHOPPE", listed = false)
        assertEquals(2, cross.dedupe(listOf(bank, same)) { origins[it] }.kept.size, "equal to a guess is not equal")
        // One UPI payment, estimated with one fee on one card's copy and another on the other's.
        val upi = bank.copy(upiRef = "600112345678")
        val other = upi.copy(id = EventId("copy"), amount = rupees(2100), instrumentId = CARD2)
        assertEquals(1, DefaultUpiDeduplicator().dedupe(listOf(upi, other), listOf(instrument(CARD), instrument(CARD2))).kept.size)
    }

    @Test
    fun `the limit is an estimate until the bank states it, and a settled payment is taken off once`() {
        val before = balance(CARD, "2026-12-04", limit, rupees(50_000))
        val a = alert()
        fun left(r: DedupResult) = DefaultBalanceTracker().estimate(CARD, limit, r.kept + r.readingsFromRemoved)!!
        assertEquals(rupees(50_000) to BalanceBasis.ESTIMATED, left(counted(before, a)).let { it.amount to it.basis })
        assertEquals(Paise(4_781_327) to BalanceBasis.ESTIMATED, left(counted(before, estimated())).let { it.amount to it.basis })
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
