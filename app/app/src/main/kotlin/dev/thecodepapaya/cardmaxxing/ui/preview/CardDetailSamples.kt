package dev.thecodepapaya.cardmaxxing.ui.preview

import dev.thecodepapaya.cardmaxxing.core.model.EntitlementState
import dev.thecodepapaya.cardmaxxing.core.model.catalog.CatalogSnapshot
import dev.thecodepapaya.cardmaxxing.core.model.catalog.NotEarned
import dev.thecodepapaya.cardmaxxing.core.model.catalog.SpendCategory
import dev.thecodepapaya.cardmaxxing.ui.carddetail.CardActivityPresenter
import dev.thecodepapaya.cardmaxxing.ui.carddetail.CardActivityUiState
import dev.thecodepapaya.cardmaxxing.ui.carddetail.CardDetailPresenter
import dev.thecodepapaya.cardmaxxing.ui.carddetail.CardDetailUiState
import dev.thecodepapaya.cardmaxxing.core.model.Event
import dev.thecodepapaya.cardmaxxing.core.model.EventId
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentId
import dev.thecodepapaya.cardmaxxing.core.model.OwnTransfer
import dev.thecodepapaya.cardmaxxing.core.model.Paise
import dev.thecodepapaya.cardmaxxing.core.model.Rail
import dev.thecodepapaya.cardmaxxing.core.model.Refund
import dev.thecodepapaya.cardmaxxing.core.model.Spend
import java.time.Instant
import java.time.LocalDate

/**
 * Card detail states for previews and screenshots, all built by the real presenter from [FakeData] (synthetic issuers,
 * cards and merchants; no personal data).
 */
object CardDetailSamples {
    internal fun build(
        id: InstrumentId,
        catalog: CatalogSnapshot = FakeData.catalog,
        events: List<Event> = FakeData.events,
        today: LocalDate = FakeData.TODAY,
        entitlements: EntitlementState = FakeData.entitlements,
    ): CardDetailUiState = CardDetailPresenter.build(
        id,
        catalog,
        FakeData.instruments,
        events,
        FakeData.balances,
        FakeData.cycles,
        entitlements,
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

    /** Bank account: estimated balance, no benefits section, a card bill paid from it. */
    val account: CardDetailUiState get() = build(FakeData.SAVINGS, events = FakeData.events + billPaid)

    /** A payment from [account] of which the card got the same amount: an own transfer, wrongly joined, as the payee shows. */
    val billPaid = OwnTransfer(
        EventId("sms:u2:0"), FakeData.SAVINGS, Instant.parse("2026-12-18T03:59:00Z"), FakeData.events.first().source,
        Paise(1_000_000), Rail.BANK_TRANSFER, null, to = FakeData.AURORA, paidTo = "SAMPLE PAINTERS",
    )

    /** The same payment once the user said that it was a spend. */
    val saidSpend = Spend(
        billPaid.id, billPaid.instrumentId, billPaid.occurredAt, billPaid.source, billPaid.amount, billPaid.rail,
        "SAMPLE PAINTERS", "sample painters", null, null, null, saidNotTo = billPaid.to,
    )
    /**
     * About two years of invented activity on [FakeData.SAVINGS], one event every 8 days: shops, refunds, and a transfer to the
     * user's own card every 15th time, most of them older than what "Recent activity" shows.
     */
    fun longHistory(count: Int = 90): List<Event> = List(count) { n ->
        val at = Instant.parse("2026-12-20T06:30:00Z").minusSeconds(n * 8L * 86_400)
        val id = EventId("sms:h$n:0")
        val amount = Paise(12_500L + n * 7_300L)
        when {
            n % 15 == 5 -> OwnTransfer(id, FakeData.SAVINGS, at, billPaid.source, amount, Rail.BANK_TRANSFER, null, to = FakeData.AURORA, paidTo = "SAMPLE PAINTERS")
            n % 11 == 7 -> Refund(id, FakeData.SAVINGS, at, billPaid.source, amount, Rail.UPI, "CORNER MART", "corner mart", "groceries", null, null, false, null)
            else -> listOf("CORNER MART", "SAMPLE PAINTERS", "STREAMBOX.COM")[n % 3].let { Spend(id, FakeData.SAVINGS, at, billPaid.source, amount, Rail.UPI, it, it.lowercase(), null, null, null) }
        }
    }

    internal fun activityOf(id: InstrumentId, events: List<Event>): CardActivityUiState =
        CardActivityPresenter.build(id, FakeData.catalog, FakeData.instruments, events, FakeData.TODAY)

    /** "All activity" of the account. */
    val activity: CardActivityUiState get() = activityOf(FakeData.SAVINGS, FakeData.events + billPaid + longHistory())

    /** [account] with more than "Recent activity" shows, so it offers "See all". */
    val accountLong: CardDetailUiState get() = build(FakeData.SAVINGS, events = FakeData.events + billPaid + longHistory())

    val accountSaidSpend: CardDetailUiState get() = build(FakeData.SAVINGS, events = FakeData.events + saidSpend)

    /** A newly found card: product not chosen, statement day unknown, no activity yet. */
    val unmapped: CardDetailUiState get() = build(FakeData.NEW_CARD)

    /** Payments in other currencies: one estimated, one with no rate, one whose rupees the user typed. */
    val abroad: CardDetailUiState get() = build(FakeData.HARBOR, events = FakeData.events + SpendFakeData.estimated + SpendFakeData.abroad.drop(2))

    /** What the bank says the whole card earns nothing on: categories, some with the codes it names, and codes of no category. */
    val notEarned: CardDetailUiState get() = build(FakeData.HARBOR, catalog = earningNothingOn("lsb-harbor-credit"))

    /** The same for a card with no benefit on the list. */
    val notEarnedNoBenefits: CardDetailUiState get() = build(
        FakeData.HARBOR,
        catalog = earningNothingOn("lsb-harbor-credit").copy(benefitRules = emptyList()),
        entitlements = FakeData.entitlements.copy(entitlements = emptyList(), totals = emptyList()),
    )

    private fun earningNothingOn(product: String): CatalogSnapshot = FakeData.catalog.copy(
        spendCategories = FakeData.catalog.spendCategories + listOf(SpendCategory("fuel", "Fuel"), SpendCategory("rent", "Rent"), SpendCategory("wallet_load", "Wallet load")),
        products = FakeData.catalog.products.map {
            if (it.id == product) it.copy(notEarned = NotEarned(listOf("fuel", "rent", "wallet_load"), listOf("4829", "5541", "5542", "6513"), emptyList())) else it
        },
    )

    val loading = CardDetailUiState(id = FakeData.AURORA)
    val error = CardDetailUiState(loading = false, error = true, id = FakeData.AURORA)
    val notFound = CardDetailUiState(loading = false, notFound = true, id = InstrumentId("gone"))
}
