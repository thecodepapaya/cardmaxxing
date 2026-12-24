package dev.thecodepapaya.cardmaxxing.ui.onboarding

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.thecodepapaya.cardmaxxing.ui.source.SetupProgress
import dev.thecodepapaya.cardmaxxing.ui.source.UiEnv
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class OnboardingViewModel(private val env: UiEnv) : ViewModel() {
    private val s = env.source
    private val permission = MutableStateFlow(PermissionStatus.UNKNOWN)
    private val batteryLow = MutableStateFlow(false)
    private var syncStarted = false
    private var backfillStarted = false
    private var finishing = false

    /** The first-launch sync error, only while no sync is running (a running retry clears it from view). */
    private val syncError = s.syncStatus.map { if (it.running) null else it.lastError }.distinctUntilChanged()

    /** The user's own cards and spending as they are found. */
    private val found = combine(s.instruments, s.events, s.catalog) { instruments, events, catalog ->
        Found.of(instruments, events, catalog, env.today())
    }.distinctUntilChanged()

    /** What the setup page reads from the app's data; [failed] when it could not be read. */
    private data class Data(
        val progress: SetupProgress? = null,
        val syncError: String? = null,
        val found: Found = Found(),
        val failed: Boolean = false,
    )

    /** Bumped by [retry] to resubscribe to the sources after a failure. */
    private val attempts = MutableStateFlow(0)

    /** On its own, so the permission and battery states go on working when the data cannot be read. */
    @OptIn(ExperimentalCoroutinesApi::class)
    private val data = attempts.flatMapLatest { n ->
        combine(s.setupProgress, syncError, found) { progress, err, f -> Data(progress, err, f) }
            // A retry shows the skeleton again rather than leaving the error on screen.
            .onStart { if (n > 0) emit(Data()) }
            .catch { emit(Data(failed = true)) }
    }

    val state: StateFlow<OnboardingUiState> = combine(permission, data, batteryLow) { p, d, low ->
        OnboardingPresenter.build(p, d.progress, d.syncError, d.found, low, d.failed)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), OnboardingPresenter.build(PermissionStatus.UNKNOWN, null))

    /** Starts the first-launch catalog and template download once; it needs no SMS permission. */
    fun startSync() {
        if (syncStarted) return
        syncStarted = true
        s.startFirstLaunchSync()
    }

    /** Whether the phone's battery is low: past messages wait for it, and the page then says so. */
    fun onBattery(low: Boolean) {
        batteryLow.value = low
    }

    /** Called with the permission result. Inbox backfill starts once READ_SMS is granted. */
    fun onPermission(status: PermissionStatus) {
        permission.value = status
        if (status == PermissionStatus.GRANTED && !backfillStarted) {
            backfillStarted = true
            s.startBackfill()
        }
    }

    /** "Try again" after a failed read of the app's data, a failed download or a failed inbox read: repeats only what failed. */
    fun retry() {
        if (state.value.loadFailed) {
            attempts.value += 1
            return
        }
        val steps = state.value.steps
        if (steps.take(2).any { it.state == StepState.FAILED }) s.syncNow()
        if (steps.getOrNull(2)?.state == StepState.FAILED && permission.value == PermissionStatus.GRANTED) s.startBackfill()
    }

    /** Leaves onboarding, once: a second tap while the flag is being saved does nothing. */
    fun finish(onDone: () -> Unit) {
        if (finishing) return
        finishing = true
        viewModelScope.launch {
            s.completeOnboarding()
            onDone()
        }
    }
}
