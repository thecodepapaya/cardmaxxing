package dev.thecodepapaya.cardmaxxing.ui.onboarding

import dev.thecodepapaya.cardmaxxing.ui.source.BackfillProgress
import dev.thecodepapaya.cardmaxxing.ui.source.SetupProgress
import dev.thecodepapaya.cardmaxxing.core.ports.LlmAvailability

/**
 * Realistic onboarding states for previews and screenshot tests, one per thing the screen can show. Counts are
 * plausible for a phone with a couple of years of bank SMS; nothing here is real data.
 */
object OnboardingSamples {
    private fun p(catalog: Boolean, templates: Boolean, backfill: BackfillProgress) = SetupProgress(catalog, templates, backfill)

    /** First open: nothing asked yet. */
    val intro = OnboardingPresenter.build(PermissionStatus.UNKNOWN, p(false, false, BackfillProgress.NotStarted))

    /** The user said no once; Android can still ask again. */
    val denied = OnboardingPresenter.build(PermissionStatus.NOT_GRANTED, p(true, false, BackfillProgress.NotStarted))

    /** Android will not ask again. */
    val blocked = OnboardingPresenter.build(PermissionStatus.PERMANENTLY_DENIED, p(true, true, BackfillProgress.NotStarted))

    /** Granted, setup progress and LLM check not in yet: skeletons. */
    val loading = OnboardingPresenter.build(PermissionStatus.GRANTED, null, null)

    /** Granted; the inbox import waits for its battery constraint. */
    val waiting = OnboardingPresenter.build(
        PermissionStatus.GRANTED, p(true, true, BackfillProgress.NotStarted), LlmAvailability.AVAILABLE,
    )

    /** Catalog not downloaded yet, formats in, inbox import counting with a known total (the same inbox as [done]). */
    val running = OnboardingPresenter.build(
        PermissionStatus.GRANTED, p(false, true, BackfillProgress.Running(1_284, 3_960)), LlmAvailability.DOWNLOADABLE,
    )

    /** Offline: downloads failed, inbox import running without a known total. */
    val offline = OnboardingPresenter.build(
        PermissionStatus.GRANTED, p(false, false, BackfillProgress.Running(412, null)), LlmAvailability.UNAVAILABLE,
        syncError = "No internet connection",
    )

    /** Everything finished: the [running] import, completed. */
    val done = OnboardingPresenter.build(
        PermissionStatus.GRANTED, p(true, true, BackfillProgress.Done(3_960, 1_318, 4)), LlmAvailability.AVAILABLE,
    )

    /** Finished, but the inbox had no bank transactions. */
    val empty = OnboardingPresenter.build(
        PermissionStatus.GRANTED, p(true, true, BackfillProgress.Done(86, 0, 0)), LlmAvailability.UNAVAILABLE,
    )

    /** Inbox import failed. */
    val failed = OnboardingPresenter.build(
        PermissionStatus.GRANTED, p(true, true, BackfillProgress.Failed("The inbox could not be read")), LlmAvailability.AVAILABLE,
    )

    /** Receive-only: new SMS work, history needs inbox access. */
    val receiveOnly = OnboardingPresenter.build(
        PermissionStatus.RECEIVE_ONLY, p(true, true, BackfillProgress.NotStarted), LlmAvailability.UNAVAILABLE,
    )

    val all: List<Pair<String, OnboardingUiState>> = listOf(
        "intro" to intro, "denied" to denied, "blocked" to blocked, "loading" to loading, "waiting" to waiting, "running" to running,
        "offline" to offline, "done" to done, "empty" to empty, "failed" to failed, "receive_only" to receiveOnly,
    )
}
