package dev.thecodepapaya.cardmaxxing.ui.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.thecodepapaya.cardmaxxing.ui.design.ReadingUi
import dev.thecodepapaya.cardmaxxing.ui.source.BackfillProgress
import dev.thecodepapaya.cardmaxxing.ui.source.NowListedOffer
import dev.thecodepapaya.cardmaxxing.ui.source.ReviewEntry
import dev.thecodepapaya.cardmaxxing.ui.source.UiEnv
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn

class HomeViewModel(private val env: UiEnv) : ViewModel() {
    private val s = env.source

    /** Bumped by [retry] to resubscribe to the sources after a failure. */
    private val attempt = MutableStateFlow(0)

    @OptIn(ExperimentalCoroutinesApi::class)
    val state: StateFlow<HomeUiState> = attempt.flatMapLatest { n ->
        content()
            // A retry shows the skeleton again rather than leaving the error on screen.
            .onStart { if (n > 0) emit(HomeUiState(dateLine = HomePresenter.dateLine(env.today()))) }
            .catch { e ->
                if (e is CancellationException) throw e
                emit(HomeUiState(loading = false, error = LOAD_ERROR, dateLine = HomePresenter.dateLine(env.today())))
            }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), HomeUiState(dateLine = HomePresenter.dateLine(env.today())))

    /**
     * The page and, over it, how far reading is. Both need the import's progress, which is read once here and shared:
     * each reader of [dev.thecodepapaya.cardmaxxing.ui.source.UiSource.setupProgress] costs a read of the app's data
     * twice a second while messages are read. A failure of that read fails this flow like any other.
     */
    private fun content(): Flow<HomeUiState> = flow {
        coroutineScope {
            val backfill = s.setupProgress.map { it.backfill }.distinctUntilChanged().stateIn(this)
            emitAll(page(backfill))
        }
    }

    private fun page(backfill: StateFlow<BackfillProgress>): Flow<HomeUiState> {
        val page = combine(
            s.catalog, s.instruments, s.events, s.billingCycles, s.entitlements, s.reviewQueue,
            backfill.map { it is BackfillProgress.Running }.distinctUntilChanged(), s.nowListedOffers,
        ) { a ->
            @Suppress("UNCHECKED_CAST")
            HomePresenter.build(
                catalog = a[0] as dev.thecodepapaya.cardmaxxing.core.model.catalog.CatalogSnapshot?,
                instruments = a[1] as List<dev.thecodepapaya.cardmaxxing.core.model.Instrument>,
                events = a[2] as List<dev.thecodepapaya.cardmaxxing.core.model.Event>,
                cycles = a[3] as List<dev.thecodepapaya.cardmaxxing.core.model.BillingCycleEstimate>,
                entitlements = a[4] as dev.thecodepapaya.cardmaxxing.core.model.EntitlementState?,
                reviewCount = HomePresenter.needingTheUser(a[5] as List<ReviewEntry>),
                today = env.today(),
                readingMessages = a[6] as Boolean,
                notCounted = HomePresenter.notCountedThisMonth(a[5] as List<ReviewEntry>, env.today()),
                offers = a[7] as List<NowListedOffer>,
            )
        }
        // Added last: it changes twice a second while messages are read, and the page above is costly to build.
        return combine(page, backfill) { state, b ->
            state.copy(reading = (b as? BackfillProgress.Running)?.takeIf { state.readingMessages }?.let { ReadingUi.of(it.processed, it.total) })
        }
    }

    /** SMS access was just allowed from Home: read the bank messages already on the phone. */
    fun smsAllowed() = s.startBackfill()

    /** Reloads after an error. */
    fun retry() {
        attempt.value += 1
    }

    companion object {
        const val LOAD_ERROR = "Give it another try."
    }
}
