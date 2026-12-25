package dev.thecodepapaya.cardmaxxing.ui.preview

import dev.thecodepapaya.cardmaxxing.ui.carddetail.CardDetailPresenter
import dev.thecodepapaya.cardmaxxing.ui.carddetail.CardDetailUiState
import dev.thecodepapaya.cardmaxxing.core.model.EventId
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentId
import java.time.LocalDate

/**
 * Card detail states for previews and screenshots, all built by the real presenter from [FakeData] (synthetic issuers,
 * cards and merchants; no personal data).
 */
object CardDetailSamples {
    internal fun build(
        id: InstrumentId,
        catalog: Boolean = true,
        events: List<dev.thecodepapaya.cardmaxxing.core.model.Event> = FakeData.events,
        today: LocalDate = FakeData.TODAY,
    ): CardDetailUiState = CardDetailPresenter.build(
        id,
        if (catalog) FakeData.catalog else null,
        FakeData.instruments,
        events,
        FakeData.balances,
        FakeData.cycles,
        if (catalog) FakeData.entitlements else null,
        today.atStartOfDay(java.time.ZoneOffset.ofHoursMinutes(5, 30)).toInstant().plusSeconds(12 * 3600),
        today,
    )

    /** Credit card with a stated bill due today, minimum paid, an available lounge benefit and recent activity. */
    val credit: CardDetailUiState get() = build(FakeData.AURORA)

    /** Credit card on an estimated cycle: expected bill, limit from the bank, one unlocked and one locked spend gate. */
    val estimated: CardDetailUiState get() = build(FakeData.HARBOR)

    /** The Aurora bill with its payment removed, three days after the due date. */
    val overdue: CardDetailUiState get() = build(
        FakeData.AURORA,
        events = FakeData.events.filterNot { it.id == EventId("sms:a4:0") },
        today = LocalDate.of(2026, 12, 26),
    )

    /** Debit card: month spend, a lounge visit unlocked by last month's spend. */
    val debit: CardDetailUiState get() = build(FakeData.COMPASS)

    /** Bank account: estimated balance, no benefits section. */
    val account: CardDetailUiState get() = build(FakeData.SAVINGS)

    /** A newly found card: product not chosen, statement day unknown, no activity yet. */
    val unmapped: CardDetailUiState get() = build(FakeData.NEW_CARD)

    /** First launch before the catalog has downloaded: names and benefits unknown, spend already tracked. */
    val catalogMissing: CardDetailUiState get() = build(FakeData.AURORA, catalog = false)

    /** Payments in other currencies: one not in rupees yet, one whose rupees the user typed. */
    val abroad: CardDetailUiState get() = build(FakeData.HARBOR, events = FakeData.events + SpendFakeData.abroad)

    val loading = CardDetailUiState(id = FakeData.AURORA)
    val error = CardDetailUiState(loading = false, error = true, id = FakeData.AURORA)
    val notFound = CardDetailUiState(loading = false, notFound = true, id = InstrumentId("gone"))
}
