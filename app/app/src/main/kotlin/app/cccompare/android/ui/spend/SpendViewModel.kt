package app.cccompare.android.ui.spend

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.cccompare.android.ui.source.UiEnv
import app.cccompare.core.model.InstrumentId
import app.cccompare.core.model.Rail
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update

class SpendViewModel(private val env: UiEnv, initial: SpendFilters = SpendFilters()) : ViewModel() {
    private val s = env.source
    private val filters = MutableStateFlow(initial)

    val state: StateFlow<SpendUiState> = combine(s.catalog, s.instruments, s.events, filters) { catalog, instruments, events, f ->
        SpendPresenter.build(catalog, instruments, events, f, env.today())
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), SpendUiState(filters = initial))

    fun setPeriod(p: SpendPeriod) = filters.update { it.copy(period = p) }
    fun setInstrument(id: InstrumentId?) = filters.update { it.copy(instrumentId = id) }
    fun setRail(r: Rail?) = filters.update { it.copy(rail = r) }
}
