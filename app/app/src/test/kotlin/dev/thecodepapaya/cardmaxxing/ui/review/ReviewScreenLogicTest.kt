package dev.thecodepapaya.cardmaxxing.ui.review

import dev.thecodepapaya.cardmaxxing.ui.design.Tone
import dev.thecodepapaya.cardmaxxing.ui.preview.FakeData
import dev.thecodepapaya.cardmaxxing.ui.preview.FakeUiSource
import dev.thecodepapaya.cardmaxxing.ui.preview.ReviewFakeData
import dev.thecodepapaya.cardmaxxing.ui.source.ReviewEntry
import dev.thecodepapaya.cardmaxxing.ui.source.UiEnv
import dev.thecodepapaya.cardmaxxing.ui.source.UiSource
import dev.thecodepapaya.cardmaxxing.core.model.RawSmsId
import java.time.Clock
import java.time.ZoneOffset
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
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

/** Presenter and ViewModel behaviour behind the review screen's states (not the pixels; see the screenshot test). */
@OptIn(ExperimentalCoroutinesApi::class)
class ReviewScreenLogicTest {
    private val dispatcher = UnconfinedTestDispatcher()

    @Before fun setUp() = Dispatchers.setMain(dispatcher)

    @After fun tearDown() = Dispatchers.resetMain()

    private fun <T> TestScope.collect(flow: StateFlow<T>) {
        backgroundScope.launch(dispatcher) { flow.collect {} }
    }

    private fun env(source: UiSource) = UiEnv(source, Clock.fixed(FakeData.NOW, ZoneOffset.UTC))

    @Test fun rowsCarryStatusMetaAndAttempts() {
        val rows = ReviewPresenter.build(ReviewFakeData.queue, FakeData.TODAY).associateBy { it.id.value }
        val r1 = rows.getValue("r1")
        assertEquals("NWBANK", r1.senderName)
        assertEquals("Needs your OK", r1.status)
        assertEquals(Tone.Accent, r1.statusTone)
        assertTrue(r1.meta.startsWith("NWBANK · "))
        assertEquals(r1.reason, r1.detail) // never tried: no count
        // Only messages waiting on the user's OK are accented; nothing on this screen is a warning.
        assertEquals(Tone.Neutral, rows.getValue("r2").statusTone) // unknown card: nothing to do from here
        assertEquals(Tone.Neutral, rows.getValue("r3").statusTone) // server unreachable: retried by the app
        assertEquals(Tone.Neutral, rows.getValue("r5").statusTone) // template did not fit
        assertTrue(rows.values.none { it.statusTone == Tone.Warning || it.statusTone == Tone.Negative })
        assertTrue(rows.getValue("r3").detail.endsWith("tried 2 times"))
        assertTrue(rows.getValue("r2").detail.endsWith("tried once"))
        assertFalse(rows.getValue("r5").canSend) // the server's template did not fit: sending again would not help
    }

    @Test fun sendLabelNeverContradictsTheStatus() {
        val rows = ReviewPresenter.build(ReviewFakeData.queue, FakeData.TODAY).associateBy { it.id.value }
        assertEquals("Check and send", rows.getValue("r1").sendLabel)
        assertEquals("Try again now", rows.getValue("r3").sendLabel)
        assertEquals("Send anyway", rows.getValue("r4").sendLabel) // "You chose not to send it"
        assertEquals(Tone.Accent, ReviewPresenter.status(dev.thecodepapaya.cardmaxxing.core.model.ReviewReason.LLM_GUARD_REJECTED).second)
    }

    @Test fun summarySplitsReadyFromOthers() {
        val state = ReviewUiState(loading = false, items = ReviewPresenter.build(ReviewFakeData.queue, FakeData.TODAY))
        assertEquals("5 messages · 3 ready to send", state.summary)
        assertEquals(3, state.sendable.size)
        assertEquals(2, state.others.size)
        assertNull(ReviewUiState(loading = false).summary)
        val onlyOther = ReviewPresenter.build(FakeData.review.drop(1), FakeData.TODAY)
        assertEquals("1 message · all stay on this phone", ReviewPresenter.summary(onlyOther))
    }

    @Test fun previewLegendCountsReplacements() {
        val id = RawSmsId("r1")
        assertTrue(ScrubPreview(id, "", "", 0, false).replacedSummary.startsWith("Nothing was replaced"))
        assertTrue(ScrubPreview(id, "", "", 1, false).replacedSummary.startsWith("1 detail replaced"))
        assertTrue(ScrubPreview(id, "", "", 5, false).replacedSummary.startsWith("5 details replaced"))
    }

    @Test fun preparingFlagCoversOnlyTheScrub() = runTest(dispatcher) {
        val vm = ReviewViewModel(env(FakeUiSource()))
        collect(vm.state)
        vm.openPreview(RawSmsId("r1"))
        assertNull(vm.state.value.preparingId)
        assertEquals(RawSmsId("r1"), vm.state.value.preview?.id)
        assertFalse(vm.state.value.sending)
        vm.approve()
        assertFalse(vm.state.value.sending)
        // The sheet stays open on the result until the user closes it.
        assertEquals(RawSmsId("r1"), vm.state.value.preview?.id)
        assertEquals(Tone.Positive, vm.state.value.outcome?.tone)
        assertTrue(vm.state.value.outcome!!.sent)
        vm.approve() // a second tap on a finished send does nothing
        vm.closePreview()
        assertNull(vm.state.value.preview)
        assertNull(vm.state.value.outcome)
    }

    @Test fun outcomesSayWhatHappenedAndWhetherItWasSent() {
        val ok = ReviewPresenter.outcome(dev.thecodepapaya.cardmaxxing.ui.source.UploadResult.PARSED)
        assertTrue(ok.sent)
        assertEquals(Tone.Positive, ok.tone)
        val down = ReviewPresenter.outcome(dev.thecodepapaya.cardmaxxing.ui.source.UploadResult.BACKEND_UNAVAILABLE)
        assertFalse(down.sent)
        assertEquals(Tone.Negative, down.tone)
        assertTrue(ReviewPresenter.outcome(dev.thecodepapaya.cardmaxxing.ui.source.UploadResult.STILL_QUEUED).sent)
        assertFalse(ReviewPresenter.outcome(dev.thecodepapaya.cardmaxxing.ui.source.UploadResult.NOT_PROCESSED).sent)
        assertFalse(ReviewPresenter.sendFailed.sent)
    }

    @Test fun heroCountsWhatWaitsForTheOwner() {
        val full = ReviewUiState(loading = false, items = ReviewPresenter.build(ReviewFakeData.queue, FakeData.TODAY))
        assertEquals("3", full.heroCount)
        assertEquals("waiting for your OK", full.heroLabel)
        val onlyOther = ReviewPresenter.build(FakeData.review.drop(1), FakeData.TODAY)
        assertEquals("1", ReviewPresenter.heroCount(onlyOther))
        assertEquals("message kept on this phone", ReviewPresenter.heroLabel(onlyOther))
        assertEquals("5 replaced", ScrubPreview(RawSmsId("r1"), "", "", 5, false).replacedChip)
        assertEquals("Blocked", ScrubPreview(RawSmsId("r1"), "", "", 5, true).replacedChip)
    }

    @Test fun dismissConfirmsWithASnackbar() = runTest(dispatcher) {
        val source = FakeUiSource()
        val vm = ReviewViewModel(env(source))
        collect(vm.state)
        vm.dismiss(RawSmsId("r2"))
        assertEquals("Dismissed. The message stays stored on this phone", vm.state.value.message)
        assertFalse(vm.state.value.messageFailed)
        assertEquals(listOf(RawSmsId("r1")), vm.state.value.items.map { it.id })
    }

    @Test fun aQueueThatFailsToLoadShowsErrorAndRetryRecovers() = runTest(dispatcher) {
        val fake = FakeUiSource()
        var fail = true
        val source = object : UiSource by fake {
            override val reviewQueue: Flow<List<ReviewEntry>> = flow {
                if (fail) throw IllegalStateException("database closed")
                emitAll(fake.reviewQueue)
            }
        }
        val vm = ReviewViewModel(env(source))
        collect(vm.state)
        assertTrue(vm.state.value.loadFailed)
        assertFalse(vm.state.value.loading)
        fail = false
        vm.retry()
        assertFalse(vm.state.value.loadFailed)
        assertEquals(2, vm.state.value.items.size)
    }
}
