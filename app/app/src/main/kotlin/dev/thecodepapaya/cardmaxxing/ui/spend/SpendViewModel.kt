package dev.thecodepapaya.cardmaxxing.ui.spend

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.thecodepapaya.cardmaxxing.ui.common.OwnMove
import dev.thecodepapaya.cardmaxxing.ui.common.attempt
import dev.thecodepapaya.cardmaxxing.ui.format.Format
import dev.thecodepapaya.cardmaxxing.ui.source.UiEnv
import dev.thecodepapaya.cardmaxxing.core.model.EventId
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentId
import dev.thecodepapaya.cardmaxxing.core.model.Paise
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

class SpendViewModel(
    private val env: UiEnv,
    initial: SpendFilters = SpendFilters(),
    /** Keeps the picked filters across process death. */
    private val saved: SavedStateHandle,
) : ViewModel() {
    private val s = env.source
    private val filters = MutableStateFlow(restored(initial))
    private val message = MutableStateFlow<Msg?>(null)

    private var messageCount = 0

    /** Each has its own id: the same words again, about another payment, are shown again, with that payment's "Undo". */
    private inner class Msg(val text: String, val error: Boolean, val undoMove: OwnMove? = null) {
        val id = ++messageCount
    }
    private val attemptNo = MutableStateFlow(0)

    @OptIn(ExperimentalCoroutinesApi::class)
    val state: StateFlow<SpendUiState> = attemptNo.flatMapLatest {
        combine(s.catalog, s.instruments, s.events, filters, message) { catalog, instruments, events, f, msg ->
            SpendPresenter.build(catalog, instruments, events, f, env.today()).copy(message = msg?.text, messageId = msg?.id ?: 0, messageIsError = msg?.error == true, undoMove = msg?.undoMove)
        }.catch { emit(SpendUiState(loading = false, filters = filters.value, error = true)) }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), SpendUiState(filters = filters.value))

    fun setPeriod(p: SpendPeriod) = change { it.copy(period = p) }
    fun setInstrument(id: InstrumentId?) = change { it.copy(instrumentId = id) }
    fun setRail(r: Rail?) = change { it.copy(rail = r) }
    /** [key] is a breakdown row's key: empty for "Other", null for every category. */
    fun setCategoryFilter(key: String?) = change { it.copy(category = key) }
    fun clearFilters() = change { it.copy(instrumentId = null, rail = null, category = null) }

    private fun change(edit: (SpendFilters) -> SpendFilters) {
        filters.update(edit)
        val f = filters.value
        saved[KEY_PERIOD] = f.period.name
        saved[KEY_CARD] = f.instrumentId?.value
        saved[KEY_RAIL] = f.rail?.name
        saved[KEY_CATEGORY] = f.category
    }

    /** The saved filters, or [initial] when nothing was saved. */
    private fun restored(initial: SpendFilters): SpendFilters {
        val period = saved.get<String>(KEY_PERIOD) ?: return initial
        return SpendFilters(
            period = SpendPeriod.entries.firstOrNull { it.name == period } ?: initial.period,
            instrumentId = saved.get<String>(KEY_CARD)?.let { InstrumentId(it) },
            rail = saved.get<String>(KEY_RAIL)?.let { name -> Rail.entries.firstOrNull { it.name == name } },
            category = saved.get<String>(KEY_CATEGORY),
        )
    }

    /** SMS access was just allowed from here: read the bank messages already on the phone. */
    fun smsAllowed() = s.startBackfill()

    /** Loading failed: subscribe to the sources again. */
    fun retry() { attemptNo.update { it + 1 } }

    /**
     * Corrects the category of [txn]'s merchant (P1). The correction sticks for that merchant: every stored and future
     * transaction there takes it, and the breakdowns update from the source's events.
     */
    fun setCategory(txn: SpendTxn, categoryId: String?) {
        if (!txn.canRecategorise || categoryId == txn.categoryId) return
        val label = state.value.categoryChoices.firstOrNull { it.id == categoryId }?.label ?: Format.NO_CATEGORY
        viewModelScope.launch {
            message.value = attempt { s.setMerchantCategory(EventId(txn.id), categoryId) }.fold(
                { changed -> if (changed) Msg("All ${txn.title} spends now count as $label", false) else Msg("This one can't be moved to another category", true) },
                { Msg("Couldn't change the category. Try again", true) },
            )
        }
    }

    /** Keeps the rupee value the user typed for [txn] (null takes it back), so it counts in every total (phone-data-model.md 8.8). */
    fun setRupees(txn: SpendTxn, amount: Paise?) {
        if (txn.rupees == null) return
        viewModelScope.launch {
            message.value = attempt { s.setRupeeAmount(EventId(txn.id), amount) }.fold(
                { saved ->
                    when {
                        !saved -> Msg("Your bank has given the rupee amount for this one", true)
                        amount == null && txn.rupees.basis != null -> Msg("Removed. ${txn.title} counts as our estimate again", false)
                        amount == null -> Msg("Removed. ${txn.title} isn't in your totals now", false)
                        else -> Msg("${txn.title} now counts as ${Format.money(amount)}", false)
                    }
                },
                { Msg("Couldn't save the amount. Try again", true) },
            )
        }
    }

    /** The other answer about a payment that looks like money moved to the user's own (phone-data-model.md 8.2, P98). */
    fun sayMove(move: OwnMove) = saveMove(move, said = !move.saidSpend, Msg(move.done, false, undoMove = move))

    /** "Undo" on that message: back to what [move] was. */
    fun undoMove(move: OwnMove) = saveMove(move, said = move.saidSpend, null)

    private fun saveMove(move: OwnMove, said: Boolean, done: Msg?) {
        viewModelScope.launch {
            val saved = attempt { s.setSaidSpend(move.id, said) }.getOrDefault(false)
            if (!saved) message.value = Msg("Couldn't save that. Please try again.", true) else if (done != null) message.value = done
        }
    }

    fun messageShown() { message.value = null }

    private companion object {
        const val KEY_PERIOD = "spend.period"
        const val KEY_CARD = "spend.card"
        const val KEY_RAIL = "spend.rail"
        const val KEY_CATEGORY = "spend.category"
    }
}
