package app.cccompare.android.ui.benefits

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.cccompare.android.ui.common.attempt
import app.cccompare.android.ui.format.Format
import app.cccompare.android.ui.source.UiEnv
import app.cccompare.core.model.BenefitType
import app.cccompare.core.model.InstrumentId
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class BenefitsViewModel(private val env: UiEnv) : ViewModel() {
    private val s = env.source
    private val query = MutableStateFlow("")
    private val message = MutableStateFlow<String?>(null)

    val state: StateFlow<BenefitsUiState> = combine(s.catalog, s.instruments, s.entitlements, query, message) { catalog, instruments, ents, q, msg ->
        BenefitsPresenter.build(catalog, instruments, ents, q, env.today()).copy(message = msg)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), BenefitsUiState())

    fun setQuery(q: String) { query.value = q }

    /** One-tap manual log of a lounge visit (D24). The engine then counts it as one use of the quota. */
    fun logVisit(id: InstrumentId, type: BenefitType, cardName: String) {
        viewModelScope.launch {
            message.value = attempt { s.logBenefitUse(id, type, env.now()) }.fold(
                { "Logged a ${Format.benefitType(type).lowercase()} visit on $cardName" },
                { "Could not log the visit; try again" },
            )
        }
    }

    fun messageShown() { message.value = null }
}
