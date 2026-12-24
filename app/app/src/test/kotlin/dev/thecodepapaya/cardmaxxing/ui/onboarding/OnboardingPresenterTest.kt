package dev.thecodepapaya.cardmaxxing.ui.onboarding

import dev.thecodepapaya.cardmaxxing.ui.design.ReadingUi
import dev.thecodepapaya.cardmaxxing.ui.design.Tone
import dev.thecodepapaya.cardmaxxing.ui.source.BackfillProgress
import dev.thecodepapaya.cardmaxxing.ui.source.SetupProgress
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentId
import dev.thecodepapaya.cardmaxxing.ui.common.Ledger
import dev.thecodepapaya.cardmaxxing.ui.format.Format
import dev.thecodepapaya.cardmaxxing.ui.preview.FakeData
import dev.thecodepapaya.cardmaxxing.ui.preview.FakeUiSource
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OnboardingPresenterTest {

    private fun build(
        permission: PermissionStatus,
        catalog: Boolean = true,
        templates: Boolean = true,
        backfill: BackfillProgress = BackfillProgress.NotStarted,
        syncError: String? = null,
        found: Found = Found(),
    ) = OnboardingPresenter.build(permission, SetupProgress(catalog, templates, backfill), syncError, found)

    private fun card(n: Int) = FoundCard(InstrumentId("c$n"), "000$n", "Card $n")
    private val thisMonth = FoundSpend("₹42,310", "Spent this month", thisMonth = true)
    private val earlier = FoundSpend("₹31,480", "Spent in August 2026", thisMonth = false)

    @Test fun introAsksForSmsAndAllowsContinuingWithout() {
        val s = build(PermissionStatus.UNKNOWN)
        assertEquals(OnboardingPhase.Intro, s.phase)
        assertEquals(OnboardingAction.RequestPermission, s.primary.action)
        assertTrue(s.primaryEmphasis)
        assertEquals(OnboardingAction.WithoutSms, s.secondary?.action)
        assertNull(s.notice)
    }

    @Test fun refusalShowsAWarningAndBlockedPointsToSettings() {
        val denied = build(PermissionStatus.NOT_GRANTED)
        assertEquals(Tone.Warning, denied.notice?.tone)
        assertEquals(OnboardingAction.RequestPermission, denied.primary.action)
        // One thing to do: the button asks again. If Android has stopped asking, that tap leads to the state below.
        assertNull(denied.notice?.action)
        val blocked = build(PermissionStatus.PERMANENTLY_DENIED)
        assertEquals(Tone.Warning, blocked.notice?.tone)
        assertEquals(OnboardingAction.OpenSettings, blocked.primary.action)
        assertEquals("Open settings", blocked.primary.label)
        // The primary button already opens settings; a second banner action would only repeat it.
        assertNull(blocked.notice?.action)
    }

    @Test fun setupShowsTheUsersMoneyNotMessageCounts() {
        val s = build(
            PermissionStatus.GRANTED, backfill = BackfillProgress.Running(1_284, 3_960),
            found = Found(thisMonth, cards = listOf(card(1), card(2)), accounts = 1),
        )
        assertEquals(OnboardingPhase.Setup, s.phase)
        assertEquals("Finding your spending", s.title)
        assertEquals(InboxKind.Running, s.inbox.kind)
        assertEquals("₹42,310", s.inbox.amount)
        assertEquals("Spent this month", s.inbox.label)
        assertEquals("so far", s.inbox.caption)
        assertEquals("From 2 cards and 1 bank account", s.inbox.body)
        assertEquals(2, s.cards.size)
        assertNull(s.moreCards)
        assertFalse(s.canFinish)
        // The user may go on at any point; it is just not urged yet.
        assertFalse(s.primaryEmphasis)
        assertEquals(ActionUi("Start now", OnboardingAction.Finish), s.primary)
    }

    @Test fun anEarlierMonthIsNotShownWhileReadingButIsOnceDone() {
        val found = Found(earlier, cards = listOf(card(1)))
        val s = build(PermissionStatus.GRANTED, backfill = BackfillProgress.Running(400, null), found = found)
        assertEquals(InboxKind.Waiting, s.inbox.kind)
        assertNull(s.inbox.amount)
        assertTrue(s.inbox.busy)
        assertTrue(s.inbox.body!!.startsWith("Reading your bank messages"))
        assertEquals(1, s.cards.size)
        val done = build(PermissionStatus.GRANTED, backfill = BackfillProgress.Done(400, 90, 0), found = found)
        assertEquals("₹31,480" to "Spent in August 2026", done.inbox.amount to done.inbox.label)
    }

    @Test fun thisMonthIsMarkedUnfinishedWhileReading() {
        val s = build(PermissionStatus.GRANTED, backfill = BackfillProgress.Running(1, null), found = Found(thisMonth))
        assertEquals("so far", s.inbox.caption)
        assertNull(s.inbox.body)
    }

    @Test fun nothingFoundYetIsAWaitNotAZero() {
        for (b in listOf(BackfillProgress.NotStarted, BackfillProgress.Running(0, null), BackfillProgress.Running(400, null))) {
            val s = build(PermissionStatus.GRANTED, backfill = b)
            assertEquals(InboxKind.Waiting, s.inbox.kind)
            assertNull(s.inbox.amount)
            assertTrue(s.inbox.busy)
        }
        // Reading no longer waits for the battery (D99), so it is never given as the reason.
        assertFalse(build(PermissionStatus.GRANTED).inbox.body!!.contains("battery"))
        assertFalse(build(PermissionStatus.GRANTED, backfill = BackfillProgress.Running(400, null)).inbox.body!!.contains("battery"))
        // Reading needs no list of cards and no connection, so neither is given as what it waits for.
        for (b in listOf(BackfillProgress.NotStarted, BackfillProgress.Running(0, null))) {
            for (err in listOf(null, "offline")) {
                val s = build(PermissionStatus.GRANTED, catalog = false, templates = false, backfill = b, syncError = err)
                assertEquals(build(PermissionStatus.GRANTED, backfill = b).inbox, s.inbox)
                assertFalse(s.inbox.body!!, Regex("online|connect|internet", RegexOption.IGNORE_CASE).containsMatchIn(s.inbox.body!!))
            }
        }
    }

    @Test fun howFarReadingIsShowsWithAndWithoutAFigure() {
        for (found in listOf(Found(), Found(thisMonth))) {
            val s = build(PermissionStatus.GRANTED, backfill = BackfillProgress.Running(1_240, 3_800), found = found)
            assertEquals(ReadingUi(0.32f, "Read 1,240 of 3,800 messages"), s.inbox.reading)
            // Only a moving bar until the messages are counted.
            assertNull(build(PermissionStatus.GRANTED, backfill = BackfillProgress.Running(0, null), found = found).inbox.reading)
        }
        assertNull(build(PermissionStatus.GRANTED, backfill = BackfillProgress.Done(3_800, 90, 0), found = Found(thisMonth)).inbox.reading)
    }

    @Test fun theWordsDoNotChangeWhenTheCountArrives() {
        fun body(b: BackfillProgress) = build(PermissionStatus.GRANTED, backfill = b).inbox.body
        assertEquals(body(BackfillProgress.Running(960, 3_960)), body(BackfillProgress.Running(0, null)))
    }

    @Test fun progressNotKnownYetIsLoading() {
        assertEquals(InboxKind.Loading, OnboardingPresenter.build(PermissionStatus.GRANTED, null).inbox.kind)
    }

    @Test fun doneLeadsToTheSpending() {
        val s = build(PermissionStatus.GRANTED, backfill = BackfillProgress.Done(12_406, 1_402, 4), found = Found(thisMonth))
        assertTrue(s.canFinish)
        assertTrue(s.primaryEmphasis)
        assertEquals("You're all set", s.title)
        assertEquals(InboxKind.Done, s.inbox.kind)
        assertEquals("₹42,310", s.inbox.amount)
        assertNull(s.inbox.caption)
        assertEquals("See my spending", s.primary.label)
        assertNull(s.inbox.action)
    }

    @Test fun messagesGivenUpAreNamedWhenDone() {
        fun subtitle(missed: Int) = build(PermissionStatus.GRANTED, backfill = BackfillProgress.Done(400, 90, 0, missed), found = Found(thisMonth)).subtitle
        assertEquals("We couldn't read 2 past messages, so some spending may be missing.", subtitle(2))
        assertEquals("We couldn't read 1 past message, so some spending may be missing.", subtitle(1))
        assertFalse(subtitle(0).contains("missing"))
    }

    @Test fun doneWithNothingFoundIsAnEmptyState() {
        val s = build(PermissionStatus.GRANTED, backfill = BackfillProgress.Done(86, 0, 0))
        assertEquals(InboxKind.Empty, s.inbox.kind)
        assertNull(s.inbox.amount)
        assertNotNull(s.inbox.title)
        assertEquals("Open the app", s.primary.label)
    }

    @Test fun failedImportOffersRetryWithoutTheInternalMessage() {
        val s = build(PermissionStatus.GRANTED, backfill = BackfillProgress.Failed("internal reason"))
        assertEquals(InboxKind.Failed, s.inbox.kind)
        assertEquals(OnboardingAction.Retry, s.inbox.action?.action)
        assertFalse(s.inbox.body!!.contains("internal reason"))
        assertTrue(s.canFinish)
        assertEquals("Almost there", s.title)
    }

    @Test fun syncErrorFailsOnlyMissingDownloadsAndShowsRetryBanner() {
        val s = build(PermissionStatus.GRANTED, catalog = false, templates = true, backfill = BackfillProgress.Running(0, null), syncError = "offline")
        assertEquals(StepState.FAILED, s.steps[0].state)
        assertEquals(StepState.DONE, s.steps[1].state)
        assertEquals(OnboardingAction.Retry, s.notice?.action?.action)
        // Nothing on the page waits for the connection, so it is a note, not an error, and reading goes on.
        assertEquals(Tone.Warning, s.notice?.tone)
        assertEquals("Can't connect right now", s.notice?.title)
        assertTrue(s.notice!!.body.startsWith("Connect to the internet to see your cards' benefits."))
        assertTrue(s.inbox.busy)
        assertFalse(s.canFinish)
        // An error with everything installed changes nothing.
        assertNull(build(PermissionStatus.GRANTED, syncError = "offline").notice)
    }

    @Test fun receiveOnlySkipsHistoryAndOffersIt() {
        val s = build(PermissionStatus.RECEIVE_ONLY)
        assertEquals(OnboardingPhase.Setup, s.phase)
        assertEquals(InboxKind.Skipped, s.inbox.kind)
        assertEquals(OnboardingAction.RequestPermission, s.inbox.action?.action)
        assertEquals(StepState.SKIPPED, s.steps[2].state)
        assertTrue(s.canFinish)
    }

    @Test fun longCardListsAreCutWithACount() {
        val s = build(PermissionStatus.GRANTED, backfill = BackfillProgress.Running(9, null), found = Found(thisMonth, cards = (1..6).map { card(it) }))
        assertEquals(OnboardingPresenter.MAX_CARDS, s.cards.size)
        assertEquals("and 2 more cards", s.moreCards)
    }

    @Test fun foundUsesTheSameMonthTotalAsTheRestOfTheApp() {
        val f = Found.of(FakeData.instruments, FakeData.events, FakeData.catalog, FakeData.TODAY)
        val total = Ledger.totals(FakeData.events, null, Ledger.month(FakeData.TODAY), FakeData.TODAY).net
        assertEquals(FoundSpend(Format.money(total), "Spent this month", thisMonth = true), f.spend)
        assertEquals(FakeData.instruments.count { it.isCard }, f.cards.size)
        assertEquals(FakeData.instruments.count { !it.isCard }, f.accounts)
        // Before this month's messages are read, the latest month found stands in, by name.
        val later = Found.of(emptyList(), FakeData.events, null, LocalDate.of(2027, 1, 10))
        assertEquals("Spent in December 2026", later.spend?.label)
        assertEquals(false, later.spend?.thisMonth)
        assertNull(Found.of(emptyList(), emptyList(), null, FakeData.TODAY).spend)
    }

    @Test fun hiddenCardsAreNotPartOfWhatWasFound() {
        val hidden = FakeData.instruments.map { if (it.id == FakeData.HARBOR) it.copy(archived = true) else it }
        val f = Found.of(hidden, FakeData.events, FakeData.catalog, FakeData.TODAY)
        assertEquals("₹5,398", f.spend?.amount)
        assertTrue(f.cards.none { it.id == FakeData.HARBOR })
        assertNull(Found.of(FakeData.instruments.map { it.copy(archived = true) }, FakeData.events, null, FakeData.TODAY).spend)
    }

    @Test fun sampleCardsHaveDifferentFaces() {
        val faces = OnboardingSamples.foundAll.cards.map { Math.floorMod(Format.cardSeries(it.id), 6) }
        assertEquals(faces.size, faces.toSet().size)
    }

    @Test fun privacyPromiseCoversConsentPreviewAndOtps() {
        val text = OnboardingPresenter.privacyPoints.joinToString(" ") { it.title + " " + it.body }.replace('\u00A0', ' ')
        assertTrue(text.contains("stay on this phone"))
        assertTrue(text.contains("OTPs"))
        assertTrue(text.contains("Nothing is shared unless you say so"))
        assertTrue(text.contains("with your personal details hidden"))
        assertTrue(text.contains("You check it first"))
        assertTrue(text.contains("Only bank messages are saved"))
        // Consent comes first, so large text never pushes it behind the buttons.
        assertEquals("consent", OnboardingPresenter.privacyPoints.first().key)
        assertEquals(OnboardingPresenter.privacyPoints.size, OnboardingPresenter.privacyPoints.map { it.key }.toSet().size)
    }

    @Test fun goingOnWithoutSmsSaysWhatWorksAndHowToTurnItOn() {
        val text = OnboardingPresenter.withoutPoints.joinToString(" ") { it.title + " " + it.body }
        assertTrue(text.contains("Cards tab"))
        assertTrue(text.contains("stay empty"))
        assertTrue(text.contains("Turn on SMS access from Home"))
        assertEquals(OnboardingAction.Finish, OnboardingPresenter.openApp.action)
    }

    /** The reader is a cardholder: how the app works inside never reaches the screen. */
    @Test fun noMachineryWordsOnAnyState() {
        val banned = Regex(
            "\\b(templates?|formats?|catalog|sync|scrub\\w*|pars\\w*|on-device|AI|LLM|model|backfill|import\\w*|encrypted|server|inbox|queue)\\b",
            RegexOption.IGNORE_CASE,
        )
        val fixed = with(OnboardingPresenter) {
            listOf(
                ASK_TITLE, ASK_SUBTITLE, PERMISSION_NOTE, EXAMPLE_CAPTION, FOOTER, CARDS_LABEL, WITHOUT_TITLE, WITHOUT_SUBTITLE,
                ALERTS_TITLE, ALERTS_BODY, ALERTS_ACTION, next.label, openApp.label,
            ) + (privacyPoints + withoutPoints).flatMap { listOf(it.title, it.body) }
        }
        val states = OnboardingSamples.all.flatMap { (_, s) ->
            listOf(
                s.title, s.subtitle, s.primary.label, s.secondary?.label, s.notice?.title, s.notice?.body, s.notice?.action?.label,
                s.inbox.label, s.inbox.caption, s.inbox.title, s.inbox.body, s.inbox.action?.label, s.moreCards,
            )
        }
        for (t in fixed + states.filterNotNull()) assertFalse(t, banned.containsMatchIn(t))
    }

    @Test fun exampleMarksTheReadPartsInOrder() {
        val e = OnboardingPresenter.example
        assertEquals(listOf("INR 1,249.00", "XX4821", "NORTHWIND CAFE", "21-Dec-26"), e.marks.map { e.sms.substring(it) })
    }

    @Test fun exampleUsesTheTightLastFourFormat() {
        assertTrue(OnboardingPresenter.example.detail.contains(Format.tightLast4("4821")))
        assertTrue(OnboardingPresenter.example.sms.contains("4821"))
    }

    @Test fun samplesCoverEveryInboxKindAndPhase() {
        val kinds = OnboardingSamples.all.map { it.second.inbox.kind }.toSet()
        assertTrue(kinds.containsAll(InboxKind.entries.toSet()))
        assertEquals(OnboardingPhase.entries.toSet(), OnboardingSamples.all.map { it.second.phase }.toSet())
    }

    // ----- Any bank, any card: no list of cards, or one without the user's banks -----------------------------------

    @Test fun withNoListOfCardsSetupStillFinishesOnceMessagesAreRead() {
        val found = OnboardingSamples.doneWithoutList
        assertTrue(found.canFinish)
        assertEquals("You're all set", found.title)
        assertEquals("See my spending", found.primary.label)
        assertTrue(found.primaryEmphasis)
        assertEquals(InboxKind.Done, found.inbox.kind)
        assertEquals("₹42,310", found.inbox.amount)
        // What is missing is said once, as what the user gets by connecting.
        assertEquals("Can't connect right now", found.notice?.title)
        assertEquals(OnboardingAction.Retry, found.notice?.action?.action)
        // While a download is still on its way the page waits for it.
        val downloading = build(PermissionStatus.GRANTED, catalog = false, templates = false, backfill = BackfillProgress.Done(10, 2, 0))
        assertFalse(downloading.canFinish)
        assertEquals("Finding your spending", downloading.title)
        assertNull(downloading.notice)
        // A failed read of the messages still never says it is done.
        val failed = build(PermissionStatus.GRANTED, catalog = false, backfill = BackfillProgress.Failed("x"), syncError = "offline")
        assertEquals("Almost there", failed.title)
    }

    @Test fun onlyTheMessageFormatsMissingDoesNotMentionBenefits() {
        val s = build(PermissionStatus.GRANTED, catalog = true, templates = false, backfill = BackfillProgress.Done(10, 2, 0), syncError = "offline")
        assertTrue(s.canFinish)
        assertFalse(s.notice!!.body.contains("benefits"))
    }

    @Test fun cardsOfBanksNobodyListedShowLikeAnyOther() {
        val listed = OnboardingSamples.done
        val unlistedBanks = OnboardingSamples.doneUnlistedBanks
        assertEquals(listed.title, unlistedBanks.title)
        assertEquals(listed.subtitle.isNotEmpty(), unlistedBanks.subtitle.isNotEmpty())
        assertNull(unlistedBanks.notice)
        assertEquals(2, unlistedBanks.cards.size)
        assertEquals("From 2 cards and 1 bank account", unlistedBanks.inbox.body)
    }

    @Test fun foundNamesCardsWithNoListAndNoKnownBankWithoutSayingUnknown() {
        val cards = listOf(FakeUiSource.cardFromMessages, FakeUiSource.typedBankCard, FakeUiSource.unlistedCard)
        for (catalog in listOf(null, FakeData.catalog, FakeData.catalog.copy(issuers = emptyList(), products = emptyList(), benefitRules = emptyList(), cardProgrammes = emptyList(), senders = emptyList()))) {
            val found = Found.of(cards, FakeData.events, catalog, FakeData.TODAY)
            assertEquals(3, found.cards.size)
            for (c in found.cards) {
                assertTrue(c.name, c.name.isNotBlank())
                assertFalse(c.name, Regex("unknown|unlisted|sender:|user:", RegexOption.IGNORE_CASE).containsMatchIn(c.name))
                // The glyph beside the name shows the digits.
                assertFalse(c.name, c.name.contains(c.last4))
            }
        }
    }

    @Test fun withoutSmsPromisesOnlyWhatAnyCardGets() {
        // A card can be added for any bank; benefits show only for cards on the list, so they are not promised outright.
        assertFalse(OnboardingPresenter.WITHOUT_SUBTITLE.contains("benefits"))
        assertTrue(OnboardingPresenter.withoutPoints.first().body.contains("the benefits we list"))
    }
}
