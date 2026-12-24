package dev.thecodepapaya.cardmaxxing.ui.review

import dev.thecodepapaya.cardmaxxing.ui.design.Tone
import dev.thecodepapaya.cardmaxxing.ui.preview.FakeData
import dev.thecodepapaya.cardmaxxing.ui.preview.FakeUiSource
import dev.thecodepapaya.cardmaxxing.ui.preview.ReviewFakeData
import dev.thecodepapaya.cardmaxxing.ui.source.ReviewEntry
import dev.thecodepapaya.cardmaxxing.ui.source.UiEnv
import dev.thecodepapaya.cardmaxxing.ui.source.UiSource
import dev.thecodepapaya.cardmaxxing.ui.source.UploadResult
import dev.thecodepapaya.cardmaxxing.core.model.RawSmsId
import dev.thecodepapaya.cardmaxxing.core.ports.ScrubResult
import java.time.Clock
import java.time.ZoneOffset
import kotlinx.coroutines.CompletableDeferred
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

    private val allText: (ReviewRow) -> String = { listOfNotNull(it.headline, it.meta, it.note).joinToString(" ") }

    @Test fun rowsSayWhatTheMessageIsAndNeverWhyItFailed() {
        val rows = ReviewPresenter.build(ReviewFakeData.queue, FakeData.TODAY).associateBy { it.id.value }
        val r1 = rows.getValue("r1")
        assertEquals("NWBANK", r1.senderName)
        assertTrue(r1.meta.startsWith("NWBANK · "))
        assertEquals("Looks like a payment you made", rows.getValue("r3").headline)
        assertEquals("Looks like a refund", rows.getValue("r4").headline)
        assertEquals("Looks like a card statement", rows.getValue("r5").headline)
        assertEquals("Message from your bank", ReviewPresenter.headline(null))
        // The one note there is helps the user place the message.
        assertEquals("We couldn't tell which card or account this is for.", rows.getValue("r2").note)
        assertTrue(rows.filterKeys { it != "r2" }.values.all { it.note == null })
        val internals = Regex("template|server|scrub|tried|queue|parse|format", RegexOption.IGNORE_CASE)
        rows.values.forEach { assertFalse(allText(it), internals.containsMatchIn(allText(it))) }
        assertFalse(rows.getValue("r5").canSend) // already tried: sending again would not help
    }

    @Test fun messagesSplitIntoThoseACopyCouldHelpAndTheRest() {
        val state = ReviewUiState(loading = false, items = ReviewPresenter.build(ReviewFakeData.queue, FakeData.TODAY))
        assertEquals(listOf("r1", "r3"), state.sendable.map { it.id.value })
        assertEquals(2, state.others.size)
        // The user already said no to r4: it is kept apart, and can still be sent.
        assertEquals(listOf("r4"), state.declined.map { it.id.value })
        assertTrue(state.declined.single().canSend)
        assertEquals(state.items.size, state.sendable.size + state.others.size + state.declined.size)
    }

    @Test fun aMessageThePhoneHasNotTriedIsNotOfferedForSending() {
        val state = ReviewUiState(loading = false, items = ReviewPresenter.build(ReviewFakeData.queue + ReviewFakeData.waiting, FakeData.TODAY))
        assertFalse("r6" in state.sendable.map { it.id.value })
        val row = state.others.single { it.id.value == "r6" }
        assertFalse(row.canSend)
        assertEquals("Your phone is still getting ready to read this one.", row.note)
    }

    @Test fun theSheetShowsWordsInPlaceOfWhatWasHidden() {
        val p = ScrubPreview(RawSmsId("r1"), "", ReviewFakeData.SCRUBBED, 5, false, senderName = "NWBANK")
        assertEquals(listOf("amount", "card number", "shop or person", "date", "balance"), p.parts.filter { it.hidden }.map { it.text })
        assertEquals(
            "Txn of INR amount on NWB card XXcard number at shop or person on date. Avl lmt INR balance",
            p.parts.joinToString("") { it.text },
        )
        assertEquals(ReviewFakeData.SCRUBBED, p.text) // what is sent stays exactly as it was
        assertEquals("5 details hidden.", p.replacedSummary)
        assertEquals("5 hidden", p.replacedChip)
        assertEquals("We'd also see it came from NWBANK, and what kind of message it is.", p.alsoSent)
        assertEquals("We'd also see who sent it, and what kind of message it is.", p.copy(senderName = "").alsoSent)
        assertTrue(p.supporting.contains("Check your name isn't there"))
        // Braces around anything else are ordinary text.
        assertEquals(
            listOf(CopyPart("INR ", false), CopyPart("amount", true), CopyPart(" {FOO}", false)),
            ReviewPresenter.copyParts("INR {AMT} {FOO}"),
        )
    }

    @Test fun nothingHiddenAsksTheUserToCheck() {
        val p = ScrubPreview(RawSmsId("r1"), "", "Hello", 0, false)
        assertEquals(listOf(CopyPart("Hello", false)), p.parts)
        assertEquals("Nothing was hidden.", p.replacedSummary)
        assertEquals("Nothing hidden", p.replacedChip)
        assertTrue(p.supporting.contains("check it first"))
        assertEquals("1 detail hidden.", p.copy(placeholders = 1).replacedSummary)
        assertTrue(p.copy(unsafe = true).supporting.contains("we won't send it"))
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

    /** A refusal or a busy server also counts as "unavailable", after the copy arrived: never claim nothing was sent. */
    @Test fun aMissingAnswerNeverClaimsNothingWasSent() {
        val down = ReviewPresenter.outcome(dev.thecodepapaya.cardmaxxing.ui.source.UploadResult.BACKEND_UNAVAILABLE)
        val settled = ReviewPresenter.outcome(UploadResult.SETTLED_MEANWHILE)
        assertTrue(settled.body.contains("may already have been sent"))
        // Sorted elsewhere is neither a success nor a failure: no haptic.
        assertEquals(listOf(UploadResult.SETTLED_MEANWHILE), UploadResult.entries.filter { ReviewPresenter.outcome(it).settled })
        listOf(down, settled, ReviewPresenter.sendFailed).forEach { assertFalse(Regex("(?i)nothing was sent|not sent|nothing to send").containsMatchIn(it.title + it.body)) }
    }

    @Test fun onlyWhatHappenedIsClaimed() {
        val learned = ReviewPresenter.outcome(UploadResult.PARSED)
        assertTrue(learned.body.contains("Messages like this one"))
        val byPhone = ReviewPresenter.outcome(UploadResult.PARSED_ON_PHONE)
        assertFalse(byPhone.body.contains("Messages like this one"))
        assertTrue(byPhone.body.contains("didn't send"))
    }

    /** The rules are the shared ones, so Send is never offered for a copy the pipeline would refuse (finding 3). */
    @Test fun aCopyWithALinkAUpiIdOrAnAmountCannotBeSent() = runTest(dispatcher) {
        listOf("See https://example.com/a", "Paid to someone@okbank", "Rs 50 debited", "ref 600112345678").forEach { text ->
            assertFalse(text, ReviewPresenter.isUploadSafe(text))
            val source = FakeUiSource().apply { scrub = ScrubResult(text, emptyList()) }
            val vm = ReviewViewModel(env(source))
            collect(vm.state)
            vm.openPreview(RawSmsId("r1"))
            val p = vm.state.value.preview!!
            assertTrue(text, p.unsafe)
            assertEquals("We couldn't hide everything personal in this one, so we won't send it.", p.supporting)
            vm.approve()
            assertFalse(text, source.actions.any { it.startsWith("approve") })
        }
    }

    @Test fun theTextOnScreenGoesWithTheApprovalAndAChangedMessageAsksForAnotherLook() = runTest(dispatcher) {
        val source = FakeUiSource().apply { approveResult = UploadResult.CHANGED }
        val vm = ReviewViewModel(env(source))
        collect(vm.state)
        vm.openPreview(RawSmsId("r1"))
        val shown = vm.state.value.preview!!.text
        vm.approve()
        assertEquals(shown, source.approvedText)
        val outcome = vm.state.value.outcome!!
        assertFalse(outcome.sent)
        assertEquals("This message changed", outcome.title)
        assertEquals("Have another look before sending.", outcome.body)
        vm.approve() // the approval was used up: only a new preview can send
        assertEquals(1, source.actions.count { it.startsWith("approve") })
    }

    @Test fun aMessageBeingReadAsksToTryAgainInAMoment() {
        val busy = ReviewPresenter.outcome(UploadResult.BUSY)
        assertEquals("Still reading this one", busy.title)
        assertEquals("Try again in a moment.", busy.body)
        assertFalse(busy.sent)
        assertEquals("nothing went wrong", Tone.Neutral, busy.tone)
    }

    @Test fun sendIsIgnoredWhileNotNowIsBeingSaved() = runTest(dispatcher) {
        val fake = FakeUiSource()
        val saved = CompletableDeferred<Unit>()
        val source = object : UiSource by fake {
            override suspend fun declineUpload(id: RawSmsId) { saved.await(); fake.declineUpload(id) }
        }
        val vm = ReviewViewModel(env(source))
        collect(vm.state)
        vm.openPreview(RawSmsId("r1"))
        vm.decline()
        vm.approve()
        assertFalse(vm.state.value.sending)
        saved.complete(Unit)
        assertNull(vm.state.value.preview)
        assertFalse(fake.actions.any { it.startsWith("approve") })
        assertEquals("decline r1", fake.actions.last())
    }

    @Test fun dismissConfirmsWithASnackbar() = runTest(dispatcher) {
        val source = FakeUiSource()
        val vm = ReviewViewModel(env(source))
        collect(vm.state)
        vm.dismiss(RawSmsId("r2"))
        assertEquals("Skipped. This message won't be counted.", vm.state.value.message)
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
