package dev.thecodepapaya.cardmaxxing.ui.home

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import dev.thecodepapaya.cardmaxxing.theme.CardMaxxingTheme
import dev.thecodepapaya.cardmaxxing.ui.preview.FakeData

/**
 * Home in each of its states, built from the synthetic [FakeData] through the real presenter, for previews and the
 * screenshot test. No personal data: every bank, card and amount is invented.
 */
object HomePreviewStates {
    private val f = FakeData

    /** Everything at once: benefits by card, a new card, review items, a gate in progress, dues and balances. */
    fun populated(): HomeUiState =
        HomePresenter.build(f.catalog, f.instruments, f.events, f.balances, f.cycles, f.entitlements, f.review.size, f.NOW, f.TODAY)

    /** A settled day: every card matched, nothing to review. */
    fun settled(): HomeUiState =
        HomePresenter.build(f.catalog, f.instruments.filterNot { it.id == f.NEW_CARD }, f.events, f.balances, f.cycles, f.entitlements, 0, f.NOW, f.TODAY)

    /** Bills that need acting on: one overdue, one due in two days. Dates and wording as the presenter writes them. */
    fun overdue(): HomeUiState = settled().let { s ->
        val (aurora, harbor) = s.dues
        val dues = listOf(
            HomePresenter.redate(aurora, f.TODAY.minusDays(2), f.TODAY),
            HomePresenter.redate(harbor, f.TODAY.plusDays(2), f.TODAY),
        )
        s.copy(dues = dues, duesTotal = s.duesTotal?.copy(caption = HomePresenter.duesCaption(dues)))
    }

    /** Every card matched and nothing due in the next 45 days. */
    fun nothingDue(): HomeUiState = settled().copy(dues = emptyList(), duesTotal = null)

    /** First launch: the catalog is installed but no card or account has been seen yet. */
    fun empty(): HomeUiState =
        HomePresenter.build(f.catalog, emptyList(), emptyList(), emptyList(), emptyList(), null, 0, f.NOW, f.TODAY)

    /** Cards known from SMS, but the catalog has not downloaded yet, so no benefits can be counted. */
    fun catalogPending(): HomeUiState =
        HomePresenter.build(null, f.instruments, f.events, f.balances, f.cycles, null, 0, f.NOW, f.TODAY)

    /** Catalog installed and cards seen, but none matched to a product, so there are no benefit totals. */
    fun noBenefits(): HomeUiState =
        HomePresenter.build(f.catalog, f.instruments.map { it.copy(productId = null) }, f.events, f.balances, f.cycles, null, 0, f.NOW, f.TODAY)

    fun loading(): HomeUiState = HomeUiState(dateLine = HomePresenter.dateLine(f.TODAY))

    fun error(): HomeUiState = HomeUiState(loading = false, error = HomeViewModel.LOAD_ERROR, dateLine = HomePresenter.dateLine(f.TODAY))

    /** Theme frame for IDE previews, with motion reduced so they settle. */
    @Composable
    fun Frame(dark: Boolean = false, content: @Composable () -> Unit) {
        CardMaxxingTheme(darkTheme = dark, reduceMotion = true) {
            Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) { content() }
        }
    }
}
