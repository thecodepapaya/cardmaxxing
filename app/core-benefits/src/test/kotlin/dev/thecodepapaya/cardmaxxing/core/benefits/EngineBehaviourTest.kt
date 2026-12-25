package dev.thecodepapaya.cardmaxxing.core.benefits

import dev.thecodepapaya.cardmaxxing.core.model.BenefitType
import dev.thecodepapaya.cardmaxxing.core.model.BenefitUsageLogged
import dev.thecodepapaya.cardmaxxing.core.model.DateWindow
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
import dev.thecodepapaya.cardmaxxing.core.model.catalog.GateMeasuredOver
import dev.thecodepapaya.cardmaxxing.core.model.catalog.PeriodType
import dev.thecodepapaya.cardmaxxing.core.model.catalog.QuotaLimit
import dev.thecodepapaya.cardmaxxing.core.model.catalog.SpendGate
import dev.thecodepapaya.cardmaxxing.core.model.catalog.SpendRegion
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

    private fun logged(id: String, at: String, type: BenefitType = BenefitType.DOMESTIC_AIRPORT_LOUNGE, count: Int = 1, series: String? = null) =
        BenefitUsageLogged(EventId(id), cardA, Instant.parse(at), EventSource.Manual, type, count, series)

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

    private fun EntitlementState.sureOfAll() = copy(entitlements = entitlements.map {
        it.copy(gate = it.gate?.copy(estimatedPaise = Paise.ZERO, unconverted = 0), earn = it.earn?.copy(unconverted = 0))
    })

    @Test
    fun `a spend not in rupees yet counts toward no gate or cap until it has a rupee value, and an estimate is one`() {
        val locked = Fixtures.load("04-")
        val abroad = spend("usd", "2026-11-10T06:30:00Z", 0).copy(foreign = ForeignAmount(100_000_00, "USD"), international = true)
        val without = locked.run(events = locked.events + abroad)
        assertEquals(locked.expected, without.sureOfAll())
        assertEquals(setOf(1), without.entitlements.mapNotNull { it.gate?.unconverted }.toSet(), "and the gate says that one is left out")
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
        assertEquals(capped.expected, capped.run(events = capped.events + open).sureOfAll())
        // An estimate fills a cap exactly as the same rupees do.
        val estimated = open.estimated(RupeeEstimate(84_000_000, LocalDate.of(2026, 12, 1), 350)) as Spend
        assertEquals(Paise(8_746_920_00), estimated.amount)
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

    /** Fixture 01's only rule as [change] makes it, on a card with [events]; as-of is 23 December 2026. */
    private fun evaluate(vararg events: Event, change: (BenefitRule) -> BenefitRule): EntitlementState {
        val f = Fixtures.load("01-")
        return f.run(catalog = f.catalog.copy(benefitRules = f.catalog.benefitRules.map(change)), events = events.toList())
    }

    private fun one(vararg events: Event, change: (BenefitRule) -> BenefitRule) = evaluate(*events, change = change).entitlements.single()

    @Test
    fun `every kind with a quota is counted under its own name`() {
        val names = mapOf(
            BenefitType.DOMESTIC_AIRPORT_LOUNGE to "domestic airport lounge visit", BenefitType.INTERNATIONAL_AIRPORT_LOUNGE to "international airport lounge visit",
            BenefitType.AIRPORT_LOUNGE to "airport lounge visit", BenefitType.RAILWAY_LOUNGE to "railway lounge visit",
            BenefitType.LOUNGE_GUEST_VISIT to "guest lounge visit", BenefitType.GOLF_ROUND to "golf round", BenefitType.GOLF_LESSON to "golf lesson",
            BenefitType.MEET_AND_GREET to "airport meet-and-greet", BenefitType.AIRPORT_TRANSFER to "airport transfer", BenefitType.SPA_VISIT to "spa visit",
            BenefitType.MOVIE_OFFER to "movie offer", BenefitType.DINING_OFFER to "dining offer",
        )
        for (type in BenefitType.entries) {
            val e = one(logged("u", "2026-12-04T06:30:00Z", type = type)) { it.copy(benefitType = type) }
            assertEquals("2 ${names[type] ?: "use"}s this month on Northwind Aurora Credit x4401: included with the card (1 of 3 used)", e.explanation)
        }
    }

    @Test
    fun `a described kind is only told, and with a gate it is reached by spending`() {
        for (type in BenefitType.entries.filter { it.isDescribed }) {
            val told = one { it.copy(benefitType = type, quota = null, period = null, rewardDescription = "Someone to call") }
            assertEquals(EntitlementStatus.INFO, told.status)
            assertEquals(null, told.period)
        }
        val gate = SpendGate(Paise(1_000_000), GateMeasuredOver.PREVIOUS_MONTHS, months = 1)
        fun cover(vararg events: Event) = one(*events) { it.copy(benefitType = BenefitType.INSURANCE_COVER, title = "Travel cover", quota = null, period = null, spendGate = gate, rewardDescription = "Cover") }
        assertEquals(EntitlementStatus.MISSED, cover().status)
        assertEquals("Travel cover on Northwind Aurora Credit x4401: ₹0 spent last month, ₹10,000 needed", cover().explanation)
        val met = cover(spend("s", "2026-11-10T06:30:00Z", 1_000_000))
        assertEquals(EntitlementStatus.ACHIEVED, met.status)
        assertEquals("Travel cover on Northwind Aurora Credit x4401: unlocked by ₹10,000 spend last month", met.explanation)
    }

    @Test
    fun `unlimited visits open and lock with their gate`() {
        val gate = SpendGate(Paise(1_000_000), GateMeasuredOver.CURRENT_PERIOD)
        fun visits(vararg events: Event) = evaluate(*events) { it.copy(quota = null, unlimited = true, spendGate = gate) }
        val locked = visits(spend("s", "2026-12-04T06:30:00Z", 400_000)).entitlements.single()
        assertEquals(0, locked.available)
        assertEquals(
            "0 domestic airport lounge visits this month on Northwind Aurora Credit x4401: spend ₹6,000 more this month to unlock unlimited domestic airport lounge visits",
            locked.explanation,
        )
        val open = visits(spend("s", "2026-12-04T06:30:00Z", 1_000_000), logged("u", "2026-12-05T06:30:00Z"))
        val e = open.entitlements.single()
        assertEquals(EntitlementStatus.UNLOCKED, e.status)
        assertEquals(listOf(null, null, null), listOf(e.quota, e.used, e.available), "nothing to count down")
        assertEquals("Unlimited domestic airport lounge visits on Northwind Aurora Credit x4401: unlocked by ₹10,000 spend this month", e.explanation)
        assertEquals(1, open.totals.single().unlimitedCards)
    }

    @Test
    fun `a gate over past months takes whole months, across a year's end`() {
        val f = Fixtures.load("01-")
        val rule = f.catalog.benefitRules.single().copy(spendGate = SpendGate(Paise(1_000_000), GateMeasuredOver.PREVIOUS_MONTHS, months = 12))
        val gate = f.run(catalog = f.catalog.copy(benefitRules = listOf(rule)), asOf = LocalDate.parse("2026-03-31")).entitlements.single().gate!!
        assertEquals(DateWindow(LocalDate.parse("2025-03-01"), LocalDate.parse("2026-02-28")), gate.window)
    }

    @Test
    fun `a second limit locks with the gate and never adds to the first`() {
        val yearly: (BenefitRule) -> BenefitRule = { it.copy(period = PeriodType.CALENDAR_YEAR, quota = 3, quotaLimit = QuotaLimit(2, PeriodType.CALENDAR_QUARTER)) }
        assertEquals(2, one(change = yearly).available)
        val e = one(logged("a", "2026-02-04T06:30:00Z", count = 2), change = yearly)
        assertEquals(1, e.available, "one of three is left, though the quarter would allow two")
        assertEquals(false, e.quotaLimit!!.binds)
        val locked = one { yearly(it).copy(spendGate = SpendGate(Paise(1_000_000), GateMeasuredOver.CURRENT_PERIOD)) }
        assertEquals(EntitlementStatus.LOCKED, locked.status)
        assertEquals(0, locked.available)
    }

    @Test
    fun `spending in one region alone counts for a rule that says so`() {
        val home = spend("in", "2026-12-04T06:30:00Z", 100_000)
        val abroad = spend("out", "2026-12-05T06:30:00Z", 300_000).copy(international = true)
        val back = refund("back", "2026-12-06T06:30:00Z", 50_000).copy(international = true)
        fun spent(region: SpendRegion?) = one(home, abroad, back) { it.copy(spendRegion = region, spendGate = SpendGate(Paise(1), GateMeasuredOver.CURRENT_PERIOD)) }
            .gate!!.eligibleSpendPaise.value
        assertEquals(listOf(350_000L, 250_000L, 100_000L), listOf(null, SpendRegion.FOREIGN, SpendRegion.INDIA).map(::spent))
    }

    @Test
    fun `an estimate opens a gate over spending abroad, and the gate says how much of it is one`() {
        val abroad = spend("usd", "2026-12-05T06:30:00Z", 0).copy(foreign = ForeignAmount(100_00, "USD"), international = true)
            .estimated(RupeeEstimate(84_000_000, LocalDate.of(2026, 12, 1), 0)) as Spend
        val e = one(abroad) { it.copy(spendRegion = SpendRegion.FOREIGN, spendGate = SpendGate(Paise(840_000), GateMeasuredOver.CURRENT_PERIOD)) }
        assertEquals(EntitlementStatus.UNLOCKED, e.status)
        assertEquals(Paise(840_000), e.gate!!.estimatedPaise)
    }

    @Test
    fun `a use counts on the benefit it names, else on the only one of its kind`() {
        fun left(type: BenefitType, vararg uses: Event): List<Int?> {
            val f = Fixtures.load("01-")
            val golf = f.catalog.benefitRules.single().copy(id = "g.v1", series = "g", benefitType = BenefitType.GOLF_ROUND)
            val rules = listOf(golf.copy(benefitType = type), golf.copy(id = "l.v1", series = "l", benefitType = BenefitType.GOLF_LESSON, quota = 2))
            return f.run(catalog = f.catalog.copy(benefitRules = rules), events = uses.toList()).entitlements.map { it.available }
        }
        val at = "2026-12-04T06:30:00Z"
        assertEquals(listOf(2, 2), left(BenefitType.GOLF_ROUND, logged("a", at, BenefitType.GOLF_ROUND, series = "g")))
        assertEquals(listOf(2, 2), left(BenefitType.GOLF_ROUND, logged("a", at, BenefitType.GOLF_ROUND, series = "gone")), "a series the card no longer has")
        assertEquals(listOf(3, 2), left(BenefitType.GOLF_ROUND, logged("a", at, BenefitType.SPA_VISIT)), "none of its kind")
        assertEquals(listOf(2, 2), left(BenefitType.AIRPORT_LOUNGE, logged("a", at, BenefitType.INTERNATIONAL_AIRPORT_LOUNGE)), "one count for both airport kinds")
        assertEquals(listOf(3, 2), left(BenefitType.AIRPORT_LOUNGE, logged("a", at, BenefitType.RAILWAY_LOUNGE)))
    }

    @Test
    fun `a use of an unlimited kind takes nothing from the count for any airport lounge`() {
        val f = Fixtures.load("01-")
        val any = f.catalog.benefitRules.single().copy(id = "any.v1", series = "any", benefitType = BenefitType.AIRPORT_LOUNGE)
        val free = any.copy(id = "dom.v1", series = "dom", benefitType = BenefitType.DOMESTIC_AIRPORT_LOUNGE, quota = null, unlimited = true)
        val left = f.run(catalog = f.catalog.copy(benefitRules = listOf(any, free)), events = listOf(logged("u", "2026-12-04T06:30:00Z"))).entitlements.associate { it.ruleSeries to it.available }
        assertEquals(mapOf("any" to 3, "dom" to null), left)
    }

    @Test
    fun `a second limit starts again at the India quarter while the year goes on, and the year does at new year`() {
        val f = Fixtures.load("01-")
        val rule = f.catalog.benefitRules.single().copy(period = PeriodType.CALENDAR_YEAR, quota = 4, quotaLimit = QuotaLimit(2, PeriodType.CALENDAR_QUARTER), effectiveFrom = LocalDate.parse("2025-01-01"), effectiveTo = null)
        // 23:59 on 30 June and 00:00 on 1 July in India.
        val uses = listOf(logged("a", "2026-06-30T18:29:00Z"), logged("b", "2026-06-30T18:30:00Z"), logged("c", "2026-06-10T06:30:00Z"))
        fun left(day: String, events: List<Event> = uses) = f.run(catalog = f.catalog.copy(benefitRules = listOf(rule)), events = events, asOf = LocalDate.parse(day)).entitlements.single().available
        assertEquals(listOf(0, 1, 1, 4 - 2), listOf(left("2026-06-30"), left("2026-07-01"), left("2026-12-31"), left("2027-01-01")))
        assertEquals(2, left("2026-07-01", uses - uses[1]), "a use taken back is there again")
        assertEquals(1, left("2026-07-01", uses - uses[1] + logged("again", "2026-07-01T06:30:00Z")), "and marked again counts once")
    }

    @Test
    fun `a gate over past months opens and locks again on the first of a month in India`() {
        val f = Fixtures.load("01-")
        val rule = f.catalog.benefitRules.single().copy(
            period = PeriodType.CALENDAR_QUARTER, effectiveFrom = LocalDate.parse("2025-01-01"), effectiveTo = null,
            spendGate = SpendGate(Paise(1_000_000), GateMeasuredOver.PREVIOUS_MONTHS, months = 1),
        )
        // 00:00 on 1 October in India.
        val spent = listOf(spend("s", "2026-09-30T18:30:00Z", 1_000_000))
        fun status(day: String) = f.run(catalog = f.catalog.copy(benefitRules = listOf(rule)), events = spent, asOf = LocalDate.parse(day)).entitlements.single().status
        assertEquals(
            listOf(EntitlementStatus.LOCKED, EntitlementStatus.UNLOCKED, EntitlementStatus.UNLOCKED, EntitlementStatus.LOCKED),
            listOf("2026-10-31", "2026-11-01", "2026-11-30", "2026-12-01").map(::status),
        )
    }

    @Test
    fun `two benefits of a kind on two cards are counted each on its own, and a use that names neither on none`() {
        val f = Fixtures.load("01-")
        val a = f.catalog.benefitRules.single()
        val b = a.copy(id = "b.v1", series = "b", quota = 5)
        val second = f.instruments.first { it.id == cardA }.copy(id = InstrumentId("card-b"), last4 = "9002")
        val at = "2026-12-04T06:30:00Z"
        val state = f.run(
            catalog = f.catalog.copy(benefitRules = listOf(a, b)), instruments = listOf(f.instruments.first { it.id == cardA }, second),
            events = listOf(logged("named", at, series = "b"), logged("vague", at), logged("other", at, series = a.series).copy(instrumentId = second.id)),
        )
        assertEquals(
            mapOf((cardA to a.series) to 3, (cardA to "b") to 4, (second.id to a.series) to 2, (second.id to "b") to 5),
            state.entitlements.associate { (it.instrumentId to it.ruleSeries) to it.available },
        )
        assertEquals(14, state.totals.single().available)
    }

    @Test
    fun `very large spending and use neither overflow nor go below nothing`() {
        val gate = SpendGate(Paise(Long.MAX_VALUE / 4), GateMeasuredOver.CURRENT_PERIOD)
        val e = one(spend("s", "2026-12-04T06:30:00Z", 900_000_000_000_000), logged("u", "2026-12-04T06:30:00Z", count = Int.MAX_VALUE)) { it.copy(quota = Int.MAX_VALUE) }
        assertEquals(0, e.available)
        assertEquals(EntitlementStatus.LOCKED, one(spend("s", "2026-12-04T06:30:00Z", 900_000_000_000_000)) { it.copy(spendGate = gate) }.status)
    }
}
