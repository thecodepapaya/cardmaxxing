package dev.thecodepapaya.cardmaxxing.ui.cards

import dev.thecodepapaya.cardmaxxing.core.parsing.detect.BankSenderList
import dev.thecodepapaya.cardmaxxing.ui.preview.FakeData
import dev.thecodepapaya.cardmaxxing.ui.preview.FakeUiSource
import dev.thecodepapaya.cardmaxxing.core.model.catalog.Issuer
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

    private fun build(catalog: CatalogSnapshot?, instruments: List<Instrument>, balances: List<BalanceEstimate> = FakeData.balances, bankSenders: BankSenderList = BankSenderList.EMPTY): CardsUiState =
        CardsPresenter.build(
            catalog, instruments, balances, now, today,
            events = FakeData.events, cycles = FakeData.cycles, entitlements = FakeData.entitlements.takeIf { catalog != null }, bankSenders = { bankSenders },
        )

    val loading = CardsUiState()
    val error = CardsUiState(loading = false, error = true)

    /** The standard fake data: one new card, two credit cards, one debit card, one account. */
    val populated: CardsUiState = build(FakeData.catalog, FakeData.instruments)

    /** Nothing detected yet (fresh install, no bank SMS). */
    val empty: CardsUiState = build(FakeData.catalog, emptyList(), emptyList())

    /** The catalog has not downloaded yet: names fall back to the kind; a new card can still be answered for. */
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

    // ----- Any bank, any card (P36) ---------------------------------------------------------------------------------

    /**
     * A card the user said is not listed ("Northwind Summit"), and has said no to every card now on offer: a card like
     * any other, under Credit cards with its bill and spending, and no row about it at the top.
     */
    val unlisted: CardsUiState = build(
        FakeData.catalog,
        FakeData.instruments + FakeUiSource.unlistedCard.copy(declinedProductIds = FakeData.catalog.products.map { it.id }),
    )

    /** The same card before that answer: the list has Northwind credit cards, so one quiet row asks about it. */
    val nowListed: CardsUiState = build(FakeData.catalog, FakeData.instruments + FakeUiSource.unlistedCard)

    /**
     * Two cards of banks the list does not have: one found in "TDWTRB" messages that still needs an answer, and
     * "Tidewater Harbour Debit", which the user typed in.
     */
    val unknownBanks: CardsUiState = build(FakeData.catalog, FakeData.instruments + FakeUiSource.cardFromMessages + FakeUiSource.typedBankCard)

    /** No list of cards on the phone, and only cards of banks nobody listed. Everything but benefits works. */
    val withoutList: CardsUiState = build(null, listOf(FakeUiSource.cardFromMessages, FakeUiSource.typedBankCard), emptyList())

    /** A fresh install with no list of cards and no cards: "Add a card" is still there. */
    val emptyWithoutList: CardsUiState = build(null, emptyList(), emptyList())

    /** The card found in "TDWTRB" messages, as "Which card is this?" opens for it. */
    val cardFromMessages: InstrumentRow get() = unknownBanks.newlyDetected.first { it.id == FakeUiSource.FROM_MESSAGES }

    /** That card with no list of cards on the phone. */
    val cardFromMessagesWithoutList: InstrumentRow get() = withoutList.newlyDetected.first { it.id == FakeUiSource.FROM_MESSAGES }

    // ----- The suggested bank (P76) ---------------------------------------------------------------------------------

    /** What the app ships about banks' headers, with one invented bank the list of cards does not have. */
    private val bankSenders = BankSenderList.read(BankSenderList.write(mapOf("tidewater-bank" to ("Tidewater" to listOf("TDWTRB"))), 2026_12_25))

    private fun foundIn(issuerId: String): InstrumentRow {
        val card = FakeData.instruments.first { it.id == FakeData.NEW_CARD }.copy(issuerId = issuerId)
        return build(FakeData.catalog, listOf(card), emptyList(), bankSenders).newlyDetected.single()
    }

    /** Found in messages from a bank with several credit cards on the list. */
    val suggestedSeveral: InstrumentRow get() = foundIn("nwb")

    /** Found in messages from a bank with one credit card on the list: it is already picked. */
    val suggestedOne: InstrumentRow get() = foundIn("lsb")

    /** Found in messages from a bank the app knows by its header and the list has no cards of. */
    val suggestedNoCards: InstrumentRow get() = foundIn("tidewater-bank")

    /**
     * A list of [banks] invented banks, the first with no cards and the rest with [cardsEach] (credit and debit by
     * turns), for pickers long enough to search. Names are made up from syllables; none is a real bank.
     */
    fun generatedCatalog(banks: Int, cardsEach: Int = 2): CatalogSnapshot {
        val base = FakeData.catalog.products.first()
        val issuers = (0 until banks).map { n ->
            val name = BANK_STARTS[n % BANK_STARTS.size] + BANK_ENDS[(n / BANK_STARTS.size) % BANK_ENDS.size] + if (n >= BANK_STARTS.size * BANK_ENDS.size) " ${n / (BANK_STARTS.size * BANK_ENDS.size) + 1}" else ""
            Issuer("gen${n.toString().padStart(3, '0')}", "$name Bank Ltd", name, null, citations = emptyList())
        }
        val products = issuers.drop(1).flatMap { issuer ->
            (0 until cardsEach).map { k ->
                val credit = k % 2 == 0
                val card = "${issuer.shortName} ${CARD_WORDS[k % CARD_WORDS.size]}${if (k >= CARD_WORDS.size) " ${k / CARD_WORDS.size + 1}" else ""} ${if (credit) "Credit" else "Debit"}"
                base.copy(
                    id = "${issuer.id}-$k", issuerId = issuer.id, name = "$card Card", shortName = card,
                    kind = if (credit) ProductKind.CREDIT else ProductKind.DEBIT, network = Network.entries[k % Network.entries.size],
                    upiCapable = false, status = ProductStatus.ACTIVE,
                )
            }
        }
        return FakeData.catalog.copy(issuers = issuers, products = products, benefitRules = emptyList(), cardProgrammes = emptyList(), senders = emptyList())
    }

    /** The banks of [generatedCatalog], as "Add a card" lists them. */
    fun generatedBanks(banks: Int, cardsEach: Int = 2): List<AddCardBank> = CardsPresenter.banks(generatedCatalog(banks, cardsEach))

    private val BANK_STARTS = listOf("Qua", "Zel", "Vor", "Mip", "Tov", "Yex", "Dru", "Fen", "Hob", "Jix")
    private val BANK_ENDS = listOf("dara", "lune", "mith", "rond", "sage", "tine")
    private val CARD_WORDS = listOf("Summit", "Harbour", "Meadow", "Lantern", "Compass", "Orchard", "Quarry", "Beacon")
}
