package dev.thecodepapaya.cardmaxxing.ui.onboarding

import dev.thecodepapaya.cardmaxxing.ui.preview.FakeData
import dev.thecodepapaya.cardmaxxing.ui.preview.FakeUiSource
import dev.thecodepapaya.cardmaxxing.ui.source.BackfillProgress
import dev.thecodepapaya.cardmaxxing.ui.source.SetupProgress
import dev.thecodepapaya.cardmaxxing.ui.source.UiEnv
import dev.thecodepapaya.cardmaxxing.ui.source.UiSource
import dev.thecodepapaya.cardmaxxing.core.model.Event
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.time.Clock
import java.time.ZoneOffset

@OptIn(ExperimentalCoroutinesApi::class)
class OnboardingViewModelTest {
    private val dispatcher = UnconfinedTestDispatcher()
    private lateinit var source: FakeUiSource
    private lateinit var env: UiEnv

    @Before fun setUp() {
        Dispatchers.setMain(dispatcher)
        source = FakeUiSource()
        env = UiEnv(source, Clock.fixed(FakeData.NOW, ZoneOffset.UTC))
    }

    @After fun tearDown() = Dispatchers.resetMain()

    @Test fun setupShowsTheCardsAndSpendingFoundSoFar() = runTest(dispatcher) {
        val vm = OnboardingViewModel(env)
        backgroundScope.launch(dispatcher) { vm.state.collect {} }
        vm.onPermission(PermissionStatus.GRANTED)
        assertEquals(OnboardingPhase.Setup, vm.state.value.phase)
        assertEquals(InboxKind.Running, vm.state.value.inbox.kind)
        assertEquals("Spent this month", vm.state.value.inbox.label)
        assertEquals(FakeData.instruments.filter { it.isCard }.map { it.id }.toSet(), vm.state.value.cards.map { it.id }.toSet())
        source.events.value = emptyList()
        assertEquals(InboxKind.Waiting, vm.state.value.inbox.kind)
    }

    @Test fun syncErrorShowsOnlyWhileNotRunningAndRetryResyncs() = runTest(dispatcher) {
        val vm = OnboardingViewModel(env)
        backgroundScope.launch(dispatcher) { vm.state.collect {} }
        vm.onPermission(PermissionStatus.GRANTED)
        source.setupProgress.value = SetupProgress(false, true, BackfillProgress.Running(5, null))
        source.syncStatus.update { it.copy(lastError = "offline", running = true) }
        assertEquals(null, vm.state.value.notice)
        source.syncStatus.update { it.copy(running = false) }
        assertEquals(OnboardingAction.Retry, vm.state.value.notice?.action?.action)
        vm.retry()
        assertEquals(1, source.actions.count { it == "sync" })
        assertEquals(1, source.actions.count { it == "backfill" })
    }

    @Test fun retryRestartsAFailedBackfillOnlyWithPermission() = runTest(dispatcher) {
        val vm = OnboardingViewModel(env)
        backgroundScope.launch(dispatcher) { vm.state.collect {} }
        source.setupProgress.value = SetupProgress(true, true, BackfillProgress.Failed("boom"))
        vm.onPermission(PermissionStatus.RECEIVE_ONLY)
        vm.retry()
        assertFalse(source.actions.contains("backfill"))
        vm.onPermission(PermissionStatus.GRANTED)
        vm.retry()
        assertEquals(2, source.actions.count { it == "backfill" })
        assertTrue(source.actions.none { it == "sync" })
    }

    @Test fun aFailedReadShowsTryAgainOnSetupAndRetryRecovers() = runTest(dispatcher) {
        var failing = true
        val flaky = object : UiSource by source {
            override val events: Flow<List<Event>> = flow {
                if (failing) throw IOException("database unavailable")
                emitAll(source.events)
            }
        }
        val vm = OnboardingViewModel(UiEnv(flaky, env.clock))
        backgroundScope.launch(dispatcher) { vm.state.collect {} }
        assertEquals("the intro needs no data", OnboardingPhase.Intro, vm.state.value.phase)

        vm.onPermission(PermissionStatus.GRANTED)
        assertEquals(OnboardingPhase.Setup, vm.state.value.phase)
        assertEquals(InboxKind.Failed, vm.state.value.inbox.kind)
        assertEquals(OnboardingAction.Retry, vm.state.value.inbox.action?.action)
        assertEquals(OnboardingAction.Finish, vm.state.value.primary.action)

        failing = false
        vm.retry()
        assertFalse(vm.state.value.loadFailed)
        assertEquals(InboxKind.Running, vm.state.value.inbox.kind)
        assertTrue("only the read is repeated", source.actions.none { it == "sync" })
    }

    @Test fun finishingTwiceLeavesOnboardingOnce() = runTest(dispatcher) {
        val vm = OnboardingViewModel(env)
        var done = 0
        vm.finish { done++ }
        vm.finish { done++ }
        assertEquals(1, done)
        assertEquals(1, source.actions.count { it == "onboarded" })
    }
}
