package dev.thecodepapaya.cardmaxxing.ui.settings

import androidx.lifecycle.ViewModel
import dev.thecodepapaya.cardmaxxing.BuildConfig
import dev.thecodepapaya.cardmaxxing.ui.common.attempt
import androidx.lifecycle.viewModelScope
import dev.thecodepapaya.cardmaxxing.ui.format.Format
import dev.thecodepapaya.cardmaxxing.ui.source.UiEnv
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentId
import dev.thecodepapaya.cardmaxxing.core.ports.LlmAvailability
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** Whether diagnostics were turned on since the app started. Kept for the process, so leaving Settings does not forget it. */
internal object DiagnosticsSession {
    val on = MutableStateFlow(false)
}

class SettingsViewModel internal constructor(private val env: UiEnv, private val diagnostics: MutableStateFlow<Boolean>) : ViewModel() {
    constructor(env: UiEnv) : this(env, DiagnosticsSession.on)

    private val s = env.source
    private val advanced = MutableStateFlow(false)
    private var versionTaps = 0
    private val llm = MutableStateFlow<LlmAvailability?>(null)

    private val failedSave = MutableStateFlow(false)

    /** True after a statement date could not be saved, until the screen has said so ([saveFailureShown]). */
    val saveFailed: StateFlow<Boolean> = failedSave.asStateFlow()

    /** Bumped by [retry] to resubscribe to the sources after a failure. */
    private val attempts = MutableStateFlow(0)

    @OptIn(ExperimentalCoroutinesApi::class)
    val state: StateFlow<SettingsUiState> = attempts.flatMapLatest { n ->
        content()
            // A retry shows the skeleton again rather than leaving the error on screen.
            .onStart { if (n > 0) emit(SettingsUiState()) }
            .catch { emit(SettingsUiState(loading = false, error = true)) }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), SettingsUiState())

    private fun content(): Flow<SettingsUiState> = combine(
        combine(s.catalog, s.instruments, s.billingCycles) { c, i, b -> Triple(c, i, b) },
        s.syncStatus, combine(advanced, diagnostics, ::Pair), llm,
        combine(s.reviewQueue.map(SettingsPresenter::reviewCount), s.setupProgress.map { it.missedMessages }, ::Pair).distinctUntilChanged(),
    ) { (catalog, instruments, cycles), sync, (adv, diag), l, (pending, missed) ->
        SettingsUiState(
            loading = false,
            showDiagnostics = BuildConfig.DEBUG && diag,
            showAdvanced = adv,
            cycles = SettingsPresenter.cycleRows(catalog, instruments, cycles, env.today()),
            sync = SettingsPresenter.syncRow(sync, env.now(), env.today()),
            llm = Format.llmAvailability(l),
            llmAvailability = l,
            llmRow = SettingsPresenter.llmRow(l),
            reviewCount = pending,
            missedCount = missed,
            about = SettingsPresenter.aboutRow(BuildConfig.VERSION_NAME),
        )
    }

    /** Load again after [SettingsUiState.error]. */
    fun retry() { attempts.value += 1 }

    init {
        refreshLlm()
    }

    fun refreshLlm() {
        viewModelScope.launch { llm.value = runCatching { s.llmAvailability() }.getOrDefault(LlmAvailability.UNAVAILABLE) }
    }

    /** Counts taps on the version row (debug builds only). True on the seventh, which turns diagnostics on. */
    fun versionTapped(): Boolean {
        if (!BuildConfig.DEBUG || diagnostics.value) return false
        if (++versionTaps < TAPS_FOR_DIAGNOSTICS) return false
        diagnostics.value = true
        return true
    }

    fun setAdvanced(show: Boolean) { advanced.value = show }

    /** Manual statement-day override, 1..31; null clears it and returns to the estimate. */
    fun setOverride(id: InstrumentId, day: Int?) {
        require(day == null || day in 1..31) { "statement day must be 1..31" }
        viewModelScope.launch {
            attempt { s.setStatementDayOverride(id, day) }.onFailure { failedSave.value = true }
        }
    }

    /** "Pay by": the day of the month the user pays this card's bill by, 1..31; null clears it. */
    fun setPayBy(id: InstrumentId, day: Int?) {
        require(day == null || day in 1..31) { "pay-by day must be 1..31" }
        viewModelScope.launch {
            attempt { s.setDueDayOverride(id, day) }.onFailure { failedSave.value = true }
        }
    }

    fun saveFailureShown() { failedSave.value = false }

    fun syncNow() = s.syncNow()

    private companion object {
        const val TAPS_FOR_DIAGNOSTICS = 7
    }
}
