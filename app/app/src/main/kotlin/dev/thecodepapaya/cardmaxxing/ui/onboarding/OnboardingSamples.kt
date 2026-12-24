package dev.thecodepapaya.cardmaxxing.ui.onboarding

import dev.thecodepapaya.cardmaxxing.core.model.InstrumentId
import dev.thecodepapaya.cardmaxxing.ui.source.BackfillProgress
import dev.thecodepapaya.cardmaxxing.ui.source.SetupProgress

/**
 * Realistic onboarding states for previews and screenshot tests, one per thing the screen can show. Counts are
 * plausible for a phone with a couple of years of bank SMS; nothing here is real data.
 */
object OnboardingSamples {
    private fun p(catalog: Boolean, templates: Boolean, backfill: BackfillProgress) = SetupProgress(catalog, templates, backfill)

    // Ids whose card faces differ in colour, as three banks' cards usually do.
    private val aurora = FoundCard(InstrumentId("sample-1"), "4401", "Northwind credit card")
    private val harbor = FoundCard(InstrumentId("sample-2"), "7720", "Lakeside credit card")
    private val compass = FoundCard(InstrumentId("sample-3"), "5566", "Meridian debit card")

    /** Reading has only reached an earlier month: its figure is not shown. */
    val foundEarlier = Found(FoundSpend("₹31,480", "Spent in August 2026", thisMonth = false), cards = listOf(aurora), accounts = 0)

    /** Part of the way through this month, two cards so far. */
    val foundSoFar = Found(FoundSpend("₹31,480", "Spent this month", thisMonth = true), cards = listOf(aurora, harbor), accounts = 1)

    /** Everything found. */
    val foundAll = Found(FoundSpend("₹42,310", "Spent this month", thisMonth = true), cards = listOf(aurora, harbor, compass), accounts = 2)

    /** First open: nothing asked yet. */
    val intro = OnboardingPresenter.build(PermissionStatus.UNKNOWN, p(false, false, BackfillProgress.NotStarted))

    /** The user said no once; Android can still ask again. */
    val denied = OnboardingPresenter.build(PermissionStatus.NOT_GRANTED, p(true, false, BackfillProgress.NotStarted))

    /** Android will not ask again. */
    val blocked = OnboardingPresenter.build(PermissionStatus.PERMANENTLY_DENIED, p(true, true, BackfillProgress.NotStarted))

    /** Granted, setup progress not in yet: skeletons. */
    val loading = OnboardingPresenter.build(PermissionStatus.GRANTED, null)

    /** Granted, nothing found yet. */
    val waiting = OnboardingPresenter.build(PermissionStatus.GRANTED, p(true, true, BackfillProgress.NotStarted))

    /** Just started: the messages are not counted yet. */
    val counting = OnboardingPresenter.build(PermissionStatus.GRANTED, p(true, true, BackfillProgress.Running(0, null)))

    /** [counting] a moment later. */
    val countedEarly = OnboardingPresenter.build(PermissionStatus.GRANTED, p(true, true, BackfillProgress.Running(960, 3_960)))

    /** Older messages being read: a card is in, this month is not. */
    val runningEarly = OnboardingPresenter.build(
        PermissionStatus.GRANTED, p(true, true, BackfillProgress.Running(412, 3_960)), found = foundEarlier,
    )

    /** Spending and cards turning up. */
    val running = OnboardingPresenter.build(
        PermissionStatus.GRANTED, p(true, true, BackfillProgress.Running(1_284, 3_960)), found = foundSoFar,
    )

    /** Nearly everything read, with counts at their widest. */
    val runningLate = OnboardingPresenter.build(
        PermissionStatus.GRANTED, p(true, true, BackfillProgress.Running(1_23_480, 1_24_960)), found = foundAll,
    )

    /** No connection: reading the messages starts all the same; only the cards' benefits wait. */
    val offline = OnboardingPresenter.build(
        PermissionStatus.GRANTED, p(false, false, BackfillProgress.Running(0, null)), syncError = "The last sync failed",
    )

    // Cards of banks the list of cards does not have, named as the rest of the app names them: by what the user
    // typed, or by kind alone until they say which bank it is.
    private val fromMessages = FoundCard(InstrumentId("sample-4"), "4321", "Credit card")
    private val typedBank = FoundCard(InstrumentId("sample-5"), "5566", "Tidewater Harbour Debit")

    /** Everything read on a phone that never got the list of cards: spending and cards are all there. */
    val doneWithoutList = OnboardingPresenter.build(
        PermissionStatus.GRANTED, p(false, false, BackfillProgress.Done(3_960, 1_402, 0)), syncError = "The last sync failed",
        found = Found(FoundSpend("₹42,310", "Spent this month", thisMonth = true), cards = listOf(fromMessages, typedBank), accounts = 1),
    )

    /** The list of cards is in and has none of the user's banks: the page is the same as for anyone else. */
    val doneUnlistedBanks = OnboardingPresenter.build(
        PermissionStatus.GRANTED, p(true, true, BackfillProgress.Done(3_960, 1_402, 0)),
        found = Found(FoundSpend("₹42,310", "Spent this month", thisMonth = true), cards = listOf(fromMessages, typedBank), accounts = 1),
    )

    /** Everything finished: the [running] import, completed. */
    val done = OnboardingPresenter.build(
        PermissionStatus.GRANTED, p(true, true, BackfillProgress.Done(3_960, 1_402, 4)), found = foundAll,
    )

    /** Finished, but past messages had no spending. */
    val empty = OnboardingPresenter.build(PermissionStatus.GRANTED, p(true, true, BackfillProgress.Done(86, 0, 0)))

    /** Reading stopped part of the way. */
    val failed = OnboardingPresenter.build(
        PermissionStatus.GRANTED, p(true, true, BackfillProgress.Failed("stopped")), found = foundSoFar,
    )

    /** The app's data could not be read. */
    val loadFailed = OnboardingPresenter.build(PermissionStatus.GRANTED, null, loadFailed = true)

    /** Receive-only: new SMS work, history needs inbox access. */
    val receiveOnly = OnboardingPresenter.build(PermissionStatus.RECEIVE_ONLY, p(true, true, BackfillProgress.NotStarted))

    val all: List<Pair<String, OnboardingUiState>> = listOf(
        "intro" to intro, "denied" to denied, "blocked" to blocked, "loading" to loading, "waiting" to waiting, "running_early" to runningEarly, "running" to running,
        "counting" to counting, "running_late" to runningLate,
        "offline" to offline, "done_without_list" to doneWithoutList, "done_unlisted_banks" to doneUnlistedBanks, "done" to done, "empty" to empty, "failed" to failed, "load_failed" to loadFailed, "receive_only" to receiveOnly,
    )
}
