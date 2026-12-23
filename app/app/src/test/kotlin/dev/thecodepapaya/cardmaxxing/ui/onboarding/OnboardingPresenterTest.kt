package dev.thecodepapaya.cardmaxxing.ui.onboarding

import dev.thecodepapaya.cardmaxxing.ui.design.Tone
import dev.thecodepapaya.cardmaxxing.ui.source.BackfillProgress
import dev.thecodepapaya.cardmaxxing.ui.source.SetupProgress
import dev.thecodepapaya.cardmaxxing.core.ports.LlmAvailability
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
        llm: LlmAvailability? = LlmAvailability.AVAILABLE,
        syncError: String? = null,
    ) = OnboardingPresenter.build(permission, SetupProgress(catalog, templates, backfill), llm, syncError)

    @Test fun introAsksForSmsAndAllowsContinuingWithout() {
        val s = build(PermissionStatus.UNKNOWN)
        assertEquals(OnboardingPhase.Intro, s.phase)
        assertEquals(OnboardingAction.RequestPermission, s.primary.action)
        assertTrue(s.primaryEmphasis)
        assertEquals(OnboardingAction.Finish, s.secondary?.action)
        assertNull(s.notice)
    }

    @Test fun refusalShowsAWarningAndBlockedPointsToSettings() {
        val denied = build(PermissionStatus.NOT_GRANTED)
        assertEquals(Tone.Warning, denied.notice?.tone)
        assertEquals(OnboardingAction.RequestPermission, denied.primary.action)
        // Android may have stopped asking without saying so: the banner offers settings as the way out.
        assertEquals(OnboardingAction.OpenSettings, denied.notice?.action?.action)
        val blocked = build(PermissionStatus.PERMANENTLY_DENIED)
        assertEquals(Tone.Warning, blocked.notice?.tone)
        assertEquals(OnboardingAction.OpenSettings, blocked.primary.action)
        assertEquals("Open settings", blocked.primary.label)
        // The primary button already opens settings; a second banner action would only repeat it.
        assertNull(blocked.notice?.action)
    }

    @Test fun grantedMovesToSetupAndRunningUsesIndianGrouping() {
        val s = build(PermissionStatus.GRANTED, catalog = false, backfill = BackfillProgress.Running(123_456, 2_34_567))
        assertEquals(OnboardingPhase.Setup, s.phase)
        assertEquals(InboxKind.Running, s.inbox.kind)
        assertEquals("1,23,456", s.inbox.count)
        assertEquals("of 2,34,567 messages read", s.inbox.countLabel)
        assertEquals(123_456f / 234_567f, s.inbox.fraction!!, 1e-4f)
        assertEquals(StepState.RUNNING, s.setupRows.first { it.key == "catalog" }.state)
        assertFalse(s.canFinish)
        assertFalse(s.primaryEmphasis)
        assertEquals(OnboardingAction.Finish, s.primary.action)
    }

    @Test fun runningWithoutTotalHasNoBar() {
        val s = build(PermissionStatus.GRANTED, backfill = BackfillProgress.Running(1, null))
        assertNull(s.inbox.fraction)
        assertEquals("message read so far", s.inbox.countLabel)
    }

    @Test fun progressNotKnownYetIsLoading() {
        val s = OnboardingPresenter.build(PermissionStatus.GRANTED, null, null)
        assertEquals(InboxKind.Loading, s.inbox.kind)
        assertTrue(s.setupRows.isEmpty())
        assertNull(s.llmRow)
    }

    @Test fun doneCountsTransactionsWithoutADeadEndReviewMention() {
        val s = build(PermissionStatus.GRANTED, backfill = BackfillProgress.Done(12_406, 1_318, 4))
        assertTrue(s.canFinish)
        assertTrue(s.primaryEmphasis)
        assertEquals("You're all set", s.title)
        assertEquals(InboxKind.Done, s.inbox.kind)
        assertEquals("1,318", s.inbox.count)
        assertEquals("transactions found", s.inbox.countLabel)
        assertEquals("From 12,406 messages read.", s.inbox.body)
        assertNull(s.inbox.action)
    }

    @Test fun doneWithNothingFoundIsAnEmptyState() {
        val s = build(PermissionStatus.GRANTED, backfill = BackfillProgress.Done(86, 0, 0))
        assertEquals(InboxKind.Empty, s.inbox.kind)
        assertNull(s.inbox.count)
        assertNotNull(s.inbox.title)
    }

    @Test fun failedImportOffersRetry() {
        val s = build(PermissionStatus.GRANTED, backfill = BackfillProgress.Failed("The inbox could not be read"))
        assertEquals(InboxKind.Failed, s.inbox.kind)
        assertEquals(OnboardingAction.Retry, s.inbox.action?.action)
        assertEquals(Tone.Negative, s.inbox.statusTone)
        assertTrue(s.canFinish)
        assertEquals("Almost set", s.title)
    }

    @Test fun syncErrorFailsOnlyMissingDownloadsAndShowsRetryBanner() {
        val s = build(PermissionStatus.GRANTED, catalog = false, templates = true, backfill = BackfillProgress.Running(3, null), syncError = "offline")
        assertEquals(StepState.FAILED, s.steps[0].state)
        assertEquals(StepState.DONE, s.steps[1].state)
        assertEquals(OnboardingAction.Retry, s.notice?.action?.action)
        assertEquals(Tone.Negative, s.notice?.tone)
        assertFalse(s.canFinish)
        // An error with everything installed changes nothing.
        assertNull(build(PermissionStatus.GRANTED, syncError = "offline").notice)
    }

    @Test fun receiveOnlySkipsHistoryAndOffersInboxAccess() {
        val s = build(PermissionStatus.RECEIVE_ONLY)
        assertEquals(OnboardingPhase.Setup, s.phase)
        assertEquals(InboxKind.Skipped, s.inbox.kind)
        assertEquals(OnboardingAction.RequestPermission, s.inbox.action?.action)
        assertEquals(StepState.SKIPPED, s.steps[2].state)
        assertTrue(s.canFinish)
    }

    @Test fun llmRowFollowsAvailability() {
        assertNull(build(PermissionStatus.GRANTED, llm = null).llmRow)
        assertEquals(StepState.DONE, build(PermissionStatus.GRANTED, llm = LlmAvailability.AVAILABLE).llmRow?.state)
        assertEquals(StepState.RUNNING, build(PermissionStatus.GRANTED, llm = LlmAvailability.DOWNLOADABLE).llmRow?.state)
        val none = build(PermissionStatus.GRANTED, llm = LlmAvailability.UNAVAILABLE).llmRow!!
        assertEquals(StepState.SKIPPED, none.state)
        assertTrue(none.body.contains("Review"))
    }

    @Test fun privacyPromiseCoversScrubbingAndNoAccount() {
        val text = OnboardingPresenter.privacyPoints.joinToString(" ") { it.title + " " + it.body }
        assertTrue(text.contains("scrubbed"))
        assertTrue(text.contains("before it goes"))
        assertTrue(text.contains("never receives your transactions"))
        assertEquals(OnboardingPresenter.privacyPoints.size, OnboardingPresenter.privacyPoints.map { it.key }.toSet().size)
    }

    @Test fun exampleMarksTheReadPartsInOrder() {
        val e = OnboardingPresenter.example
        assertEquals(listOf("INR 1,249.00", "XX4821", "NORTHWIND CAFE", "21-Dec-26"), e.marks.map { e.sms.substring(it) })
    }

    @Test fun runningWithATotalShowsAPercentage() {
        val s = OnboardingPresenter.build(PermissionStatus.GRANTED, SetupProgress(true, true, BackfillProgress.Running(1_284, 3_960)))
        assertEquals("32%", s.inbox.percent)
        assertNull(OnboardingPresenter.build(PermissionStatus.GRANTED, SetupProgress(true, true, BackfillProgress.Running(10, null))).inbox.percent)
    }

    @Test fun exampleUsesTheAppWideLastFourFormat() {
        assertTrue(OnboardingPresenter.example.detail.contains("x4821"))
        assertTrue(OnboardingPresenter.example.sms.contains("4821"))
    }

    @Test fun runningAndDoneSamplesDescribeTheSameInbox() {
        val total = OnboardingSamples.running.inbox.countLabel!!.removePrefix("of ").removeSuffix(" messages read")
        assertEquals("From $total messages read.", OnboardingSamples.done.inbox.body)
    }

    @Test fun samplesCoverEveryInboxKindAndPhase() {
        val kinds = OnboardingSamples.all.map { it.second.inbox.kind }.toSet()
        assertTrue(kinds.containsAll(InboxKind.entries.toSet()))
        assertEquals(OnboardingPhase.entries.toSet(), OnboardingSamples.all.map { it.second.phase }.toSet())
    }
}
