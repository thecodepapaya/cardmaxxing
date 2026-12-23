package app.cccompare.android.ui.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.cccompare.android.ui.source.UiEnv
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn

class HomeViewModel(private val env: UiEnv) : ViewModel() {
    private val s = env.source

    val state: StateFlow<HomeUiState> = combine(
        s.catalog, s.instruments, s.events, s.balances, s.billingCycles, s.entitlements, s.reviewQueue,
    ) { a ->
        @Suppress("UNCHECKED_CAST")
        HomePresenter.build(
            catalog = a[0] as app.cccompare.core.model.catalog.CatalogSnapshot?,
            instruments = a[1] as List<app.cccompare.core.model.Instrument>,
            events = a[2] as List<app.cccompare.core.model.Event>,
            balances = a[3] as List<app.cccompare.core.model.BalanceEstimate>,
            cycles = a[4] as List<app.cccompare.core.model.BillingCycleEstimate>,
            entitlements = a[5] as app.cccompare.core.model.EntitlementState?,
            reviewCount = (a[6] as List<*>).size,
            now = env.now(),
            today = env.today(),
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), HomeUiState())
}
