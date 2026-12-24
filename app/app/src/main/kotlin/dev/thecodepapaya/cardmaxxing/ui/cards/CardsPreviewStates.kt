package dev.thecodepapaya.cardmaxxing.ui.cards

import dev.thecodepapaya.cardmaxxing.ui.preview.FakeData
import dev.thecodepapaya.cardmaxxing.core.model.BalanceAnchor
import dev.thecodepapaya.cardmaxxing.core.model.BalanceBasis
import dev.thecodepapaya.cardmaxxing.core.model.BalanceEstimate
import dev.thecodepapaya.cardmaxxing.core.model.BalanceKind
import dev.thecodepapaya.cardmaxxing.core.model.EventId
import dev.thecodepapaya.cardmaxxing.core.model.Instrument
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentId
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentKind
import dev.thecodepapaya.cardmaxxing.core.model.Paise
import dev.thecodepapaya.cardmaxxing.core.model.catalog.CatalogSnapshot
import dev.thecodepapaya.cardmaxxing.core.model.catalog.Network
import dev.thecodepapaya.cardmaxxing.core.model.catalog.ProductKind
import dev.thecodepapaya.cardmaxxing.core.model.catalog.ProductStatus
import java.time.Instant

/**
 * Cards screen states for previews and screenshot tests, built through [CardsPresenter] from [FakeData] so they
 * look exactly like the real thing. Every bank, card and digit is invented.
 */
object CardsPreviewStates {
    private val now = FakeData.NOW
    private val today = FakeData.TODAY

    private fun build(catalog: CatalogSnapshot?, instruments: List<Instrument>, balances: List<BalanceEstimate> = FakeData.balances): CardsUiState =
        CardsPresenter.build(
            catalog, instruments, balances, now, today,
            events = FakeData.events, cycles = FakeData.cycles, entitlements = FakeData.entitlements.takeIf { catalog != null },
        )

    val loading = CardsUiState()
    val error = CardsUiState(loading = false, error = true)

    /** The standard fake data: one new card, two credit cards, one debit card, one account. */
    val populated: CardsUiState = build(FakeData.catalog, FakeData.instruments)

    /** Nothing detected yet (fresh install, no bank SMS). */
    val empty: CardsUiState = build(FakeData.catalog, emptyList(), emptyList())

    /** The catalog has not downloaded yet: names fall back to the kind, and new cards cannot be mapped. */
    val noCatalog: CardsUiState = build(null, FakeData.instruments)

    /** First SMS read, nothing mapped yet: only the found card. */
    val onlyNew: CardsUiState = build(FakeData.catalog, FakeData.instruments.filter { it.id == FakeData.NEW_CARD }, emptyList())

    private val LAKESHORE_DEBIT = InstrumentId("card-ld")
    private val OLD_CARD = InstrumentId("card-old")

    /** A longer catalog, so the picker shows grouping and search. */
    val bigCatalog = FakeData.catalog.let { c ->
        val base = c.products.first()
        fun p(id: String, issuer: String, name: String, kind: ProductKind, network: Network, upi: Boolean = false, discontinued: Boolean = false) =
            base.copy(id = id, issuerId = issuer, name = "$name Card", shortName = name, kind = kind, network = network, upiCapable = upi,
                status = if (discontinued) ProductStatus.DISCONTINUED else ProductStatus.ACTIVE)
        c.copy(
            products = c.products + listOf(
                p("nwb-zenith-credit", "nwb", "Northwind Zenith Signature", ProductKind.CREDIT, Network.VISA),
                p("nwb-classic-credit", "nwb", "Northwind Classic", ProductKind.CREDIT, Network.MASTERCARD, discontinued = true),
                p("lsb-tide-credit", "lsb", "Lakeshore Tide Rewards", ProductKind.CREDIT, Network.RUPAY, upi = true),
                p("mrb-atlas-credit", "mrb", "Meridian Atlas Travel", ProductKind.CREDIT, Network.AMEX),
                p("mrb-orbit-credit", "mrb", "Meridian Orbit Cashback", ProductKind.CREDIT, Network.VISA),
                p("lsb-anchor-debit", "lsb", "Lakeshore Anchor Debit", ProductKind.DEBIT, Network.RUPAY),
            ),
        )
    }

    private val extraInstruments = FakeData.instruments.first().let { base ->
        listOf(
            base.copy(id = LAKESHORE_DEBIT, kind = InstrumentKind.DEBIT_CARD, issuerId = "lsb", last4 = "3310", productId = null,
                discoveredAt = Instant.parse("2026-12-22T09:15:00Z")),
            base.copy(id = OLD_CARD, kind = InstrumentKind.CREDIT_CARD, issuerId = "nwb", last4 = "1188", productId = "nwb-classic-credit", archived = true),
        )
    }

    private val extraBalances = listOf(
        BalanceEstimate(
            BalanceAnchor(FakeData.AURORA, BalanceKind.AVAILABLE_CREDIT_LIMIT, Paise(21_400_000), Instant.parse("2026-12-14T09:40:00Z"), EventId("sms:a2:0")),
            Paise(20_890_150), BalanceBasis.ESTIMATED, 2,
        ),
        BalanceEstimate(
            BalanceAnchor(FakeData.COMPASS, BalanceKind.AVAILABLE_BALANCE, Paise(4_211_000), Instant.parse("2026-12-23T04:05:00Z"), EventId("sms:d1:0")),
            Paise(4_211_000), BalanceBasis.OBSERVED, 0,
        ),
    )

    /** Everything at once: two new cards, balances observed and estimated, a hidden card. */
    val busy: CardsUiState = build(bigCatalog, FakeData.instruments + extraInstruments, FakeData.balances + extraBalances)

    /** [populated] after its new card was set up as a Pulse UPI: the card now sits under Credit cards. */
    val populatedMapped: CardsUiState = build(
        FakeData.catalog,
        FakeData.instruments.map { if (it.id == FakeData.NEW_CARD) it.copy(productId = "nwb-pulse-upi-credit") else it },
    )

    /** The end of [busy]'s list (accounts and hidden), for screenshots that cannot scroll. */
    val busyBottom: CardsUiState get() = busy.copy(newlyDetected = emptyList(), creditCards = emptyList(), debitCards = emptyList())

    /** The new credit card of [busy], with a long list to choose from. */
    val newCard: InstrumentRow get() = busy.newlyDetected.first { it.id == FakeData.NEW_CARD }

    /** The new card of [noCatalog]: nothing to choose from yet. */
    val newCardNoCatalog: InstrumentRow get() = noCatalog.newlyDetected.first()
}
