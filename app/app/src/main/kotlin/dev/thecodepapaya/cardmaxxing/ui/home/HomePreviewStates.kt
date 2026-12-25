package dev.thecodepapaya.cardmaxxing.ui.home

import dev.thecodepapaya.cardmaxxing.ui.design.ReadingUi
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import dev.thecodepapaya.cardmaxxing.theme.CardMaxxingTheme
import dev.thecodepapaya.cardmaxxing.core.model.EventId
import dev.thecodepapaya.cardmaxxing.core.model.Spend
import dev.thecodepapaya.cardmaxxing.ui.preview.FakeData
import dev.thecodepapaya.cardmaxxing.ui.preview.SpendFakeData
import dev.thecodepapaya.cardmaxxing.ui.preview.FakeUiSource
import dev.thecodepapaya.cardmaxxing.ui.source.nowListedOffers

/**
 * Home in each of its states, built from the synthetic [FakeData] through the real presenter, for previews and the
 * screenshot test. No personal data: every bank, card and amount is invented.
 */
object HomePreviewStates {
    private val f = FakeData

    /** Payments in other currencies, two of them not in rupees yet. */
    fun abroad(): HomeUiState =
        HomePresenter.build(f.catalog, f.instruments, f.events + SpendFakeData.abroad, f.cycles, f.entitlements, 0, f.TODAY)

    /** Everything at once: benefits by card, a new card, review items, a gate in progress and a bill. */
    fun populated(): HomeUiState =
        HomePresenter.build(f.catalog, f.instruments, f.events, f.cycles, f.entitlements, f.review.size, f.TODAY, notCounted = f.review.size)

    /** A settled day: every card matched, nothing to review. */
    fun settled(): HomeUiState =
        HomePresenter.build(f.catalog, f.instruments.filterNot { it.id == f.NEW_CARD }, f.events, f.cycles, f.entitlements, 0, f.TODAY)

    /** Bills that need acting on: one past its date, one due in two days. Dates and wording as the presenter writes them. */
    fun overdue(): HomeUiState = settled().let { s ->
        val aurora = s.dues.first()
        val harbor = aurora.copy(instrumentId = f.HARBOR, instrumentName = "Harbor Credit ending\u00A07720", shortName = "Harbor\u00A0··7720", amount = "₹4,500", minimumDue = "₹225", minimumPaid = false)
        s.copy(
            dues = listOf(
                HomePresenter.redate(aurora, f.TODAY.minusDays(2), f.TODAY),
                HomePresenter.redate(harbor, f.TODAY.plusDays(2), f.TODAY),
            ),
            laterBills = emptyList(),
        )
    }

    /** Three weeks before the bill the app expects on Harbor, with Aurora's bill still open. */
    fun expectedBill(): HomeUiState = settled().let { s ->
        val soon = HomePresenter.redate(s.dues.first(), f.TODAY.plusDays(20), f.TODAY)
        s.copy(
            laterBills = listOf(
                soon.copy(
                    instrumentId = f.HARBOR, instrumentName = "Harbor Credit ending\u00A07720", shortName = "Harbor\u00A0··7720",
                    whenText = "around " + soon.dueDateText, amount = "₹4,500", minimumDue = null, minimumPaid = false, predicted = true,
                ),
            ),
        )
    }

    /** A card added by hand on a phone that gives no SMS access: its benefits are all there is to show. */
    fun handAdded(): HomeUiState {
        val aurora = f.entitlements.entitlements.filter { it.instrumentId == f.AURORA }
        val totals = f.entitlements.totals.map { t ->
            t.contributions.filter { it.instrumentId == f.AURORA }.let { c -> t.copy(available = c.sumOf { it.available }, contributions = c) }
        }
        return HomePresenter.build(
            f.catalog, f.instruments.filter { it.id == f.AURORA }, emptyList(), emptyList(),
            f.entitlements.copy(entitlements = aurora, totals = totals), 0, f.TODAY,
        )
    }

    /** Every card matched and nothing due. */
    fun nothingDue(): HomeUiState = settled().copy(dues = emptyList(), laterBills = emptyList())

    /** First launch: the catalog is installed but no card or account has been seen yet. */
    fun empty(): HomeUiState =
        HomePresenter.build(f.catalog, emptyList(), emptyList(), emptyList(), null, 0, f.TODAY)

    /** Cards known from SMS, but the catalog has not downloaded yet, so no benefits can be counted. */
    fun catalogPending(): HomeUiState =
        HomePresenter.build(null, f.instruments, f.events, f.cycles, null, 0, f.TODAY)

    /** Catalog installed and cards seen, but none matched to a product, so there are no benefit totals. */
    fun noBenefits(): HomeUiState =
        HomePresenter.build(f.catalog, f.instruments.map { it.copy(productId = null) }, f.events, f.cycles, null, 0, f.TODAY)

    private val settledCards get() = f.instruments.filterNot { it.id == f.NEW_CARD }

    /** Spending on [FakeUiSource.unlistedCard], so a card the list does not have is seen to count like any other. */
    private val unlistedSpends get() = f.events.filterIsInstance<Spend>().filter { it.instrumentId == f.AURORA }
        .map { it.copy(id = EventId("unlisted-" + it.id.value), instrumentId = FakeUiSource.UNLISTED) }

    /**
     * Every card answered, none on the list of cards (one of a listed bank, one of a bank the user typed): spending
     * shows, and there is no benefits section and nothing to finish.
     */
    fun unlistedOnly(): HomeUiState {
        val cards = listOf(FakeUiSource.unlistedCard, FakeUiSource.typedBankCard)
        return HomePresenter.build(f.catalog, cards, unlistedSpends, emptyList(), null, 0, f.TODAY)
    }

    /** The list of cards has cards of the bank of a card the user said is not listed: one quiet row offers them. */
    fun nowListed(): HomeUiState {
        val cards = settledCards + FakeUiSource.unlistedCard
        return HomePresenter.build(f.catalog, cards, f.events, f.cycles, f.entitlements, 0, f.TODAY, offers = nowListedOffers(cards, f.catalog))
    }

    /** Listed cards beside two of banks the list does not have: one found in messages (it needs an answer), one typed. */
    fun unknownBanks(): HomeUiState {
        val cards = settledCards + FakeUiSource.cardFromMessages + FakeUiSource.typedBankCard
        return HomePresenter.build(f.catalog, cards, f.events, f.cycles, f.entitlements, 0, f.TODAY)
    }

    /** No list of cards on the phone and only cards of banks nobody listed: spending shows, benefits wait. */
    fun withoutCatalog(): HomeUiState = HomePresenter.build(
        null, listOf(FakeUiSource.cardFromMessages, FakeUiSource.typedBankCard),
        unlistedSpends.map { it.copy(instrumentId = FakeUiSource.FROM_MESSAGES) }, emptyList(), null, 0, f.TODAY,
    )

    /** First launch while past messages are still being read and no card has been found yet. */
    fun reading(): HomeUiState = empty().copy(readingMessages = true)

    /** The same, with the messages counted: a third read. */
    fun readingCounted(): HomeUiState = reading().copy(reading = ReadingUi.of(1_240, 3_800))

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
