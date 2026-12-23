package dev.thecodepapaya.cardmaxxing.ui.onboarding

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.thecodepapaya.cardmaxxing.ui.source.UiEnv
import dev.thecodepapaya.cardmaxxing.core.ports.LlmAvailability
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class OnboardingViewModel(private val env: UiEnv) : ViewModel() {
    private val s = env.source
    private val permission = MutableStateFlow(PermissionStatus.UNKNOWN)
    private val llm = MutableStateFlow<LlmAvailability?>(null)
    private var syncStarted = false
    private var backfillStarted = false

    /** The first-launch sync error, only while no sync is running (a running retry clears it from view). */
    private val syncError = s.syncStatus.map { if (it.running) null else it.lastError }.distinctUntilChanged()

    val state: StateFlow<OnboardingUiState> = combine(permission, s.setupProgress, llm, syncError) { p, progress, l, err ->
        OnboardingPresenter.build(p, progress, l, err)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), OnboardingPresenter.build(PermissionStatus.UNKNOWN, null))

    init {
        viewModelScope.launch {
            llm.value = try {
                s.llmAvailability()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                LlmAvailability.UNAVAILABLE
            }
        }
    }

    /** Starts the first-launch catalog and template download once; it needs no SMS permission. */
    fun startSync() {
        if (syncStarted) return
        syncStarted = true
        s.startFirstLaunchSync()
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

    fun finish(onDone: () -> Unit) {
        viewModelScope.launch {
            s.completeOnboarding()
            onDone()
        }
    }
}
