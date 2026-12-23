package dev.thecodepapaya.cardmaxxing.ui.benefits

import dev.thecodepapaya.cardmaxxing.ui.preview.BenefitsPreviewData
import dev.thecodepapaya.cardmaxxing.ui.preview.FakeData
import dev.thecodepapaya.cardmaxxing.ui.preview.FakeUiSource
import dev.thecodepapaya.cardmaxxing.ui.source.UiEnv
import dev.thecodepapaya.cardmaxxing.core.model.EntitlementState
import dev.thecodepapaya.cardmaxxing.core.model.EntitlementStatus
import dev.thecodepapaya.cardmaxxing.core.model.catalog.CatalogSnapshot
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
        val s = BenefitsPresenter.build(f.catalog, f.instruments, f.entitlements, "", f.TODAY)
        assertEquals(listOf("airport", "railway"), s.summary.map { it.key })
        val airport = s.summary[0]
        assertEquals("4", airport.value)
        assertEquals("Visits left on 3 cards", airport.supporting)
        assertTrue(airport.available)
        val railway = s.summary[1]
        assertEquals("0", railway.value)
        // The engine's gate remainder, verbatim money formatting.
        assertEquals("Spend ₹14,000 more to unlock", railway.supporting)
        assertFalse(railway.available)
    }

    @Test fun loungeCardsPutAvailableFirstWithCountCaptionAndValidity() {
        val rows = BenefitsPresenter.build(f.catalog, f.instruments, f.entitlements, "", f.TODAY).loungeEntitlements
        assertEquals(EntitlementStatus.LOCKED, rows.last().benefit.status)
        val harbor = rows.first()
        assertEquals(f.HARBOR, harbor.instrumentId)
        assertEquals(2, harbor.benefit.count)
        assertEquals("of 2 visits left this quarter", harbor.benefit.countCaption)
        assertEquals("Valid till 31 Dec", harbor.benefit.caption)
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
        assertEquals("All used this period", s.summary.first().supporting)
    }

    @Test fun loungeDirectoryGroupsAirportBeforeRailwayAndLabelsAccess() {
        val s = BenefitsPreviewData.populated
        assertEquals(listOf("airport", "railway"), s.loungeGroups.map { it.key })
        assertTrue(s.loungeGroups[0].rows.all { it.kind == LoungeKind.AIRPORT })
        assertEquals(s.lounges.size, s.loungeGroups.sumOf { it.rows.size })
        assertEquals(s.lounges.size, s.loungeTotal)
        val sky = s.lounges.first { it.id == "blr-t1-sky-lounge" }
        assertEquals("Bengaluru · BLR · T1 · Domestic", sky.detail)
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
        assertEquals("Lakeshore Harbor Credit x7720", fee.cardName)
        assertEquals("₹87,600", fee.benefit.gate!!.remaining)
        val cashback = other.first { it.benefit.title == "5% cashback on dining" }
        assertEquals("₹320 of ₹500 cap", cashback.benefit.earn)
        assertEquals(3, other.map { it.key }.toSet().size)
    }

    @Test fun rowsLeadWithTheCardAndPutTheKindUnderIt() {
        // Every lounge row is "Domestic airport lounge access"; the card is what tells them apart, so it leads.
        val lounge = BenefitsPreviewData.populated.loungeEntitlements.first()
        assertEquals(lounge.cardLabel, lounge.headline)
        assertEquals("Lakeshore Harbor Credit\u00A0x7720", lounge.headline)
        assertEquals(lounge.benefit.title, lounge.kindLabel)
    }

    @Test fun reasonsDropTheCardNameTheCardAlreadyShows() {
        val p = BenefitsPreviewData.populated
        val harbor = p.loungeEntitlements.first()
        assertEquals("Unlocked by ₹61,000 spend last quarter", harbor.reason)
        // "(1 of 2 used)" repeats the count beside it.
        val aurora = p.loungeEntitlements.first { it.instrumentId == f.AURORA }
        assertEquals("Included with the card", aurora.reason)
        val rail = p.loungeEntitlements.last()
        assertEquals("Spend ₹14,000 more this quarter to unlock 1", rail.reason)
        // No "<card> x1234:" marker: " on <card>" is cut out, the rest of the engine's sentence is kept.
        val fee = p.otherBenefits.first { it.benefit.title == "Renewal fee waiver" }
        assertEquals("Renewal fee waived with ₹3,00,000 spend this card year: spend ₹87,600 more by 4 Aug 2027", fee.reason)
        val cashback = p.otherBenefits.first { it.benefit.title == "5% cashback on dining" }
        assertEquals("₹320 cashback earned this month (cap ₹500)", cashback.reason)
        // The full explanation is untouched for other screens.
        assertTrue(fee.benefit.explanation.contains("Lakeshore Harbor Credit x7720"))
        // Unknown shapes stay whole.
        assertEquals("Something else entirely", BenefitsPresenter.reason("Something else entirely", "Card x1234", "1234", false))
    }

    @Test fun heroColumnsCarryShortStatus() {
        val s = BenefitsPreviewData.populated.summary
        assertEquals(listOf("On 3 cards", "₹14,000 to unlock"), s.map { it.short })
        assertEquals(listOf(4, 0), s.map { it.count })
        assertEquals("All used", BenefitsPreviewData.usedUp.summary.first().short)
        assertEquals("3", BenefitsPreviewData.afterLog.summary.first().value)
    }

    @Test fun dateRangesNameBothYearsWhenTheyCrossOne() {
        val today = java.time.LocalDate.of(2026, 12, 23)
        fun d(y: Int, m: Int, day: Int) = java.time.LocalDate.of(y, m, day)
        assertEquals("1 Oct – 31 Dec", BenefitsPresenter.range(d(2026, 10, 1), d(2026, 12, 31), today))
        assertEquals("5 Aug 2026 – 4 Aug 2027", BenefitsPresenter.range(d(2026, 8, 5), d(2027, 8, 4), today))
        assertEquals("1 Jan – 31 Mar 2027", BenefitsPresenter.range(d(2027, 1, 1), d(2027, 3, 31), today))
        // The card-year fee waiver in the preview data: period and gate window both carry their years.
        val fee = BenefitsPreviewData.populated.otherBenefits.first { it.benefit.title == "Renewal fee waiver" }
        assertEquals("Period 5 Aug 2026 – 4 Aug 2027", fee.benefit.caption)
        assertEquals("", fee.benefit.gate!!.window) // same as the period in the caption, so not repeated
    }

    @Test fun loungeChipsCarryLastFourDigits() {
        val sky = BenefitsPreviewData.populated.lounges.first { it.id == "blr-t1-sky-lounge" }
        assertTrue(sky.access.all { it.last4.length == 4 && it.cardName.endsWith("x" + it.last4) })
    }

    @Test fun partialAndEmptyStates() {
        val noCatalog = BenefitsPreviewData.noCatalog
        assertFalse(noCatalog.catalogReady)
        assertFalse(noCatalog.isEmpty)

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
        override val catalog: Flow<CatalogSnapshot?> = flow {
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
        ok.logVisit(FakeData.HARBOR, dev.thecodepapaya.cardmaxxing.core.model.BenefitType.DOMESTIC_AIRPORT_LOUNGE, "Lakeshore Harbor Credit x7720")
        assertTrue(ok.state.value.message!!.startsWith("Logged"))
        assertFalse(ok.state.value.messageFailed)
        ok.messageShown()
        assertNull(ok.state.value.message)

        val bad = BenefitsViewModel(UiEnv(FailingLogSource(), clock))
        backgroundScope.launch { bad.state.collect {} }
        bad.logVisit(FakeData.HARBOR, dev.thecodepapaya.cardmaxxing.core.model.BenefitType.DOMESTIC_AIRPORT_LOUNGE, "x")
        assertTrue(bad.state.value.messageFailed)
    }
}
