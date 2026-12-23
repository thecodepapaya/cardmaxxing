package app.cccompare.android.ui.carddetail

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.cccompare.android.ui.common.attempt
import app.cccompare.android.ui.format.Format
import app.cccompare.android.ui.source.UiEnv
import app.cccompare.core.model.BalanceEstimate
import app.cccompare.core.model.BenefitType
import app.cccompare.core.model.BillingCycleEstimate
import app.cccompare.core.model.EntitlementState
import app.cccompare.core.model.Event
import app.cccompare.core.model.Instrument
import app.cccompare.core.model.InstrumentId
import app.cccompare.core.model.catalog.CatalogSnapshot
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class CardDetailViewModel(private val env: UiEnv, val instrumentId: InstrumentId) : ViewModel() {
    private val s = env.source

    private val message = MutableStateFlow<String?>(null)

    val state: StateFlow<CardDetailUiState> = combine(
        s.catalog, s.instruments, s.events, s.balances, s.billingCycles, s.entitlements, message,
    ) { a ->
        @Suppress("UNCHECKED_CAST")
        CardDetailPresenter.build(
            id = instrumentId,
            catalog = a[0] as CatalogSnapshot?,
            instruments = a[1] as List<Instrument>,
            events = a[2] as List<Event>,
            balances = a[3] as List<BalanceEstimate>,
            cycles = a[4] as List<BillingCycleEstimate>,
            entitlements = a[5] as EntitlementState?,
            now = env.now(),
            today = env.today(),
        ).copy(message = a[6] as String?)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), CardDetailUiState(id = instrumentId))

    fun logUse(type: BenefitType) {
        viewModelScope.launch {
            message.value = attempt { s.logBenefitUse(instrumentId, type, env.now()) }.fold(
                { "Logged a ${Format.benefitType(type).lowercase()} visit" },
                { "Could not log the visit; try again" },
            )
        }
    }

    fun messageShown() { message.value = null }
}
