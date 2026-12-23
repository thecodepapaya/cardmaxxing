package dev.thecodepapaya.cardmaxxing.ui.cards

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.thecodepapaya.cardmaxxing.ui.source.UiEnv
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentId
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class CardsViewModel(private val env: UiEnv) : ViewModel() {
    private val s = env.source

    /** Bumped by [retry] to resubscribe to the source after a failure. */
    private val attempt = MutableStateFlow(0)

    @OptIn(ExperimentalCoroutinesApi::class)
    val state: StateFlow<CardsUiState> = attempt.flatMapLatest { n ->
        combine(s.catalog, s.instruments, s.balances) { catalog, instruments, balances ->
            CardsPresenter.build(catalog, instruments, balances, env.now(), env.today())
        }
            // A retry shows the skeleton again rather than the stale error.
            .onStart { if (n > 0) emit(CardsUiState()) }
            .catch { emit(CardsUiState(loading = false, error = true)) }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), CardsUiState())

    /** Map a newly detected card to a catalog product; null unmaps it. */
    fun map(id: InstrumentId, productId: String?) {
        viewModelScope.launch { s.mapInstrument(id, productId) }
    }

    fun rename(id: InstrumentId, nickname: String?) {
        viewModelScope.launch { s.renameInstrument(id, nickname?.trim()?.takeIf { it.isNotEmpty() }) }
    }

    fun setArchived(id: InstrumentId, archived: Boolean) {
        viewModelScope.launch { s.archiveInstrument(id, archived) }
    }

    /** Load again after [CardsUiState.error]. */
    fun retry() {
        attempt.value += 1
    }
}
