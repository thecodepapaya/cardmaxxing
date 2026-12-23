package dev.thecodepapaya.cardmaxxing.ui.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.thecodepapaya.cardmaxxing.ui.source.UiEnv
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn

class HomeViewModel(private val env: UiEnv) : ViewModel() {
    private val s = env.source

    /** Bumped by [retry] to resubscribe to the sources after a failure. */
    private val attempt = MutableStateFlow(0)

    @OptIn(ExperimentalCoroutinesApi::class)
    val state: StateFlow<HomeUiState> = attempt.flatMapLatest { n ->
        combine(
            s.catalog, s.instruments, s.events, s.balances, s.billingCycles, s.entitlements, s.reviewQueue,
        ) { a ->
            @Suppress("UNCHECKED_CAST")
            HomePresenter.build(
                catalog = a[0] as dev.thecodepapaya.cardmaxxing.core.model.catalog.CatalogSnapshot?,
                instruments = a[1] as List<dev.thecodepapaya.cardmaxxing.core.model.Instrument>,
                events = a[2] as List<dev.thecodepapaya.cardmaxxing.core.model.Event>,
                balances = a[3] as List<dev.thecodepapaya.cardmaxxing.core.model.BalanceEstimate>,
                cycles = a[4] as List<dev.thecodepapaya.cardmaxxing.core.model.BillingCycleEstimate>,
                entitlements = a[5] as dev.thecodepapaya.cardmaxxing.core.model.EntitlementState?,
                reviewCount = (a[6] as List<*>).size,
                now = env.now(),
                today = env.today(),
            )
        }
            // A retry shows the skeleton again rather than leaving the error on screen.
            .onStart { if (n > 0) emit(HomeUiState(dateLine = HomePresenter.dateLine(env.today()))) }
            .catch { e ->
                if (e is CancellationException) throw e
                emit(HomeUiState(loading = false, error = LOAD_ERROR, dateLine = HomePresenter.dateLine(env.today())))
            }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), HomeUiState(dateLine = HomePresenter.dateLine(env.today())))

    /** Reloads after an error. */
    fun retry() {
        attempt.value += 1
    }

    companion object {
        const val LOAD_ERROR = "Your messages and cards are safe on this phone. Try again in a moment."
    }
}
