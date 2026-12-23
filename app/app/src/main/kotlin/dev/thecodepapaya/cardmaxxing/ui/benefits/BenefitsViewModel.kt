package dev.thecodepapaya.cardmaxxing.ui.benefits

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.thecodepapaya.cardmaxxing.ui.common.attempt
import dev.thecodepapaya.cardmaxxing.ui.format.Format
import dev.thecodepapaya.cardmaxxing.ui.source.UiEnv
import dev.thecodepapaya.cardmaxxing.core.model.BenefitType
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

@OptIn(ExperimentalCoroutinesApi::class)
class BenefitsViewModel(private val env: UiEnv) : ViewModel() {
    private val s = env.source
    private val query = MutableStateFlow("")
    /** Last log result and whether it failed. */
    private val message = MutableStateFlow<Pair<String, Boolean>?>(null)
    /** Bumped by [retry] to resubscribe to the source after a failure. */
    private val attempts = MutableStateFlow(0)

    val state: StateFlow<BenefitsUiState> = attempts.flatMapLatest {
        combine(s.catalog, s.instruments, s.entitlements, query, message) { catalog, instruments, ents, q, msg ->
            BenefitsPresenter.build(catalog, instruments, ents, q, env.today()).copy(message = msg?.first, messageFailed = msg?.second == true)
        }.catch { e ->
            if (e is CancellationException) throw e
            emit(BenefitsUiState(loading = false, error = true, query = query.value))
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), BenefitsUiState())

    fun setQuery(q: String) { query.value = q }

    /** Reads the data again after a failure. */
    fun retry() { attempts.value++ }

    /** One-tap manual log of a lounge visit (D24). The engine then counts it as one use of the quota. */
    fun logVisit(id: InstrumentId, type: BenefitType, cardName: String) {
        viewModelScope.launch {
            message.value = attempt { s.logBenefitUse(id, type, env.now()) }.fold(
                { "Logged a ${Format.benefitType(type).lowercase()} visit on $cardName" to false },
                { "Could not log the visit; try again" to true },
            )
        }
    }

    fun messageShown() { message.value = null }
}
