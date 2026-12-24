package dev.thecodepapaya.cardmaxxing.ui.onboarding

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.thecodepapaya.cardmaxxing.ui.source.UiEnv
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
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

    val state: StateFlow<OnboardingUiState> = combine(permission, s.setupProgress, syncError, found, batteryLow) { p, progress, err, f, low ->
        OnboardingPresenter.build(p, progress, err, f, low)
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

    /** "Try again" after a failed download or a failed inbox read: re-queues only what failed. */
    fun retry() {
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
