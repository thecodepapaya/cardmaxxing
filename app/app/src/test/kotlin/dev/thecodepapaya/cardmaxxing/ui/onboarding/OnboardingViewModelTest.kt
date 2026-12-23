package dev.thecodepapaya.cardmaxxing.ui.onboarding

import dev.thecodepapaya.cardmaxxing.ui.preview.FakeData
import dev.thecodepapaya.cardmaxxing.ui.preview.FakeUiSource
import dev.thecodepapaya.cardmaxxing.ui.source.BackfillProgress
import dev.thecodepapaya.cardmaxxing.ui.source.SetupProgress
import dev.thecodepapaya.cardmaxxing.ui.source.UiEnv
import dev.thecodepapaya.cardmaxxing.core.ports.LlmAvailability
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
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
        source = FakeUiSource(llm = LlmAvailability.DOWNLOADABLE)
        env = UiEnv(source, Clock.fixed(FakeData.NOW, ZoneOffset.UTC))
    }

    @After fun tearDown() = Dispatchers.resetMain()

    @Test fun reportsLlmAvailabilityInSetup() = runTest(dispatcher) {
        val vm = OnboardingViewModel(env)
        backgroundScope.launch(dispatcher) { vm.state.collect {} }
        vm.onPermission(PermissionStatus.GRANTED)
        assertEquals(OnboardingPhase.Setup, vm.state.value.phase)
        assertEquals(StepState.RUNNING, vm.state.value.llmRow?.state)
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
}
