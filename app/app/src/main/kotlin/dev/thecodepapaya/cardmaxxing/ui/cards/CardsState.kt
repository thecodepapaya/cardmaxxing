package dev.thecodepapaya.cardmaxxing.ui.cards

import androidx.compose.runtime.Immutable
import dev.thecodepapaya.cardmaxxing.ui.common.Names
import dev.thecodepapaya.cardmaxxing.ui.format.Format
import dev.thecodepapaya.cardmaxxing.core.model.BalanceBasis
import dev.thecodepapaya.cardmaxxing.core.model.BalanceEstimate
import dev.thecodepapaya.cardmaxxing.core.model.Instrument
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentId
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentKind
import dev.thecodepapaya.cardmaxxing.core.model.catalog.CatalogSnapshot
import dev.thecodepapaya.cardmaxxing.core.model.catalog.Network
import dev.thecodepapaya.cardmaxxing.core.model.catalog.ProductKind
import dev.thecodepapaya.cardmaxxing.core.model.catalog.ProductStatus
import dev.thecodepapaya.cardmaxxing.core.model.serialization.INDIA
import java.time.Instant
import java.time.LocalDate

/** One catalog product a detected card can be mapped to. [sameIssuer] options are listed first, under the bank's name. */
@Immutable
data class ProductOption(
    val productId: String,
    val name: String,
    val detail: String,
    val sameIssuer: Boolean = false,
    /** [detail] without the issuer, for lists already grouped under the issuer's name (`RuPay · UPI`). */
    val shortDetail: String = detail,
)

/**
 * A balance as the Cards list shows it (D46, D47): the figure, what kind it is, and where it came from. An estimate
 * carries `≈` (drawn by MoneyText) and says so in [provenance]. Re-anchoring is never marked.
 */
@Immutable
data class BalanceUi(
    /** "Available limit", "Available balance", "Outstanding". */
    val label: String,
    /** `Format.money` string, without the `≈`. */
    val amount: String,
    /** "Observed 3 days ago" or "Last observed yesterday, 1 transaction since". */
    val provenance: String,
    val estimated: Boolean,
)

@Immutable
data class InstrumentRow(
    val id: InstrumentId,
    /** Full display name, ending in the masked digits (`Lakeshore Harbor Credit x7720`). */
    val name: String,
    val kind: InstrumentKind,
    val subtitle: String,
    /** Legacy one-line balance (`Available limit ₹1,85,500`); [balance] carries the parts and the provenance. */
    val headline: String?,
    val needsMapping: Boolean,
    val archived: Boolean,
    /** Catalog products this card can be mapped to: same issuer and kind first. Empty for bank accounts. */
    val mappingOptions: List<ProductOption>,
    /** [name] without the trailing digits, for rows whose leading glyph already shows them. */
    val title: String = name,
    /** Masked digits (4 for cards, 3 to 6 for accounts). */
    val last4: String = "",
    /** Issuer short name, when the catalog knows it. */
    val issuer: String? = null,
    /** Second line when there is no balance: issuer and network (`Lakeshore · Mastercard`); empty when unknown. */
    val detail: String = subtitle,
    val balance: BalanceUi? = null,
    /** Newly detected cards: when it was first seen (`21 Dec`). */
    val foundOn: String? = null,
    /** Newly detected cards: the caption under the name (`Found in SMS on 21 Dec`). */
    val foundCaption: String? = null,
)

/**
 * Cards screen state. [catalogReady] is false until the first catalog download; detected cards can then not be mapped
 * yet, and the screen says so instead of showing an empty picker.
 */
@Immutable
data class CardsUiState(
    val loading: Boolean = true,
    val newlyDetected: List<InstrumentRow> = emptyList(),
    val creditCards: List<InstrumentRow> = emptyList(),
    val debitCards: List<InstrumentRow> = emptyList(),
    val bankAccounts: List<InstrumentRow> = emptyList(),
    val archived: List<InstrumentRow> = emptyList(),
    val catalogReady: Boolean = true,
    /** Loading the data failed; the screen offers a retry. Nothing on the phone is lost. */
    val error: Boolean = false,
    /** Under the title: "4 cards · 1 account". Null when there is nothing. */
    val summary: String? = null,
) {
    /** No instruments at all, hidden ones included. */
    val isEmpty: Boolean
        get() = newlyDetected.isEmpty() && creditCards.isEmpty() && debitCards.isEmpty() && bankAccounts.isEmpty() && archived.isEmpty()

    /** Every row by id, for the mapping sheet to find its card after a recomposition or a configuration change. */
    fun find(id: String): InstrumentRow? =
        newlyDetected.firstOrNull { it.id.value == id }
            ?: creditCards.firstOrNull { it.id.value == id }
            ?: debitCards.firstOrNull { it.id.value == id }
            ?: bankAccounts.firstOrNull { it.id.value == id }
            ?: archived.firstOrNull { it.id.value == id }
}

object CardsPresenter {

    /** Products for mapping a card: same issuer and kind first (active before discontinued), then same kind elsewhere. */
    fun mappingOptions(i: Instrument, catalog: CatalogSnapshot?): List<ProductOption> {
        if (!i.isCard || catalog == null) return emptyList()
        val wanted = if (i.kind == InstrumentKind.CREDIT_CARD) ProductKind.CREDIT else ProductKind.DEBIT
        val issuers = catalog.issuers.associateBy { it.id }
        return catalog.products.filter { it.kind == wanted }
            .sortedWith(compareBy({ it.issuerId != i.issuerId }, { it.status != ProductStatus.ACTIVE }, { it.name }))
            .map { p ->
                val rest = listOfNotNull(
                    networkName(p.network),
                    "UPI".takeIf { p.upiCapable },
                    "discontinued".takeIf { p.status == ProductStatus.DISCONTINUED },
                )
                val detail = (listOfNotNull(issuers[p.issuerId]?.shortName) + rest).joinToString(" · ")
                ProductOption(p.id, p.shortName, detail, sameIssuer = i.issuerId != null && p.issuerId == i.issuerId, shortDetail = rest.joinToString(" · "))
            }
    }

    fun networkName(n: Network): String = when (n) {
        Network.VISA -> "Visa"
        Network.MASTERCARD -> "Mastercard"
        Network.RUPAY -> "RuPay"
        Network.AMEX -> "Amex"
        Network.DINERS -> "Diners Club"
    }

    /** "Observed 2 h ago" or "Last observed yesterday, 1 transaction since" (D46); never a correction (D47). */
    fun balance(b: BalanceEstimate, now: Instant): BalanceUi = BalanceUi(
        label = Format.balanceKind(b.anchor.kind),
        amount = Format.money(b.amount),
        provenance = Format.balanceProvenance(b.basis, b.eventsApplied, b.anchor.observedAt, now),
        estimated = b.basis == BalanceBasis.ESTIMATED,
    )

    /** "4 cards · 1 account" (new cards count as cards); null when there is nothing to count. */
    fun summary(cards: Int, accounts: Int): String? {
        fun n(count: Int, one: String, many: String) = if (count == 0) null else "$count ${if (count == 1) one else many}"
        val parts = listOfNotNull(n(cards, "card", "cards"), n(accounts, "account", "accounts"))
        return parts.takeIf { it.isNotEmpty() }?.joinToString(" · ")
    }

    fun build(
        catalog: CatalogSnapshot?,
        instruments: List<Instrument>,
        balances: List<BalanceEstimate>,
        now: Instant,
        today: LocalDate,
    ): CardsUiState {
        val names = Names(catalog, instruments)
        val balanceBy = balances.groupBy { it.anchor.instrumentId }
        fun row(i: Instrument): InstrumentRow {
            val b = balanceBy[i.id]?.minByOrNull { it.anchor.kind }
            val needs = i.isCard && i.productId == null && !i.archived
            val issuer = names.issuerName(i)
            val foundOn = Format.date(i.discoveredAt.atZone(INDIA).toLocalDate(), today)
            val subtitle = buildList {
                add(Format.instrumentKind(i.kind))
                issuer?.let(::add)
                if (needs) add("detected $foundOn")
            }.joinToString(" · ")
            val product = names.product(i.productId)
            // Without a catalog the name already says only the kind; repeating it would read "Credit card / Credit card".
            val detail = when {
                product != null -> listOfNotNull(issuer, networkName(product.network)).joinToString(" · ")
                issuer != null && i.kind != InstrumentKind.BANK_ACCOUNT -> issuer
                else -> ""
            }
            val name = names.of(i)
            return InstrumentRow(
                id = i.id,
                name = name,
                kind = i.kind,
                subtitle = subtitle,
                headline = b?.let { Format.balanceKind(it.anchor.kind) + " " + Format.money(it.amount) },
                needsMapping = needs,
                archived = i.archived,
                mappingOptions = if (needs) mappingOptions(i, catalog) else emptyList(),
                title = names.full(i),
                last4 = i.last4,
                issuer = issuer,
                detail = detail,
                balance = b?.let { balance(it, now) },
                foundOn = foundOn.takeIf { needs },
                foundCaption = "Found in SMS on $foundOn".takeIf { needs },
            )
        }
        val sorted = instruments.sortedWith(compareBy({ names.of(it) }, { it.id.value }))
        val live = sorted.filterNot { it.archived }
        val newly = live.filter { it.isCard && it.productId == null }.map(::row)
        val credit = live.filter { it.kind == InstrumentKind.CREDIT_CARD && it.productId != null }.map(::row)
        val debit = live.filter { it.kind == InstrumentKind.DEBIT_CARD && it.productId != null }.map(::row)
        val accounts = live.filter { it.kind == InstrumentKind.BANK_ACCOUNT }.map(::row)
        return CardsUiState(
            loading = false,
            newlyDetected = newly,
            creditCards = credit,
            debitCards = debit,
            bankAccounts = accounts,
            archived = sorted.filter { it.archived }.map(::row),
            catalogReady = catalog != null,
            summary = summary(credit.size + debit.size + newly.size, accounts.size),
        )
    }
}
