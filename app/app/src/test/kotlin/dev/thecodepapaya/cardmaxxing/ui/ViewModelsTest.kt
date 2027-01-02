package dev.thecodepapaya.cardmaxxing.ui

import dev.thecodepapaya.cardmaxxing.core.model.InstrumentKind
import dev.thecodepapaya.cardmaxxing.ui.cards.AskAgain
import dev.thecodepapaya.cardmaxxing.ui.cards.CardAnswer
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelStore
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
import dev.thecodepapaya.cardmaxxing.ui.source.UiSource
import dev.thecodepapaya.cardmaxxing.ui.source.UploadResult
import dev.thecodepapaya.cardmaxxing.ui.spend.SpendPeriod
import dev.thecodepapaya.cardmaxxing.ui.spend.SpendViewModel
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentId
import dev.thecodepapaya.cardmaxxing.core.model.RawSmsId
import dev.thecodepapaya.cardmaxxing.core.ports.LlmAvailability
import dev.thecodepapaya.cardmaxxing.core.ports.ScrubResult
import java.time.Clock
import java.time.ZoneOffset
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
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
        vm.answer(FakeData.NEW_CARD, CardAnswer("nwb", InstrumentKind.CREDIT_CARD, "nwb-pulse-upi-credit"))
        assertTrue(source.actions.contains("map card-new nwb-pulse-upi-credit"))
        assertTrue(vm.state.value.newlyDetected.isEmpty())
        assertTrue(vm.state.value.creditCards.any { it.id == FakeData.NEW_CARD && it.name == "Northwind Pulse UPI ending 9087" })
        vm.rename(FakeData.NEW_CARD, "  ")
        assertTrue(source.actions.contains("rename card-new null"))
        vm.setArchived(FakeData.NEW_CARD, true)
        assertTrue(vm.state.value.archived.any { it.id == FakeData.NEW_CARD })
    }

    /** A card with the same bank, kind and digits turns up between the user's choice and its save (D114). */
    @Test fun aMergeNobodyWasAskedAboutIsAskedAboutAndNotDone() = runTest(dispatcher) {
        val answer = CardAnswer("lsb", InstrumentKind.CREDIT_CARD, "lsb-harbor-credit")
        val vm = CardsViewModel(env)
        collect(vm.state)
        val late = source.instruments.value.single { it.id == FakeData.NEW_CARD }.copy(id = InstrumentId("late"), issuerId = "lsb", unlisted = true)
        source.instruments.value += late
        val before = source.instruments.value
        vm.answer(FakeData.NEW_CARD, answer)
        assertEquals(before, source.instruments.value)
        assertEquals(AskAgain(FakeData.NEW_CARD, answer), vm.state.value.askAgain)
        assertNull("it is a question, not a failure", vm.state.value.message)
        vm.askedAgain()
        assertNull(vm.state.value.askAgain)
        assertTrue(vm.moves.value.isEmpty())

        // Card detail asks in the same way, and follows the card that is kept once the user has agreed.
        val detail = CardDetailViewModel(env, FakeData.NEW_CARD)
        collect(detail.state)
        detail.answer(answer)
        assertEquals(before, source.instruments.value)
        assertEquals(answer, detail.askAgain.value)
        detail.askedAgain()
        detail.answer(answer.copy(mergeWith = late.id))
        assertNull(detail.askAgain.value)
        assertEquals(before.size - 1, source.instruments.value.size)
        assertEquals("lsb-harbor-credit", source.instruments.value.single { it.id == detail.current }.productId)
    }

    /** Holds every card write until [gate] opens, as a database busy with something else would. */
    private class SlowSource(val fake: FakeUiSource) : UiSource by fake {
        val gate = CompletableDeferred<Unit>()
        override suspend fun chooseProduct(id: InstrumentId, productId: String, mergeWith: InstrumentId?): InstrumentId { gate.await(); return fake.chooseProduct(id, productId, mergeWith) }
        override suspend fun archiveInstrument(id: InstrumentId, archived: Boolean) { gate.await(); fake.archiveInstrument(id, archived) }
    }

    /** Leaving the screen clears its ViewModel at once, before or after the sheet's choice is handed over. */
    @Test fun aChoiceMadeWhileLeavingIsStillSaved() = runTest(dispatcher) {
        val slow = SlowSource(source)
        val slowEnv = UiEnv(slow, env.clock)
        val store = ViewModelStore()
        val cards = CardsViewModel(slowEnv).also { store.put("cards", it) }
        val detail = CardDetailViewModel(slowEnv, FakeData.NEW_CARD).also { store.put("detail", it) }
        cards.answer(FakeData.NEW_CARD, CardAnswer("nwb", InstrumentKind.CREDIT_CARD, "nwb-pulse-upi-credit"))
        store.clear()
        detail.hide()
        assertTrue(source.actions.isEmpty())
        slow.gate.complete(Unit)
        val saved = source.instruments.value.single { it.id == FakeData.NEW_CARD }
        assertEquals("nwb-pulse-upi-credit", saved.productId)
        assertTrue(saved.archived)
    }

    /** Hiding works at once on any card, account or wallet, says so and can be taken back; so can showing it again. */
    @Test fun hidingFromTheCardsOwnPageCanBeUndone() = runTest(dispatcher) {
        val vm = CardDetailViewModel(env, FakeData.SAVINGS)
        collect(vm.state)
        assertEquals(false, vm.state.value.hidden)
        vm.hide()
        assertEquals(true, vm.state.value.hidden)
        assertEquals("Hidden. You can bring it back from\u00A0Cards.", vm.state.value.message)
        vm.undoHide(vm.state.value.undoHide!!)
        assertEquals(false, vm.state.value.hidden)
        vm.hide()
        vm.show()
        assertEquals(false, vm.state.value.hidden)
        assertEquals("Back in Cards", vm.state.value.message)
        assertEquals(true, vm.state.value.undoHide)
        vm.messageShown()
        assertNull(vm.state.value.undoHide)
    }

    @Test fun anAccountOfAnotherCountryIsCountedInAndOut() = runTest(dispatcher) {
        source.instruments.value = dev.thecodepapaya.cardmaxxing.ui.preview.AbroadSamples.instruments
        val vm = CardDetailViewModel(env, dev.thecodepapaya.cardmaxxing.ui.preview.AbroadSamples.ACCOUNT)
        collect(vm.state)
        assertEquals(false, vm.state.value.countsInSpend)
        vm.countInSpend(true)
        assertEquals(true, vm.state.value.countsInSpend)
        vm.countInSpend(false)
        assertEquals(false, vm.state.value.countsInSpend)
    }

    @Test fun cardDetailLogsAVisitAtTheClockTime() = runTest(dispatcher) {
        val vm = CardDetailViewModel(env, FakeData.AURORA)
        collect(vm.state)
        assertEquals("Northwind Aurora Credit ending 4401", vm.state.value.name)
        vm.markUsed(vm.state.value.benefits.first { it.canLogUse })
        assertEquals("log card-a nwb-aurora-credit.dom-lounge DOMESTIC_AIRPORT_LOUNGE ${FakeData.NOW}", source.actions.last())
    }

    @Test fun spendFilters() = runTest(dispatcher) {
        val vm = SpendViewModel(env, saved = SavedStateHandle())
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
        vm.markUsed(vm.state.value.ready.first().rows.first())
        assertTrue(source.actions.last().startsWith("log card-h lsb-harbor-credit.dom-lounge DOMESTIC_AIRPORT_LOUNGE"))
        assertEquals("Marked one visit used on Lakeshore Harbor Credit ending\u00A07720", vm.state.value.message)
        // "Undo" takes back that one.
        val use = vm.state.value.undo!!
        vm.removeUse(use)
        assertEquals("remove use ${use.value}", source.actions.last())
        vm.messageShown()
        assertNull(vm.state.value.message)
        assertNull(vm.state.value.undo)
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
        assertEquals("Done, we can read it now", vm.state.value.outcome?.title)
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
        assertEquals("That didn't go through", vm.state.value.outcome?.title)
        assertFalse(vm.state.value.outcome!!.sent)
        vm.closePreview()
        // A failure in the pipeline or network is reported, not thrown into viewModelScope.
        source.approveError = IllegalStateException("boom")
        vm.openPreview(RawSmsId("r1"))
        vm.approve()
        assertEquals("That didn't work", vm.state.value.outcome?.title)
        vm.closePreview()
        assertNull(vm.state.value.preview)
    }

    @Test fun failedWritesShowAMessageInsteadOfCrashing() = runTest(dispatcher) {
        source.writeError = IllegalStateException("disk full")
        val benefits = BenefitsViewModel(env)
        collect(benefits.state)
        benefits.markUsed(benefits.state.value.ready.first().rows.first())
        assertEquals("Couldn't save that. Please try again.", benefits.state.value.message)
        val detail = CardDetailViewModel(env, FakeData.AURORA)
        collect(detail.state)
        detail.markUsed(detail.state.value.benefits.first { it.canLogUse })
        assertEquals("Couldn't save that. Please try again.", detail.state.value.message)
        val review = ReviewViewModel(env)
        collect(review.state)
        review.dismiss(RawSmsId("r2"))
        assertEquals("Couldn't skip this message. Try again.", review.state.value.message)
        review.openPreview(RawSmsId("r1"))
        review.decline()
        assertEquals("Couldn't save that. Try again.", review.state.value.message)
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
        assertEquals("From your bill messages", vm.state.value.cycles.first { it.instrumentId == FakeData.AURORA }.method)
        vm.syncNow()
        assertEquals("sync", source.actions.last())
    }

    @Test fun sevenTapsOnTheVersionTurnDiagnosticsOnForTheSession() = runTest(dispatcher) {
        val session = MutableStateFlow(false)
        val vm = SettingsViewModel(env, session)
        collect(vm.state)
        repeat(6) { assertFalse(vm.versionTapped()) }
        assertFalse(vm.state.value.showDiagnostics)
        assertTrue(vm.versionTapped())
        assertTrue(vm.state.value.showDiagnostics)
        assertFalse(vm.versionTapped()) // already on: nothing more to say
        // Opening Settings again keeps it.
        val again = SettingsViewModel(env, session)
        collect(again.state)
        assertTrue(again.state.value.showDiagnostics)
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
