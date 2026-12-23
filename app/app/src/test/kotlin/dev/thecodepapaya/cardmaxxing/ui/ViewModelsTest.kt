package dev.thecodepapaya.cardmaxxing.ui

import dev.thecodepapaya.cardmaxxing.ui.benefits.BenefitsViewModel
import dev.thecodepapaya.cardmaxxing.ui.cards.CardsViewModel
import dev.thecodepapaya.cardmaxxing.ui.carddetail.CardDetailViewModel
import dev.thecodepapaya.cardmaxxing.ui.home.HomeViewModel
import dev.thecodepapaya.cardmaxxing.ui.onboarding.OnboardingViewModel
import dev.thecodepapaya.cardmaxxing.ui.onboarding.PermissionStatus
import dev.thecodepapaya.cardmaxxing.ui.preview.FakeData
import dev.thecodepapaya.cardmaxxing.ui.preview.FakeUiSource
import dev.thecodepapaya.cardmaxxing.ui.review.ReviewViewModel
import dev.thecodepapaya.cardmaxxing.ui.settings.SettingsViewModel
import dev.thecodepapaya.cardmaxxing.ui.source.UiEnv
import dev.thecodepapaya.cardmaxxing.ui.source.UploadResult
import dev.thecodepapaya.cardmaxxing.ui.spend.SpendPeriod
import dev.thecodepapaya.cardmaxxing.ui.spend.SpendViewModel
import dev.thecodepapaya.cardmaxxing.core.model.BenefitType
import dev.thecodepapaya.cardmaxxing.core.model.RawSmsId
import dev.thecodepapaya.cardmaxxing.core.ports.LlmAvailability
import dev.thecodepapaya.cardmaxxing.core.ports.ScrubResult
import java.time.Clock
import java.time.ZoneOffset
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ViewModelsTest {
    private val dispatcher = UnconfinedTestDispatcher()
    private lateinit var source: FakeUiSource
    private lateinit var env: UiEnv

    @Before fun setUp() {
        Dispatchers.setMain(dispatcher)
        source = FakeUiSource()
        env = UiEnv(source, Clock.fixed(FakeData.NOW, ZoneOffset.UTC))
    }

    @After fun tearDown() = Dispatchers.resetMain()

    /** WhileSubscribed flows need a collector before they emit. */
    private fun <T> TestScope.collect(flow: StateFlow<T>) {
        backgroundScope.launch(dispatcher) { flow.collect {} }
    }

    @Test fun homeReactsToNewData() = runTest(dispatcher) {
        val vm = HomeViewModel(env)
        collect(vm.state)
        assertFalse(vm.state.value.loading)
        assertEquals(1, vm.state.value.unmappedCards)
        source.reviewQueue.value = emptyList()
        assertEquals(0, vm.state.value.reviewCount)
    }

    @Test fun mappingANewCardMovesItToCreditCards() = runTest(dispatcher) {
        val vm = CardsViewModel(env)
        collect(vm.state)
        assertEquals(1, vm.state.value.newlyDetected.size)
        vm.map(FakeData.NEW_CARD, "nwb-pulse-upi-credit")
        assertTrue(source.actions.contains("map card-new nwb-pulse-upi-credit"))
        assertTrue(vm.state.value.newlyDetected.isEmpty())
        assertTrue(vm.state.value.creditCards.any { it.id == FakeData.NEW_CARD && it.name == "Northwind Pulse UPI x9087" })
        vm.rename(FakeData.NEW_CARD, "  ")
        assertTrue(source.actions.contains("rename card-new null"))
        vm.setArchived(FakeData.NEW_CARD, true)
        assertTrue(vm.state.value.archived.any { it.id == FakeData.NEW_CARD })
    }

    @Test fun cardDetailLogsAVisitAtTheClockTime() = runTest(dispatcher) {
        val vm = CardDetailViewModel(env, FakeData.AURORA)
        collect(vm.state)
        assertEquals("Northwind Aurora Credit x4401", vm.state.value.name)
        vm.logUse(BenefitType.DOMESTIC_AIRPORT_LOUNGE)
        assertEquals("log card-a DOMESTIC_AIRPORT_LOUNGE ${FakeData.NOW}", source.actions.last())
    }

    @Test fun spendFilters() = runTest(dispatcher) {
        val vm = SpendViewModel(env)
        collect(vm.state)
        assertEquals("₹9,898", vm.state.value.total)
        vm.setRail(dev.thecodepapaya.cardmaxxing.core.model.Rail.UPI)
        assertEquals("₹4,750", vm.state.value.total)
        vm.setInstrument(FakeData.SAVINGS)
        assertEquals("₹250", vm.state.value.total)
        vm.setPeriod(SpendPeriod.LAST_MONTH)
        assertEquals("₹0", vm.state.value.total)
    }

    @Test fun oneTapLoungeLogShowsAMessage() = runTest(dispatcher) {
        val vm = BenefitsViewModel(env)
        collect(vm.state)
        vm.logVisit(FakeData.HARBOR, BenefitType.DOMESTIC_AIRPORT_LOUNGE, "Lakeshore Harbor Credit x7720")
        assertTrue(source.actions.last().startsWith("log card-h DOMESTIC_AIRPORT_LOUNGE"))
        assertEquals("Logged a domestic airport lounge visit on Lakeshore Harbor Credit x7720", vm.state.value.message)
        vm.messageShown()
        assertNull(vm.state.value.message)
        vm.setQuery("ndls")
        assertEquals(listOf("ndls-rail-rest"), vm.state.value.lounges.map { it.id })
    }

    @Test fun reviewPreviewThenApproveSendsOnlyAfterPreview() = runTest(dispatcher) {
        val vm = ReviewViewModel(env)
        collect(vm.state)
        vm.approve() // no preview open: nothing happens
        assertFalse(source.actions.any { it.startsWith("approve") })
        vm.openPreview(RawSmsId("r1"))
        val p = vm.state.value.preview!!
        assertFalse(p.unsafe)
        assertTrue(p.text.contains("{AMT}"))
        vm.approve()
        assertEquals("approve r1", source.actions.last())
        // The sheet stays open and shows what happened; nothing goes to the snackbar.
        assertEquals("Sent. Message read", vm.state.value.outcome?.title)
        assertNull(vm.state.value.message)
        vm.closePreview()
        assertNull(vm.state.value.preview)
    }

    @Test fun reviewApproveReportsWhatActuallyHappened() = runTest(dispatcher) {
        val vm = ReviewViewModel(env)
        collect(vm.state)
        source.approveResult = UploadResult.BACKEND_UNAVAILABLE
        vm.openPreview(RawSmsId("r1"))
        vm.approve()
        assertEquals("Couldn't reach the server", vm.state.value.outcome?.title)
        assertFalse(vm.state.value.outcome!!.sent)
        vm.closePreview()
        // A failure in the pipeline or network is reported, not thrown into viewModelScope.
        source.approveError = IllegalStateException("boom")
        vm.openPreview(RawSmsId("r1"))
        vm.approve()
        assertEquals("Couldn't send", vm.state.value.outcome?.title)
        vm.closePreview()
        assertNull(vm.state.value.preview)
    }

    @Test fun failedWritesShowAMessageInsteadOfCrashing() = runTest(dispatcher) {
        source.writeError = IllegalStateException("disk full")
        val benefits = BenefitsViewModel(env)
        collect(benefits.state)
        benefits.logVisit(FakeData.HARBOR, BenefitType.DOMESTIC_AIRPORT_LOUNGE, "Lakeshore Harbor Credit x7720")
        assertEquals("Could not log the visit; try again", benefits.state.value.message)
        val detail = CardDetailViewModel(env, FakeData.AURORA)
        collect(detail.state)
        detail.logUse(BenefitType.DOMESTIC_AIRPORT_LOUNGE)
        assertEquals("Could not log the visit; try again", detail.state.value.message)
        val review = ReviewViewModel(env)
        collect(review.state)
        review.dismiss(RawSmsId("r2"))
        assertEquals("Could not dismiss the message; try again", review.state.value.message)
        review.openPreview(RawSmsId("r1"))
        review.decline()
        assertEquals("Could not update the message; try again", review.state.value.message)
    }

    @Test fun reviewRefusesToSendTextWithLongDigitRuns() = runTest(dispatcher) {
        source.scrub = ScrubResult("Txn ref 600112345678 of INR {AMT}", emptyList())
        val vm = ReviewViewModel(env)
        collect(vm.state)
        vm.openPreview(RawSmsId("r1"))
        assertTrue(vm.state.value.preview!!.unsafe)
        vm.approve()
        assertFalse(source.actions.any { it.startsWith("approve") })
        assertNotNull(vm.state.value.message)
    }

    @Test fun reviewDeclineAndDismiss() = runTest(dispatcher) {
        val vm = ReviewViewModel(env)
        collect(vm.state)
        vm.openPreview(RawSmsId("r1"))
        vm.decline()
        assertEquals("decline r1", source.actions.last())
        vm.dismiss(RawSmsId("r2"))
        assertEquals(listOf(RawSmsId("r1")), vm.state.value.items.map { it.id })
    }

    @Test fun settingsOverrideAndLlm() = runTest(dispatcher) {
        source.llm = LlmAvailability.AVAILABLE
        val vm = SettingsViewModel(env)
        collect(vm.state)
        assertEquals(LlmAvailability.AVAILABLE, vm.state.value.llmAvailability)
        assertFalse(vm.state.value.showAdvanced)
        vm.setAdvanced(true)
        assertTrue(vm.state.value.showAdvanced)
        vm.setOverride(FakeData.AURORA, 9)
        assertEquals("Set by you", vm.state.value.cycles.first { it.instrumentId == FakeData.AURORA }.method)
        vm.setOverride(FakeData.AURORA, null)
        assertEquals("From statement SMS", vm.state.value.cycles.first { it.instrumentId == FakeData.AURORA }.method)
        vm.syncNow()
        assertEquals("sync", source.actions.last())
    }

    @Test(expected = IllegalArgumentException::class)
    fun settingsRejectsOutOfRangeOverride() {
        SettingsViewModel(env).setOverride(FakeData.AURORA, 32)
    }

    @Test fun onboardingStartsSyncOnceAndBackfillOnlyWithPermission() = runTest(dispatcher) {
        val vm = OnboardingViewModel(env)
        collect(vm.state)
        vm.startSync(); vm.startSync()
        assertEquals(1, source.actions.count { it == "firstSync" })
        vm.onPermission(PermissionStatus.RECEIVE_ONLY)
        assertFalse(source.actions.contains("backfill"))
        vm.onPermission(PermissionStatus.GRANTED)
        vm.onPermission(PermissionStatus.GRANTED)
        assertEquals(1, source.actions.count { it == "backfill" })
        var done = false
        vm.finish { done = true }
        assertTrue(done)
        assertTrue(source.onboardingDone.value)
    }
}
