package dev.thecodepapaya.cardmaxxing.ui.benefits

import dev.thecodepapaya.cardmaxxing.ui.preview.BenefitsPreviewData
import dev.thecodepapaya.cardmaxxing.ui.preview.FakeData
import dev.thecodepapaya.cardmaxxing.ui.preview.FakeUiSource
import dev.thecodepapaya.cardmaxxing.ui.source.UiEnv
import dev.thecodepapaya.cardmaxxing.core.model.EntitlementState
import dev.thecodepapaya.cardmaxxing.core.model.EntitlementStatus
import dev.thecodepapaya.cardmaxxing.core.model.Paise
import dev.thecodepapaya.cardmaxxing.core.model.catalog.CatalogSnapshot
import dev.thecodepapaya.cardmaxxing.core.model.catalog.LinkZone
import dev.thecodepapaya.cardmaxxing.core.model.catalog.LoungeZone
import dev.thecodepapaya.cardmaxxing.core.model.BenefitType
import dev.thecodepapaya.cardmaxxing.core.model.catalog.LoungeKind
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

    @Test fun summaryTilesCountVisitsAvailableNowAndSayWhatUnlocksTheRest() {
        val s = BenefitsPresenter.build(f.catalog, f.lounges, f.instruments, f.entitlements, "", f.TODAY)
        assertEquals(listOf("airport", "railway"), s.summary.map { it.key })
        val airport = s.summary[0]
        assertEquals("4", airport.value)
        assertEquals("Visits left on 3 cards", airport.supporting)
        assertTrue(airport.available)
        val railway = s.summary[1]
        assertEquals("0", railway.value)
        // What is left to spend, as the benefits code worked it out.
        assertEquals("Spend ₹14,000 more to unlock", railway.supporting)
        assertFalse(railway.available)
    }

    @Test fun loungeCardsPutAvailableFirstWithCountCaptionAndValidity() {
        val rows = BenefitsPresenter.build(f.catalog, f.lounges, f.instruments, f.entitlements, "", f.TODAY).loungeEntitlements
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
        assertEquals("All used for now", s.summary.first().supporting)
    }

    @Test fun loungeDirectoryGroupsAirportBeforeRailwayAndLabelsAccess() {
        val s = BenefitsPreviewData.populated
        assertEquals(listOf("airport", "railway"), s.loungeGroups.map { it.key })
        assertTrue(s.loungeGroups[0].rows.all { it.kind == LoungeKind.AIRPORT })
        assertEquals(s.lounges.size, s.loungeGroups.sumOf { it.rows.size })
        assertEquals(s.lounges.size, s.loungeTotal)
        val sky = s.lounges.first { it.id == "blr-t1-sky-lounge" }
        // "Sky Lounge (Domestic)" says it already.
        assertEquals("Bengaluru · BLR · T1", sky.detail)
        assertEquals("New Delhi · DEL · T3 · Domestic", s.lounges.first { it.id == "del-t3-meadow" }.detail)
        // Most visits first.
        assertEquals(listOf("2 left", "1 left", "1 left"), sky.access.map { it.availableText })
        val horizon = s.lounges.first { it.id == "bom-t2-horizon" }
        assertEquals("International", horizon.zoneLabel)
    }

    @Test fun searchFiltersButKeepsTheUnfilteredTotal() {
        val s = BenefitsPreviewData.noMatch
        assertTrue(s.lounges.isEmpty())
        assertTrue(s.loungeGroups.isEmpty())
        assertEquals(BenefitsPreviewData.populated.loungeTotal, s.loungeTotal)
        assertFalse(s.isEmpty)
        assertEquals(setOf("del-t3-meadow", "ndls-rail-rest"), BenefitsPreviewData.searchDelhi.lounges.map { it.id }.toSet())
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
        val s = BenefitsPresenter.build(f.catalog, f.lounges, f.instruments, f.entitlements.copy(entitlements = listOf(missed)), "", f.TODAY)
        assertTrue(s.close.isEmpty())
        val row = s.rest.single().benefit
        assertNull(row.gate)
        assertEquals("This needed ₹10,000 spent last month. You spent ₹4,000. Spend ₹10,000 this month to get it next month.", row.explanation)
        assertEquals("None right now", s.summary.single().supporting)
    }

    @Test fun aRailwayLoungeDoesNotBorrowTheAirportCount() {
        val rail = BenefitsPreviewData.populated.lounges.first { it.id == "ndls-rail-rest" }
        assertEquals(listOf("Not unlocked yet"), rail.access.map { it.availableText })
        // The programme's rule series is the airport one: with no railway benefit on the card there is no count to show.
        val airportOnly = BenefitsPreviewData.entitlements.copy(
            entitlements = BenefitsPreviewData.entitlements.entitlements.filterNot { it.benefitType == BenefitType.RAILWAY_LOUNGE },
        )
        val s = BenefitsPresenter.build(BenefitsPreviewData.catalog, BenefitsPreviewData.lounges, f.instruments, airportOnly, "", f.TODAY)
        val access = s.lounges.first { it.id == "ndls-rail-rest" }.access.single()
        assertEquals(f.HARBOR, access.instrumentId)
        assertNull(access.available)
        assertNull(access.availableText)
    }

    @Test fun aLinkOpensOnlyTheRoomsItsZonesAndExceptionsLeave() {
        fun opened(zones: List<LinkZone>?, except: List<String> = emptyList()): Set<String> {
            val link = f.catalog.cardProgrammes.single { it.productId == "lsb-harbor-credit" }.copy(zones = zones, except = except)
            val lounges = BenefitsPreviewData.lounges.let { d -> d.copy(lounges = d.lounges.map { if (it.id == "maa-t1-palm") it.copy(zone = LoungeZone.BOTH) else it }) }
            return BenefitsPresenter.build(f.catalog.copy(cardProgrammes = listOf(link)), lounges, f.instruments, f.entitlements, "", f.TODAY)
                .lounges.map { it.id }.toSet()
        }
        val all = setOf("blr-t1-sky-lounge", "bom-t2-horizon", "maa-t1-palm", "ndls-rail-rest", "hwh-rail-riverside")
        assertEquals(all, opened(null))
        assertEquals(all - "bom-t2-horizon", opened(null, except = listOf("bom-t2-horizon", "closed-long-ago")))
        assertEquals(setOf("blr-t1-sky-lounge", "maa-t1-palm"), opened(listOf(LinkZone.DOMESTIC)))
        assertEquals(setOf("bom-t2-horizon", "maa-t1-palm"), opened(listOf(LinkZone.ABROAD, LinkZone.INTERNATIONAL)))
        assertEquals(emptySet<String>(), opened(listOf(LinkZone.ABROAD)))
    }

    @Test fun aRoomForBothKindsOfPassengersShowsTheCountTheCardHas() {
        val both = f.lounges.copy(lounges = f.lounges.lounges.map { if (it.id == "blr-t1-sky-lounge") it.copy(zone = LoungeZone.BOTH) else it })
        val sky = BenefitsPresenter.build(f.catalog, both, f.instruments, f.entitlements, "", f.TODAY).lounges.first { it.id == "blr-t1-sky-lounge" }
        assertEquals(listOf("2 left", "1 left", "1 left"), sky.access.map { it.availableText })
        assertEquals("Domestic and international", sky.zoneLabel)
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

    @Test fun oneFigureOverTwoKindsOfLoungeSaysSo() {
        val s = BenefitsPreviewData.populated.summary
        assertEquals(listOf("Domestic airport", "Railway"), s.map { it.label })
        val abroad = f.entitlements.entitlements.first { it.instrumentId == f.HARBOR }.copy(benefitType = BenefitType.INTERNATIONAL_AIRPORT_LOUNGE)
        val both = BenefitsPresenter.build(f.catalog, f.lounges, f.instruments, f.entitlements.copy(entitlements = f.entitlements.entitlements + abroad), "", f.TODAY).summary.first()
        assertEquals("Airport", both.label)
        assertEquals("Domestic and international, on 3 cards", both.short)
        assertEquals(6, both.count)
        val only = BenefitsPresenter.build(f.catalog, f.lounges, f.instruments, f.entitlements.copy(entitlements = listOf(abroad)), "", f.TODAY).summary.single()
        assertEquals("International airport", only.label)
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
        assertTrue(pending.loungeTotal > 0)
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
        override suspend fun logBenefitUse(id: dev.thecodepapaya.cardmaxxing.core.model.InstrumentId, type: dev.thecodepapaya.cardmaxxing.core.model.BenefitType, at: java.time.Instant) {
            error("write failed")
        }
    }

    @Test fun logResultSaysWhetherItFailedSoTheScreenPicksTheHaptic() = runTest(dispatcher) {
        val clock = java.time.Clock.fixed(FakeData.NOW, java.time.ZoneOffset.UTC)
        val ok = BenefitsViewModel(UiEnv(FakeUiSource(), clock))
        backgroundScope.launch { ok.state.collect {} }
        ok.logVisit(FakeData.HARBOR, dev.thecodepapaya.cardmaxxing.core.model.BenefitType.DOMESTIC_AIRPORT_LOUNGE, "Lakeshore Harbor Credit ending 7720")
        assertTrue(ok.state.value.message!!.startsWith("Marked"))
        assertFalse(ok.state.value.messageFailed)
        ok.messageShown()
        assertNull(ok.state.value.message)

        val bad = BenefitsViewModel(UiEnv(FailingLogSource(), clock))
        backgroundScope.launch { bad.state.collect {} }
        bad.logVisit(FakeData.HARBOR, dev.thecodepapaya.cardmaxxing.core.model.BenefitType.DOMESTIC_AIRPORT_LOUNGE, "x")
        assertTrue(bad.state.value.messageFailed)
    }
}
