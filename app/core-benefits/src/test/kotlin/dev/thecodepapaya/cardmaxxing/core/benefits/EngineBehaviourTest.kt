package dev.thecodepapaya.cardmaxxing.core.benefits

import dev.thecodepapaya.cardmaxxing.core.model.BenefitType
import dev.thecodepapaya.cardmaxxing.core.model.BenefitUsageLogged
import dev.thecodepapaya.cardmaxxing.core.model.EntitlementState
import dev.thecodepapaya.cardmaxxing.core.model.EntitlementStatus
import dev.thecodepapaya.cardmaxxing.core.model.Event
import dev.thecodepapaya.cardmaxxing.core.model.EventId
import dev.thecodepapaya.cardmaxxing.core.model.EventSource
import dev.thecodepapaya.cardmaxxing.core.model.ForeignAmount
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentId
import dev.thecodepapaya.cardmaxxing.core.model.Paise
import dev.thecodepapaya.cardmaxxing.core.model.Rail
import dev.thecodepapaya.cardmaxxing.core.model.Refund
import dev.thecodepapaya.cardmaxxing.core.model.RupeeEstimate
import dev.thecodepapaya.cardmaxxing.core.model.RupeeSource
import dev.thecodepapaya.cardmaxxing.core.model.Spend
import dev.thecodepapaya.cardmaxxing.core.model.catalog.BenefitRule
import dev.thecodepapaya.cardmaxxing.core.model.estimated
import dev.thecodepapaya.cardmaxxing.core.model.withRupees
import java.time.Instant
import java.time.LocalDate
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Behaviour beyond the shared fixtures. Every SMS-derived value here is synthetic. */
class EngineBehaviourTest {
    private val engine = DefaultBenefitsEngine()
    private val cardA = InstrumentId("card-a")

    private fun BenefitsFixture.run(
        catalog: dev.thecodepapaya.cardmaxxing.core.model.catalog.CatalogSnapshot = this.catalog,
        instruments: List<dev.thecodepapaya.cardmaxxing.core.model.Instrument> = this.instruments,
        statementDays: Map<InstrumentId, Int> = this.statementDays,
        events: List<dev.thecodepapaya.cardmaxxing.core.model.Event> = this.events,
        asOf: LocalDate = this.asOf,
    ) = engine.evaluate(catalog, instruments, statementDays, events, asOf)

    private fun spend(id: String, at: String, amount: Long, category: String? = "travel", rail: Rail = Rail.CARD) = Spend(
        id = EventId(id),
        instrumentId = cardA,
        occurredAt = Instant.parse(at),
        source = EventSource.Manual,
        amount = Paise(amount),
        rail = rail,
        merchantRaw = "SAMPLE TRAVELS",
        merchantKey = "sample travels",
        category = category,
        upiRef = null,
        balanceAfter = null,
    )

    private fun refund(id: String, at: String, amount: Long) = Refund(
        id = EventId(id),
        instrumentId = cardA,
        occurredAt = Instant.parse(at),
        source = EventSource.Manual,
        amount = Paise(amount),
        rail = Rail.CARD,
        merchantRaw = "SAMPLE TRAVELS",
        merchantKey = "sample travels",
        category = "travel",
        upiRef = null,
        originalEventId = null,
        isReversal = false,
        balanceAfter = null,
    )

    private fun logged(id: String, at: String, type: BenefitType = BenefitType.DOMESTIC_AIRPORT_LOUNGE, count: Int = 1) =
        BenefitUsageLogged(EventId(id), cardA, Instant.parse(at), EventSource.Manual, type, count)

    @Test
    fun `result does not depend on input order and is repeatable`() {
        for (file in Fixtures.files()) {
            val f = Fixtures.load(file)
            val a = f.run()
            val b = f.run(instruments = f.instruments.reversed(), events = f.events.reversed())
            assertEquals(a, b, file.name)
            assertEquals(a, f.run(), file.name)
        }
    }

    @Test
    fun `usage and spend after as-of are ignored`() {
        val f = Fixtures.load("05-")
        val later = f.events + logged("late-use", "2026-12-21T06:30:00Z") +
            spend("late-spend", "2026-12-21T06:30:00Z", 99_00_000)
        assertEquals(f.expected, f.run(events = later))
    }

    @Test
    fun `usage is counted by benefit type and only in the current period`() {
        val f = Fixtures.load("01-")
        val extra = f.events +
            logged("rail", "2026-12-16T06:30:00Z", type = BenefitType.RAILWAY_LOUNGE) +
            logged("old", "2026-10-01T06:30:00Z", count = 2)
        assertEquals(f.expected, f.run(events = extra))

        val exhausted = f.run(events = f.events + logged("u4", "2026-12-20T06:30:00Z"))
        val e = exhausted.entitlements.single()
        assertEquals(EntitlementStatus.EXHAUSTED, e.status)
        assertEquals(0, e.available)
        assertEquals(3, e.used)
        assertEquals("0 domestic airport lounge visits left this month on Northwind Aurora Credit x4401: all 3 used", e.explanation)
        assertEquals("0 domestic airport lounge visits available", exhausted.totals.single().explanation)
        assertTrue(exhausted.totals.single().contributions.isEmpty())
    }

    private fun EntitlementState.sureOfAll() = copy(entitlements = entitlements.map { it.copy(gate = it.gate?.copy(estimatedPaise = Paise.ZERO)) })

    @Test
    fun `a spend not in rupees yet counts toward no gate or cap until it has a rupee value, and an estimate is one`() {
        val locked = Fixtures.load("04-")
        val abroad = spend("usd", "2026-11-10T06:30:00Z", 0).copy(foreign = ForeignAmount(100_000_00, "USD"), international = true)
        assertEquals(locked.expected, locked.run(events = locked.events + abroad))
        // The bank's figure, the user's or an estimate then counts exactly as a spend in rupees does.
        val rupees = Paise(10_000_000_00)
        for (from in RupeeSource.entries) {
            val known = locked.run(events = locked.events + abroad.withRupees(rupees, from))
            assertEquals(locked.run(events = locked.events + spend("usd", "2026-11-10T06:30:00Z", rupees.value)), known.sureOfAll())
            assertTrue(known.entitlements.none { it.status == EntitlementStatus.LOCKED }, "$from")
        }
        // What a gate owes to estimates is told apart, so the app can say that it may change.
        fun part(e: Event) = locked.run(events = locked.events + e).entitlements.mapNotNull { it.gate?.estimatedPaise }.toSet()
        assertEquals(setOf(rupees), part(abroad.withRupees(rupees, RupeeSource.ESTIMATED)))
        assertEquals(setOf(Paise.ZERO), part(abroad.withRupees(rupees, RupeeSource.POSTED)))
        val capped = Fixtures.load("07-")
        val first = capped.events.filterIsInstance<Spend>()[1] // in the cycle that is asked about
        val open = abroad.copy(occurredAt = first.occurredAt, instrumentId = first.instrumentId, category = first.category)
        assertEquals(capped.expected, capped.run(events = capped.events + open))
        // An estimate fills a cap exactly as the same rupees do.
        val estimated = open.estimated(RupeeEstimate(84_000_000, LocalDate.of(2026, 12, 1), 350)) as Spend
        assertEquals(Paise(8_694_000_00), estimated.amount)
        val inRupees = capped.run(events = listOf(open.copy(amount = estimated.amount, foreign = null)))
        assertEquals(inRupees, capped.run(events = listOf<Event>(estimated)))
        assertEquals(EntitlementStatus.CAPPED, inRupees.entitlements.single().status)
        assertTrue(capped.run(events = listOf(open)).entitlements.single().status != EntitlementStatus.CAPPED)
    }

    @Test
    fun `over-use never makes available negative`() {
        val f = Fixtures.load("01-")
        val e = f.run(events = f.events + logged("many", "2026-12-20T06:30:00Z", count = 5)).entitlements.single()
        assertEquals(0, e.available)
        assertEquals(7, e.used)
        assertEquals(EntitlementStatus.EXHAUSTED, e.status)
    }

    @Test
    fun `archived instruments are skipped`() {
        val f = Fixtures.load("01-")
        val state = f.run(instruments = f.instruments.map { it.copy(archived = true) })
        assertTrue(state.entitlements.isEmpty())
        assertTrue(state.totals.isEmpty())
    }

    @Test
    fun `instrument mapped to a product missing from the catalog is skipped`() {
        val f = Fixtures.load("01-")
        val state = f.run(instruments = f.instruments.map { it.copy(productId = "nwb-unknown-credit") })
        assertTrue(state.entitlements.isEmpty())
    }

    @Test
    fun `rules outside their effective dates do not apply`() {
        val f = Fixtures.load("01-")
        val expired = f.catalog.copy(
            benefitRules = f.catalog.benefitRules.map { it.copy(effectiveTo = LocalDate.parse("2026-12-22")) },
        )
        assertTrue(f.run(catalog = expired).entitlements.isEmpty())
        val endsToday = f.catalog.copy(
            benefitRules = f.catalog.benefitRules.map { it.copy(effectiveTo = LocalDate.parse("2026-12-23")) },
        )
        assertEquals(f.expected, f.run(catalog = endsToday))
    }

    @Test
    fun `overlapping versions of a series take the latest effective_from`() {
        val f = Fixtures.load("01-")
        val v1 = f.catalog.benefitRules.single()
        val v2: BenefitRule = v1.copy(id = v1.id.replace(".v1", ".v2"), quota = 5, effectiveFrom = LocalDate.parse("2026-06-01"))
        val state = f.run(catalog = f.catalog.copy(benefitRules = listOf(v2, v1)))
        val e = state.entitlements.single()
        assertEquals(v2.id, e.ruleId)
        assertEquals(3, e.available)
        assertEquals(
            "3 domestic airport lounge visits this month on Northwind Aurora Credit x4401: included with the card (2 of 5 used)",
            e.explanation,
        )
    }

    @Test
    fun `refunds larger than spend floor the gate spend at zero`() {
        val f = Fixtures.load("05-")
        val events = f.events + refund("r1", "2026-12-12T06:30:00Z", 50_00_000_00)
        val e = f.run(events = events).entitlements.single()
        assertEquals(Paise(0), e.gate!!.eligibleSpendPaise)
        assertEquals(EntitlementStatus.LOCKED, e.status)
        assertEquals(
            "0 domestic airport lounge visits this quarter on Northwind Aurora Credit x4401: spend ₹1,00,000 more this quarter to unlock 2",
            e.explanation,
        )
    }

    @Test
    fun `excluded categories and UPI switch apply to gates`() {
        val f = Fixtures.load("05-")
        // 05 has spend of 1,04,000 against a 1,00,000 gate. A fuel spend (excluded) would not help if we removed travel.
        val withoutTravel = f.events.filterNot { it.id.value == "s3" }
        val base = f.run(events = withoutTravel).entitlements.single()
        assertEquals(EntitlementStatus.LOCKED, base.status)
        val withFuel = f.run(events = withoutTravel + spend("fuel", "2026-12-12T06:30:00Z", 50_00_000, category = "fuel"))
        assertEquals(base, withFuel.entitlements.single())
        // An uncategorised spend is never excluded.
        val withNull = f.run(events = withoutTravel + spend("nul", "2026-12-12T06:30:00Z", 50_00_000, category = null))
        assertEquals(EntitlementStatus.UNLOCKED, withNull.entitlements.single().status)
        // UPI spend counts on this rule (upi_spend_counts true); switch it off and it no longer does.
        val upiEvents = withoutTravel + spend("upi", "2026-12-12T06:30:00Z", 50_00_000, rail = Rail.UPI)
        assertEquals(EntitlementStatus.UNLOCKED, f.run(events = upiEvents).entitlements.single().status)
        val noUpi = f.catalog.copy(benefitRules = f.catalog.benefitRules.map { it.copy(upiSpendCounts = false) })
        assertEquals(EntitlementStatus.LOCKED, f.run(catalog = noUpi, events = upiEvents).entitlements.single().status)
    }

    @Test
    fun `day boundaries use India time`() {
        val f = Fixtures.load("05-")
        val withoutTravel = f.events.filterNot { it.id.value == "s3" }
        // 18:40 UTC on 20 Dec is 00:10 IST on 21 Dec: after as-of, ignored.
        val late = f.run(events = withoutTravel + spend("late", "2026-12-20T18:40:00Z", 50_00_000))
        assertEquals(EntitlementStatus.LOCKED, late.entitlements.single().status)
        // 18:20 UTC on 20 Dec is 23:50 IST on 20 Dec: counts.
        val inTime = f.run(events = withoutTravel + spend("ok", "2026-12-20T18:20:00Z", 50_00_000))
        assertEquals(EntitlementStatus.UNLOCKED, inTime.entitlements.single().status)
    }

    @Test
    fun `statement days come only from the map`() {
        val f = Fixtures.load("07-")
        val noDays = f.run(statementDays = emptyMap()).entitlements.single()
        assertEquals(EntitlementStatus.NEEDS_SETUP, noDays.status)
        assertEquals(null, noDays.period)
        assertEquals(null, noDays.earn)
        assertTrue(noDays.explanation.endsWith(": needs the statement day"))
    }

    @Test
    fun `an out-of-range statement day is treated as missing instead of throwing`() {
        val f = Fixtures.load("07-")
        for (bad in listOf(0, 32, -5)) {
            val state = f.run(statementDays = f.statementDays.mapValues { bad })
            val e = state.entitlements.single()
            assertEquals(EntitlementStatus.NEEDS_SETUP, e.status, "statement day $bad")
            assertEquals(null, e.period)
            assertTrue(e.explanation.endsWith(": needs the statement day"))
        }
    }

    @Test
    fun `quota on a non-lounge benefit type uses the generic noun`() {
        val f = Fixtures.load("01-")
        val other = f.catalog.copy(
            benefitRules = f.catalog.benefitRules.map { it.copy(benefitType = BenefitType.OTHER, title = "Spa visits") },
        )
        val events = listOf(logged("spa", "2026-12-04T06:30:00Z", type = BenefitType.OTHER))
        val state = f.run(catalog = other, events = events)
        assertEquals("2 uses this month on Northwind Aurora Credit x4401: included with the card (1 of 3 used)", state.entitlements.single().explanation)
        assertEquals("2 uses available: 2 on Northwind Aurora Credit x4401 this month", state.totals.single().explanation)
    }
}
