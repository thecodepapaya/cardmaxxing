package app.cccompare.android.ui.onboarding

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.cccompare.android.ui.source.BackfillProgress
import app.cccompare.android.ui.source.SetupProgress
import app.cccompare.android.ui.source.UiEnv
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class OnboardingViewModel(private val env: UiEnv) : ViewModel() {
    private val s = env.source
    private val permission = MutableStateFlow(PermissionStatus.UNKNOWN)
    private var syncStarted = false
    private var backfillStarted = false

    val state: StateFlow<OnboardingUiState> = combine(permission, s.setupProgress) { p, progress ->
        OnboardingPresenter.build(p, progress)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), OnboardingPresenter.build(PermissionStatus.UNKNOWN, null))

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

    fun finish(onDone: () -> Unit) {
        viewModelScope.launch {
            s.completeOnboarding()
            onDone()
        }
    }
}
