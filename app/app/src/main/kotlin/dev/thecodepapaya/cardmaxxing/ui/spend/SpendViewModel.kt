package dev.thecodepapaya.cardmaxxing.ui.spend

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.thecodepapaya.cardmaxxing.ui.common.attempt
import dev.thecodepapaya.cardmaxxing.ui.source.UiEnv
import dev.thecodepapaya.cardmaxxing.core.model.EventId
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentId
import dev.thecodepapaya.cardmaxxing.core.model.Rail
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

class SpendViewModel(private val env: UiEnv, initial: SpendFilters = SpendFilters()) : ViewModel() {
    private val s = env.source
    private val filters = MutableStateFlow(initial)
    private val message = MutableStateFlow<Msg?>(null)

    private data class Msg(val text: String, val error: Boolean)
    private val attemptNo = MutableStateFlow(0)

    @OptIn(ExperimentalCoroutinesApi::class)
    val state: StateFlow<SpendUiState> = attemptNo.flatMapLatest {
        combine(s.catalog, s.instruments, s.events, filters, message) { catalog, instruments, events, f, msg ->
            SpendPresenter.build(catalog, instruments, events, f, env.today()).copy(message = msg?.text, messageIsError = msg?.error == true)
        }.catch { emit(SpendUiState(loading = false, filters = filters.value, error = true)) }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), SpendUiState(filters = initial))

    fun setPeriod(p: SpendPeriod) = filters.update { it.copy(period = p) }
    fun setInstrument(id: InstrumentId?) = filters.update { it.copy(instrumentId = id) }
    fun setRail(r: Rail?) = filters.update { it.copy(rail = r) }
    fun clearFilters() = filters.update { it.copy(instrumentId = null, rail = null) }

    /** Loading failed: subscribe to the sources again. */
    fun retry() { attemptNo.update { it + 1 } }

    /**
     * Corrects the category of [txn]'s merchant (P1). The correction sticks for that merchant: every stored and future
     * transaction there takes it, and the breakdowns update from the source's events.
     */
    fun setCategory(txn: SpendTxn, categoryId: String?) {
        if (!txn.canRecategorise || categoryId == txn.categoryId) return
        val label = state.value.categoryChoices.firstOrNull { it.id == categoryId }?.label ?: "Uncategorised"
        viewModelScope.launch {
            message.value = attempt { s.setMerchantCategory(EventId(txn.id), categoryId) }.fold(
                { changed -> if (changed) Msg("${txn.title} is now $label, here and from now on", false) else Msg("This transaction has no merchant to recategorise", true) },
                { Msg("Could not change the category; try again", true) },
            )
        }
    }

    fun messageShown() { message.value = null }
}
