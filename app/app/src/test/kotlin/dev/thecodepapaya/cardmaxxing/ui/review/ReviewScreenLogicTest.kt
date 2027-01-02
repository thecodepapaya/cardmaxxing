package dev.thecodepapaya.cardmaxxing.ui.review

import dev.thecodepapaya.cardmaxxing.ui.design.Tone
import dev.thecodepapaya.cardmaxxing.ui.preview.FakeData
import dev.thecodepapaya.cardmaxxing.ui.preview.FakeUiSource
import dev.thecodepapaya.cardmaxxing.ui.preview.ReviewFakeData
import dev.thecodepapaya.cardmaxxing.ui.source.ReviewEntry
import dev.thecodepapaya.cardmaxxing.ui.source.UiEnv
import dev.thecodepapaya.cardmaxxing.ui.source.UiSource
import dev.thecodepapaya.cardmaxxing.ui.source.UploadResult
import dev.thecodepapaya.cardmaxxing.core.model.Instrument
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentId
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentKind
import dev.thecodepapaya.cardmaxxing.core.model.UnprovenAccount
import dev.thecodepapaya.cardmaxxing.ui.common.Names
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

    // ----- "Is this your account?" (P105) -----

    private val nwb7314 = UnprovenAccount("nwb", "7314")
    private val names = Names(FakeData.catalog, FakeData.instruments)
    private fun account(issuer: String, ending: String, archived: Boolean = false) = FakeData.instruments.first().copy(
        id = InstrumentId("acct:$issuer:$ending"), kind = InstrumentKind.BANK_ACCOUNT, issuerId = issuer, last4 = ending, productId = null, nickname = null, cardName = null, archived = archived,
    )
    private fun questions(entries: List<ReviewEntry>, held: List<Instrument> = emptyList()) =
        ReviewPresenter.questions(entries, emptyList(), held, Names(FakeData.catalog, held), FakeData.TODAY)

    @Test fun oneQuestionStandsForAllMessagesAboutAnAccount() {
        val (northwind, unknown) = questions(ReviewFakeData.accounts)
        assertEquals("Northwind bank account ending 7314", northwind.title)
        assertEquals(listOf("a1", "a2", "a3"), northwind.ids.map { it.value })
        assertEquals("the newest", RawSmsId("a1"), northwind.row.id)
        assertEquals("2 more messages are about this account.", northwind.note)
        assertEquals("Yes, it's my Northwind bank account", northwind.yes)
        assertEquals("We'll add these 3 messages to it.", northwind.yesMeans)
        // A sender the app has no bank for.
        assertEquals("Bank account ending 2207", unknown.title)
        assertEquals("Yes, it's my bank account", unknown.yes)
        assertNull(unknown.note)
        assertEquals("the other lists leave them out", emptyList<ReviewRow>(), ReviewPresenter.build(ReviewFakeData.accounts, FakeData.TODAY))
    }

    @Test fun aLongerEndingIsOfferedAsTheAccountItCanOnlyBe() {
        val entry = ReviewFakeData.accounts.first().let { it.copy(item = it.item.copy(account = UnprovenAccount("nwb", "667314"))) }
        val q = questions(listOf(entry), listOf(account("nwb", "7314"))).single()
        assertEquals("Northwind bank account ending 667314", q.title)
        assertEquals("Yes, it's my Northwind bank account ending 7314", q.yes)
        assertFalse("its ending has grown", q.canUndoYes)
        assertEquals("We'll add this message to it. You can't undo this.", q.yesMeans)
        assertTrue(questions(listOf(entry), listOf(account("nwb", "7314", archived = true))).single().yesMeans.contains("hidden"))
        // Two accounts it could be, or one at another bank: an account of its own.
        assertNull(questions(listOf(entry), listOf(account("nwb", "7314"), account("nwb", "557314"))).single().existing)
        assertNull(questions(listOf(entry), listOf(account("meridian", "7314"))).single().existing)
    }

    @Test fun aNoCanBeUndoneAndAskedAgain() = runTest(dispatcher) {
        val source = FakeUiSource(review = ReviewFakeData.accounts)
        val vm = ReviewViewModel(env(source))
        collect(vm.state)
        vm.ask(vm.state.value.questions.first())
        vm.answer(vm.state.value.asking!!, mine = false)
        assertNull(vm.state.value.asking)
        assertEquals(emptySet<UnprovenAccount>(), vm.state.value.answering)
        assertEquals("Got it. We won't ask about this account again." to nwb7314, vm.state.value.message to vm.state.value.undo)
        assertEquals(listOf("Bank account ending 2207"), vm.state.value.questions.map { it.title })
        assertEquals(listOf("Northwind bank account ending 7314"), vm.state.value.notMine.map { it.title })
        vm.messageShown()
        assertNull(vm.state.value.undo)
        vm.takeBack(nwb7314)
        assertEquals(2, vm.state.value.questions.size)
        assertEquals(emptyList<NotMyAccount>(), vm.state.value.notMine)
        assertEquals(listOf("account nwb 7314 false", "account nwb 7314 null"), source.actions)
    }

    @Test fun aYesSaysWhatItAddedAndCanBeUndone() = runTest(dispatcher) {
        val source = FakeUiSource(review = ReviewFakeData.accounts)
        val vm = ReviewViewModel(env(source))
        collect(vm.state)
        vm.answer(vm.state.value.questions[0], mine = true)
        assertEquals("Added your Northwind bank account ending 7314.", vm.state.value.message)
        assertEquals(nwb7314, vm.state.value.undo)
        vm.answer(vm.state.value.questions.single(), mine = true)
        assertEquals("Added your bank account ending 2207.", vm.state.value.message)
        assertTrue(vm.state.value.caughtUp)
    }

    @Test fun anAnswerThatWasNotSavedSaysSo() = runTest(dispatcher) {
        val source = FakeUiSource(review = ReviewFakeData.accounts).apply { writeError = IllegalStateException("disk") }
        val vm = ReviewViewModel(env(source))
        collect(vm.state)
        vm.answer(vm.state.value.questions[0], mine = true)
        assertTrue(vm.state.value.messageFailed)
        assertNull(vm.state.value.undo)
        assertEquals(2, vm.state.value.questions.size)
        assertEquals(emptySet<UnprovenAccount>(), vm.state.value.answering)
    }

    @Test fun skippingAQuestionSkipsItsMessages() = runTest(dispatcher) {
        val source = FakeUiSource(review = ReviewFakeData.accounts)
        val vm = ReviewViewModel(env(source))
        collect(vm.state)
        vm.skip(vm.state.value.questions[0])
        assertEquals(listOf("dismiss a1", "dismiss a2", "dismiss a3"), source.actions)
        assertEquals("Skipped. These messages won't be counted.", vm.state.value.message)
        assertEquals(1, vm.state.value.questions.size)
    }

    @Test fun anAccountProvenSinceIsNotListedAsSomebodyElses() {
        assertEquals(emptyList<NotMyAccount>(), ReviewPresenter.notMine(listOf(nwb7314), listOf(account("nwb", "667314")), names))
        assertEquals(1, ReviewPresenter.notMine(listOf(nwb7314), listOf(account("meridian", "7314")), names).size)
    }
}
