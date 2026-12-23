package app.cccompare.android.ui.cards

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.cccompare.android.ui.source.UiEnv
import app.cccompare.core.model.InstrumentId
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class CardsViewModel(private val env: UiEnv) : ViewModel() {
    private val s = env.source

    val state: StateFlow<CardsUiState> = combine(s.catalog, s.instruments, s.balances) { catalog, instruments, balances ->
        CardsPresenter.build(catalog, instruments, balances, env.now(), env.today())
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
}
