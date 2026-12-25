package dev.thecodepapaya.cardmaxxing.ui.benefits

import dev.thecodepapaya.cardmaxxing.ui.preview.BenefitsPreviewData
import dev.thecodepapaya.cardmaxxing.ui.preview.FakeData
import dev.thecodepapaya.cardmaxxing.ui.preview.FakeUiSource
import dev.thecodepapaya.cardmaxxing.ui.preview.PremiumSamples
import dev.thecodepapaya.cardmaxxing.ui.source.UiEnv
import dev.thecodepapaya.cardmaxxing.core.model.EntitlementState
import dev.thecodepapaya.cardmaxxing.core.model.EntitlementStatus
import dev.thecodepapaya.cardmaxxing.core.model.Paise
import dev.thecodepapaya.cardmaxxing.core.model.catalog.CatalogSnapshot
import dev.thecodepapaya.cardmaxxing.core.model.catalog.LoungeZone
import dev.thecodepapaya.cardmaxxing.core.model.BenefitType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class BenefitsPresenterTest {
    private val f = FakeData

    @Test fun theHeroCountsVisitsAvailableNowAndSaysWhatUnlocksTheRest() {
        val s = BenefitsPresenter.build(f.catalog, f.lounges, f.instruments, f.entitlements, f.TODAY)
        assertEquals(listOf("Domestic", "Railway"), s.summary.map { it.label })
        val (airport, railway) = s.summary
        assertEquals("4", airport.value)
        assertEquals("On 3 cards", airport.short)
        assertEquals("Domestic lounges: 4 of 5 visits left, on 3 cards", airport.spoken)
        assertTrue(airport.available)
        assertEquals("0", railway.value)
        // What is left to spend, as the benefits code worked it out.
        assertEquals("₹14,000 more to unlock", railway.short)
        assertFalse(railway.available)
    }

    @Test fun loungeCardsPutAvailableFirstWithCountCaptionAndValidity() {
        val rows = BenefitsPresenter.build(f.catalog, f.lounges, f.instruments, f.entitlements, f.TODAY).loungeEntitlements
        assertEquals(EntitlementStatus.LOCKED, rows.last().benefit.status)
        val harbor = rows.first()
        assertEquals(f.HARBOR, harbor.instrumentId)
        assertEquals(2, harbor.benefit.count)
        assertEquals("of 2 visits left this quarter", harbor.benefit.countCaption)
        assertEquals("Use by 31 Dec", harbor.benefit.caption?.replace('\u00A0', ' '))
        assertNull("a met gate is explained in words, not drawn", harbor.benefit.gate)
        assertTrue(harbor.benefit.canLogUse)

        val rail = rows.last()
        assertNull(rail.benefit.count)
        assertEquals("₹14,000", rail.benefit.gate!!.remaining)
        assertFalse(rail.benefit.canLogUse)
        assertEquals(rows.size, rows.map { it.key }.toSet().size)
    }

    @Test fun exhaustedVisitsShowZeroLeftAndNoLogAction() {
        val s = BenefitsPreviewData.usedUp
        val used = s.loungeEntitlements.filter { it.benefit.status == EntitlementStatus.EXHAUSTED }
        assertEquals(3, used.size)
        assertTrue(used.all { it.benefit.count == 0 && !it.benefit.canLogUse })
        assertEquals("All used for now", s.summary.first().short)
    }

    @Test fun loungesAreGroupedByCityAndSayWhichDepartureTheyAreFor() {
        val s = BenefitsPreviewData.populated
        val view = LoungeFinder.view(s.lounges)
        assertEquals(listOf("Bengaluru", "Chennai", "Howrah", "Hyderabad", "Mumbai", "New Delhi"), view.cities.map { it.name })
        assertEquals(listOf("Meadow Lounge", "Platform Rest Lounge"), view.cities.last().rows.map { it.name })
        assertEquals(LoungeChip.entries, view.chips)
        val sky = s.lounges.first { it.id == "blr-t1-sky-lounge" }
        assertEquals("Domestic" to "Terminal 1 · BLR", sky.label to sky.place)
        // Most visits first.
        assertEquals(listOf("2 left", "1 left", "1 left"), sky.access.map { it.left })
        assertEquals("International", s.lounges.first { it.id == "bom-t2-horizon" }.label)
        val rail = s.lounges.first { it.id == "hwh-rail-riverside" }
        assertEquals("Railway" to "Howrah Junction", rail.label to rail.place)
    }

    @Test fun theFinderNarrowsBySearchKindAndCard() {
        val all = PremiumSamples.benefits().lounges
        fun ids(view: LoungeFinderView) = view.cities.flatMap { it.rows }.map { it.id }.toSet()
        assertEquals(emptySet<String>(), ids(LoungeFinder.view(all, "Goa")))
        assertEquals(setOf("del-t3-meadow", "del-t3-atlas", "ndls-rail-rest"), ids(LoungeFinder.view(all, " DELHI ")))
        // The airport's own name and the terminal as people say it.
        assertEquals(setOf("blr-t2-terrace"), ids(LoungeFinder.view(all, "terminal 2", LoungeChip.DOMESTIC)))
        assertEquals(setOf("hwh-pf16-riverside"), ids(LoungeFinder.view(all, "platform 16")))
        // A room for both departures is under both.
        for (chip in listOf(LoungeChip.DOMESTIC, LoungeChip.INTERNATIONAL)) assertTrue("blr-t2-terrace" in ids(LoungeFinder.view(all, chip = chip)))
        assertEquals("Domestic and international", all.first { it.id == "blr-t2-terrace" }.label)
        val premium = LoungeFinder.view(all, card = PremiumSamples.SUMMIT)
        assertEquals("the card opens no railway lounge", listOf(LoungeChip.DOMESTIC, LoungeChip.INTERNATIONAL), premium.chips)
        assertTrue("del-t3-atlas" in ids(premium))
        assertTrue(LoungeFinder.view(all.filter { LoungeChip.RAILWAY in it.chips }).chips.isEmpty())
        // The search does not take chips away while typing.
        assertEquals(LoungeChip.entries, LoungeFinder.view(all, "goa").chips)
    }

    /** What the engine takes off a benefit is what can be removed from it, also when the benefit marked is gone from the list. */
    @Test fun everyUseThatCountsIsListedWhereItCounts() {
        val p = PremiumSamples
        val any = p.catalog.benefitRules.first { it.productId == "nwb-summit-credit" && it.quotaLimit != null }
            .copy(id = "any.v1", series = "any", benefitType = BenefitType.AIRPORT_LOUNGE)
        val catalog = p.catalog.copy(benefitRules = listOf(any), cardProgrammes = emptyList())
        val state = dev.thecodepapaya.cardmaxxing.core.benefits.DefaultBenefitsEngine().evaluate(catalog, listOf(p.card), emptyMap(), p.events, f.TODAY)
        val e = state.entitlements.single()
        assertEquals("the three visits marked on the international benefit", 3, e.used)
        val row = BenefitsPresenter.build(catalog, p.lounges, listOf(p.card), state, f.TODAY, p.events).loungeEntitlements.single().benefit
        assertEquals(listOf("Used 12\u00A0Dec", "Used 18\u00A0Jun", "Used 2\u00A0Mar"), row.marks.map { it.text })

        // Two of a kind: a use that names neither counts on none, so it is under none.
        val two = catalog.copy(benefitRules = listOf(any, any.copy(id = "more.v1", series = "more", quota = 5)))
        val both = dev.thecodepapaya.cardmaxxing.core.benefits.DefaultBenefitsEngine().evaluate(two, listOf(p.card), emptyMap(), p.events, f.TODAY)
        assertEquals(listOf(0, 0), both.entitlements.map { it.used })
        assertTrue(BenefitsPresenter.build(two, p.lounges, listOf(p.card), both, f.TODAY, p.events).loungeEntitlements.all { it.benefit.marks.isEmpty() })
    }

    /** A benefit by card year without the card's start date: nothing is known, so nothing says "0" or "None left". */
    @Test fun visitsThatWaitForADateAreNotSaidToBeUsedUp() {
        val waiting = f.entitlements.entitlements.first { it.instrumentId == f.HARBOR && it.benefitType == BenefitType.DOMESTIC_AIRPORT_LOUNGE }
            .copy(status = EntitlementStatus.NEEDS_SETUP, period = null, used = null, available = 0, gate = null)
        val s = BenefitsPresenter.build(f.catalog, f.lounges, f.instruments, f.entitlements.copy(entitlements = listOf(waiting)), f.TODAY)
        assertTrue(s.summary.isEmpty())
        assertEquals(1, s.rest.size)
        val lefts = s.lounges.flatMap { it.access }.filter { it.instrumentId == f.HARBOR }.map { it.left }
        assertTrue(lefts.isNotEmpty() && lefts.all { it == null })
    }

    @Test fun nothingFoundIsSaidOfWhatWasLookedFor() {
        val all = PremiumSamples.benefits().lounges
        assertEquals("Your cards open no lounge for \u201cGoa\u201d.", LoungeFinder.view(all, " Goa ").nothing)
        // There is a railway lounge there, so "no lounge" would be wrong.
        assertTrue(LoungeFinder.view(all, "Howrah", LoungeChip.DOMESTIC).cities.isEmpty())
        assertEquals("Your cards open no domestic lounge for \u201cHowrah\u201d.", LoungeFinder.view(all, "Howrah", LoungeChip.DOMESTIC).nothing)
        assertEquals("This card opens no lounge for \u201cHowrah\u201d.", LoungeFinder.view(all, "Howrah", card = PremiumSamples.SUMMIT).nothing)
    }

    @Test fun aChosenKindThatIsGoneNoLongerHidesTheRest() {
        val airportsOnly = PremiumSamples.benefits().lounges.filter { LoungeChip.RAILWAY !in it.chips }
        val view = LoungeFinder.view(airportsOnly, chip = LoungeChip.RAILWAY)
        assertNull(view.chip)
        assertEquals(airportsOnly.size, view.cities.sumOf { it.rows.size })
    }

    @Test fun terminalsReadAsPeopleSayThem() {
        val f = dev.thecodepapaya.cardmaxxing.ui.format.Format
        assertEquals(listOf("Terminal 1", "Terminal 1C", "Platform 16", "Main building"), listOf("T1", "T1C", "PF16", "Main building").map(f::terminal))
    }

    @Test fun otherBenefitsCarryCardNameAndProgress() {
        val other = BenefitsPreviewData.populated.otherBenefits
        assertEquals(3, other.size)
        val fee = other.first { it.benefit.title == "Renewal fee waiver" }
        assertEquals("Lakeshore Harbor Credit ending 7720", fee.cardName)
        assertEquals("₹87,600", fee.benefit.gate!!.remaining)
        val cashback = other.first { it.benefit.title == "5% cashback on dining" }
        assertEquals("About ₹320 of ₹500 this month", cashback.benefit.earn)
        assertEquals(3, other.map { it.key }.toSet().size)
    }

    @Test fun rowsNameTheCardWithoutBreakingItsDigits() {
        val lounge = BenefitsPreviewData.populated.loungeEntitlements.first()
        assertEquals("Lakeshore Harbor Credit ending\u00A07720", lounge.cardLabel)
        assertEquals("Lakeshore Harbor Credit", lounge.cardTitle)
        assertEquals("7720", lounge.last4)
    }

    @Test fun eachBenefitIsInOnePlaceReadyFirst() {
        val p = BenefitsPreviewData.populated
        val ready = p.ready.single()
        // "Visits" is on every row under it.
        assertEquals("Domestic airport lounge", ready.title)
        assertEquals(listOf(f.HARBOR, f.COMPASS, f.AURORA), ready.rows.map { it.instrumentId })
        // The closest to done comes first: ₹61,000 of ₹75,000, then ₹2,12,400 of ₹3,00,000.
        assertEquals(listOf("Railway lounge visits", "Renewal fee waiver"), p.close.map { it.benefit.title })
        assertEquals(setOf("5% cashback on dining", "2,000 bonus points"), p.earned.map { it.benefit.title }.toSet())
        assertTrue(p.rest.isEmpty())
        val keys = p.ready.flatMap { it.rows }.map { it.key } + (p.close + p.earned + p.rest).map { it.key }
        assertEquals((p.loungeEntitlements + p.otherBenefits).map { it.key }.toSet(), keys.toSet())
        assertEquals(keys.size, keys.toSet().size)
        // Used-up visits move to the quiet end.
        assertEquals(3, BenefitsPreviewData.usedUp.rest.size)
        assertTrue(BenefitsPreviewData.usedUp.ready.isEmpty())
    }

    @Test fun spendingInAPeriodThatIsOverIsNotShownAsProgress() {
        val missed = f.entitlements.entitlements.first { it.instrumentId == f.COMPASS }.let { e ->
            e.copy(status = EntitlementStatus.LOCKED, available = 0,
                gate = e.gate!!.copy(eligibleSpendPaise = Paise(400_000), remainingPaise = Paise(600_000), met = false))
        }
        val s = BenefitsPresenter.build(f.catalog, f.lounges, f.instruments, f.entitlements.copy(entitlements = listOf(missed)), f.TODAY)
        assertTrue(s.close.isEmpty())
        val row = s.rest.single().benefit
        assertNull(row.gate)
        assertEquals("This needed ₹10,000 spent last month. You spent ₹4,000. Spend ₹10,000 this month to get it next month.", row.explanation)
        assertEquals("None right now", s.summary.single().short)
    }

    @Test fun aRailwayLoungeDoesNotBorrowTheAirportCount() {
        val rail = BenefitsPreviewData.populated.lounges.first { it.id == "ndls-rail-rest" }
        assertEquals(listOf("Not unlocked yet"), rail.access.map { it.left })
        // Not worked out for this card: no count to show, and the airport one is not lent to it.
        val airportOnly = BenefitsPreviewData.entitlements.copy(
            entitlements = BenefitsPreviewData.entitlements.entitlements.filterNot { it.benefitType == BenefitType.RAILWAY_LOUNGE },
        )
        val s = BenefitsPresenter.build(BenefitsPreviewData.catalog, BenefitsPreviewData.lounges, f.instruments, airportOnly, f.TODAY)
        val access = s.lounges.first { it.id == "ndls-rail-rest" }.access.single()
        assertEquals(f.HARBOR, access.instrumentId)
        assertNull(access.left)
        assertFalse(access.open)
    }

    @Test fun aRoomForBothKindsOfPassengersShowsTheCountTheCardHas() {
        val both = f.lounges.copy(lounges = f.lounges.lounges.map { if (it.id == "blr-t1-sky-lounge") it.copy(zone = LoungeZone.BOTH) else it })
        val sky = BenefitsPresenter.build(f.catalog, both, f.instruments, f.entitlements, f.TODAY).lounges.first { it.id == "blr-t1-sky-lounge" }
        assertEquals(listOf("2 left", "1 left", "1 left"), sky.access.map { it.left })
        assertEquals("Domestic and international", sky.label)
    }

    @Test fun visitCountKeepsUsedUpCardsAndLeavesOutLockedOnes() {
        val lounge = f.entitlements.entitlements.filter { it.benefitType == BenefitType.DOMESTIC_AIRPORT_LOUNGE }
        assertEquals(VisitCount(left = 4, of = 5), visitCount(lounge))
        // Using a card up lowers what is left, never the total.
        val oneUsedUp = lounge.map { if (it.instrumentId == f.HARBOR) it.copy(status = EntitlementStatus.EXHAUSTED, used = it.quota, available = 0) else it }
        assertEquals(VisitCount(left = 2, of = 5), visitCount(oneUsedUp))
        // A visit that is not unlocked is neither left nor used.
        val oneLocked = lounge.map { if (it.instrumentId == f.HARBOR) it.copy(status = EntitlementStatus.LOCKED, available = 0) else it }
        assertEquals(VisitCount(left = 2, of = 3), visitCount(oneLocked))
        assertEquals(VisitCount(0, 0), visitCount(emptyList()))
    }

    @Test fun eachKindOfLoungeHasItsOwnFigure() {
        val s = PremiumSamples.benefits().summary
        assertEquals(listOf("Domestic", "International", "Railway"), s.map { it.label })
        assertEquals(listOf("Unlimited", "1", "0"), s.map { it.value })
        assertEquals("only the cards without a limit are counted beside it", "On 1 card", s.first().short)
        assertEquals("Domestic lounges: unlimited visits, on 1 card", s.first().spoken)
        assertEquals(0, s.first().quota)
        // The quarter's limit is what holds the visits back, so it is the scale.
        assertEquals(1 to 2, s[1].count to s[1].quota)
        val any = f.entitlements.entitlements.first { it.instrumentId == f.HARBOR }.copy(benefitType = BenefitType.AIRPORT_LOUNGE)
        val only = BenefitsPresenter.build(f.catalog, f.lounges, f.instruments, f.entitlements.copy(entitlements = listOf(any)), f.TODAY).summary.single()
        assertEquals("Any airport lounge", only.label)
        assertEquals("Any airport lounge: 2 of 2 visits left, on 1 card", only.spoken)
    }

    @Test fun premiumBenefitsSitUnderTheirOwnNames() {
        val s = PremiumSamples.benefits()
        assertEquals(
            listOf("Domestic airport lounge", "International lounge", "Lounge visits for a guest", "Golf rounds", "Airport assistance"),
            s.ready.map { it.title },
        )
        val free = s.ready.first().rows.first().benefit
        assertTrue(free.unlimited)
        assertFalse("nothing to count down", free.canLogUse)
        assertNull(free.count)
        assertNull(free.caption)
        assertEquals("Comes with your card.", free.explanation)
        assertEquals(listOf("Airport pick-up or drop", "Railway lounge visits"), s.close.map { it.benefit.title })
        assertEquals("Spend ₹17,500 more by 31\u00A0Dec to unlock 2\u00A0uses.", s.close.first().benefit.explanation)
        assertEquals(listOf("Movie offers", "Concierge", "Memberships", "Insurance"), s.also.map { it.title })
        val covers = s.also.last().rows.map { it.benefit }
        assertEquals(listOf("Air accident cover", "Lost card cover"), covers.map { it.title })
        assertEquals("Cover of ₹50,00,000 when you buy the ticket with this card", covers.first().gives)
        assertEquals("The ticket must be bought on this card.", covers.first().note)
        assertEquals("", covers.first().explanation)
        assertEquals(setOf("Golf lessons", "Spa visits"), s.rest.filter { it.instrumentId == PremiumSamples.SUMMIT }.map { it.benefit.title }.toSet())
    }

    @Test fun aSecondLimitIsTheFigureAndTheDetailsSayBoth() {
        val visits = PremiumSamples.benefits().ready[1].rows.single().benefit
        assertEquals(1, visits.count)
        assertEquals("of 2 visits left this quarter", visits.countCaption)
        assertEquals("Use by 31\u00A0Dec", visits.caption)
        assertEquals("Comes with your card. 3 of 8 used this year, at most 2 a quarter.", visits.explanation)
        assertEquals("Use your Globe Pass card. Ask your bank for one if you don't have it.", visits.howTo)
        assertEquals("Only for the main cardholder.", visits.note)
        assertEquals(listOf("Used 12\u00A0Dec", "Used 18\u00A0Jun", "Used 2\u00A0Mar"), visits.marks.map { it.text })
    }

    @Test fun spendingOverMonthsAlreadyGoneIsWordsNotProgress() {
        val spa = PremiumSamples.benefits().rest.first { it.type == BenefitType.SPA_VISIT }.benefit
        assertNull(spa.gate)
        assertEquals("₹52,000 of ₹1,50,000 in the last 3\u00A0months", spa.statusLabel)
        assertEquals("This needed ₹1,50,000 spent in the last 3 months. You spent ₹52,000. It's worked out again on 1\u00A0Jan 2027.".replace('\u00A0', ' '), spa.explanation.replace('\u00A0', ' '))
        val golf = PremiumSamples.benefits().ready.first { it.title == "Golf rounds" }.rows.single().benefit
        assertEquals("Unlocked because you spent ₹61,000 last quarter.", golf.explanation)
        assertEquals("of 3 rounds left this quarter", golf.countCaption)
    }

    @Test fun whatCouldNotBeCountedAndWhereSpendingCountsAreSaid() {
        val close = PremiumSamples.benefits().close.first()
        val e = dev.thecodepapaya.cardmaxxing.core.benefits.DefaultBenefitsEngine()
            .evaluate(PremiumSamples.catalog, PremiumSamples.cards, emptyMap(), PremiumSamples.events, f.TODAY).entitlements.first { it.ruleId == close.benefit.ruleId }
        val abroad = PremiumSamples.catalog.benefitRules.first { it.id == e.ruleId }.copy(spendRegion = dev.thecodepapaya.cardmaxxing.core.model.catalog.SpendRegion.FOREIGN)
        fun said(unconverted: Int) = dev.thecodepapaya.cardmaxxing.ui.carddetail.CardDetailPresenter
            .benefitRow(e.copy(gate = e.gate!!.copy(unconverted = unconverted)), "x", f.TODAY, abroad).explanation.replace('\u00A0', ' ')
        assertEquals("Spend ₹17,500 more abroad by 31 Dec to unlock 2 uses.", said(0))
        assertEquals("Spend ₹17,500 more abroad by 31 Dec to unlock 2 uses. 1 payment in another currency isn't in rupees yet, so it isn't counted.", said(1))
        assertTrue(said(3).endsWith("3 payments in other currencies aren't in rupees yet, so they aren't counted."))
    }

    @Test fun heroColumnsCarryShortStatus() {
        val s = BenefitsPreviewData.populated.summary
        assertEquals(listOf("On 3 cards", "₹14,000 more to unlock"), s.map { it.short })
        assertEquals(listOf(4, 0), s.map { it.count })
        assertEquals("All used for now", BenefitsPreviewData.usedUp.summary.first().short)
        assertEquals("3", BenefitsPreviewData.afterLog.summary.first().value)
    }

    @Test fun dateRangesNameBothYearsWhenTheyCrossOne() {
        val today = java.time.LocalDate.of(2026, 12, 23)
        fun d(y: Int, m: Int, day: Int) = java.time.LocalDate.of(y, m, day)
        assertEquals("1 Oct – 31 Dec", BenefitsPresenter.range(d(2026, 10, 1), d(2026, 12, 31), today))
        assertEquals("5 Aug 2026 – 4 Aug 2027", BenefitsPresenter.range(d(2026, 8, 5), d(2027, 8, 4), today))
        assertEquals("1 Jan – 31 Mar 2027", BenefitsPresenter.range(d(2027, 1, 1), d(2027, 3, 31), today))
        // The card-year fee waiver in the preview data carries both years; with nothing to use by then, no caption.
        val fee = BenefitsPreviewData.populated.otherBenefits.first { it.benefit.title == "Renewal fee waiver" }
        assertEquals("5 Aug 2026 – 4 Aug 2027", fee.benefit.period?.replace('\u00A0', ' '))
        assertNull(fee.benefit.caption)
        assertEquals("", fee.benefit.gate!!.window) // the explanation says by when
    }

    @Test fun loungeChipsCarryLastFourDigits() {
        val sky = BenefitsPreviewData.populated.lounges.first { it.id == "blr-t1-sky-lounge" }
        assertTrue(sky.access.all { it.last4.length == 4 && it.cardName.endsWith("ending " + it.last4) })
    }

    @Test fun partialAndEmptyStates() {
        val pending = BenefitsPreviewData.pending
        assertTrue(pending.entitlementsPending)
        assertTrue(pending.loungeEntitlements.isEmpty())
        assertTrue(pending.lounges.isNotEmpty())
        assertFalse(pending.isEmpty)

        assertTrue(BenefitsPreviewData.noCards.isEmpty)
        assertEquals(0, BenefitsPreviewData.noCards.unmappedCards)

        val unmatched = BenefitsPreviewData.unmatched
        assertTrue(unmatched.isEmpty)
        assertEquals(4, unmatched.unmappedCards)

        assertEquals(1, BenefitsPreviewData.populated.unmappedCards)
        assertFalse(BenefitsUiState().isEmpty)
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class BenefitsViewModelErrorTest {
    private val dispatcher = UnconfinedTestDispatcher()

    @Before fun setUp() = Dispatchers.setMain(dispatcher)
    @After fun tearDown() = Dispatchers.resetMain()

    /** A source whose catalog flow fails on the first subscription only. */
    private class FlakySource : dev.thecodepapaya.cardmaxxing.ui.source.UiSource by FakeUiSource() {
        var failures = 1
        override val catalog: Flow<CatalogSnapshot> = flow {
            if (failures-- > 0) error("disk read failed")
            emit(FakeData.catalog)
        }
        override val entitlements: Flow<EntitlementState?> = MutableStateFlow(FakeData.entitlements)
    }

    @Test fun aFailedReadShowsTheErrorStateAndRetryRecovers() = runTest(dispatcher) {
        val env = UiEnv(FlakySource(), java.time.Clock.fixed(FakeData.NOW, java.time.ZoneOffset.UTC))
        val vm = BenefitsViewModel(env)
        backgroundScope.launch { vm.state.collect {} }
        assertTrue(vm.state.value.error)
        assertFalse(vm.state.value.loading)
        vm.retry()
        assertFalse(vm.state.value.error)
        assertEquals("4", vm.state.value.summary.first().value)
    }

    /** A source whose log write fails. */
    private class FailingLogSource : dev.thecodepapaya.cardmaxxing.ui.source.UiSource by FakeUiSource() {
        override suspend fun logBenefitUse(id: dev.thecodepapaya.cardmaxxing.core.model.InstrumentId, series: String, type: BenefitType, at: java.time.Instant): dev.thecodepapaya.cardmaxxing.core.model.EventId =
            error("write failed")
    }

    @Test fun logResultSaysWhetherItFailedSoTheScreenPicksTheHaptic() = runTest(dispatcher) {
        val clock = java.time.Clock.fixed(FakeData.NOW, java.time.ZoneOffset.UTC)
        val ok = BenefitsViewModel(UiEnv(FakeUiSource(), clock))
        backgroundScope.launch { ok.state.collect {} }
        ok.markUsed(BenefitsPreviewData.populated.ready.first().rows.first())
        assertTrue(ok.state.value.message!!.startsWith("Marked"))
        assertFalse(ok.state.value.messageFailed)
        ok.messageShown()
        assertNull(ok.state.value.message)

        val bad = BenefitsViewModel(UiEnv(FailingLogSource(), clock))
        backgroundScope.launch { bad.state.collect {} }
        bad.markUsed(BenefitsPreviewData.populated.ready.first().rows.first())
        assertTrue(bad.state.value.messageFailed)
    }
}
