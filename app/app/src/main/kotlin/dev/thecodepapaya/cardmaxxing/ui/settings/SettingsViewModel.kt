package dev.thecodepapaya.cardmaxxing.ui.settings

import androidx.lifecycle.ViewModel
import dev.thecodepapaya.cardmaxxing.BuildConfig
import androidx.lifecycle.viewModelScope
import dev.thecodepapaya.cardmaxxing.ui.format.Format
import dev.thecodepapaya.cardmaxxing.ui.source.UiEnv
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentId
import dev.thecodepapaya.cardmaxxing.core.ports.LlmAvailability
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class SettingsViewModel(private val env: UiEnv) : ViewModel() {
    private val s = env.source
    private val advanced = MutableStateFlow(false)
    private val llm = MutableStateFlow<LlmAvailability?>(null)

    val state: StateFlow<SettingsUiState> = combine(
        combine(s.catalog, s.instruments, s.billingCycles) { c, i, b -> Triple(c, i, b) },
        s.syncStatus, advanced, llm,
        s.reviewQueue.map(SettingsPresenter::reviewCount).distinctUntilChanged(),
    ) { (catalog, instruments, cycles), sync, adv, l, pending ->
        SettingsUiState(
            loading = false,
            showAdvanced = adv,
            cycles = SettingsPresenter.cycleRows(catalog, instruments, cycles, env.today()),
            sync = SettingsPresenter.syncRow(sync, env.now(), env.today()),
            llm = Format.llmAvailability(l),
            llmAvailability = l,
            llmRow = SettingsPresenter.llmRow(l),
            reviewCount = pending,
            about = SettingsPresenter.aboutRow(BuildConfig.VERSION_NAME),
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), SettingsUiState())

    init {
        refreshLlm()
    }

    fun refreshLlm() {
        viewModelScope.launch { llm.value = runCatching { s.llmAvailability() }.getOrDefault(LlmAvailability.UNAVAILABLE) }
    }

    fun setAdvanced(show: Boolean) { advanced.value = show }

    /** Manual statement-day override, 1..31; null clears it and returns to the estimate. */
    fun setOverride(id: InstrumentId, day: Int?) {
        require(day == null || day in 1..31) { "statement day must be 1..31" }
        viewModelScope.launch { s.setStatementDayOverride(id, day) }
    }

    fun syncNow() = s.syncNow()
}
