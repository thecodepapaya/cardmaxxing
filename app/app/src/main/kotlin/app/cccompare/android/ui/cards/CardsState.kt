package app.cccompare.android.ui.cards

import app.cccompare.android.ui.common.Names
import app.cccompare.android.ui.format.Format
import app.cccompare.core.model.BalanceEstimate
import app.cccompare.core.model.Instrument
import app.cccompare.core.model.InstrumentId
import app.cccompare.core.model.InstrumentKind
import app.cccompare.core.model.catalog.CatalogSnapshot
import app.cccompare.core.model.catalog.ProductKind
import app.cccompare.core.model.catalog.ProductStatus
import java.time.Instant
import java.time.LocalDate

data class ProductOption(val productId: String, val name: String, val detail: String)

data class InstrumentRow(
    val id: InstrumentId,
    val name: String,
    val kind: InstrumentKind,
    val subtitle: String,
    val headline: String?,
    val needsMapping: Boolean,
    val archived: Boolean,
    /** Catalog products this card can be mapped to: same issuer and kind first. Empty for bank accounts. */
    val mappingOptions: List<ProductOption>,
)

data class CardsUiState(
    val loading: Boolean = true,
    val newlyDetected: List<InstrumentRow> = emptyList(),
    val creditCards: List<InstrumentRow> = emptyList(),
    val debitCards: List<InstrumentRow> = emptyList(),
    val bankAccounts: List<InstrumentRow> = emptyList(),
    val archived: List<InstrumentRow> = emptyList(),
)

object CardsPresenter {

    /** Products for mapping a card: same issuer and kind first (active before discontinued), then same kind elsewhere. */
    fun mappingOptions(i: Instrument, catalog: CatalogSnapshot?): List<ProductOption> {
        if (!i.isCard || catalog == null) return emptyList()
        val wanted = if (i.kind == InstrumentKind.CREDIT_CARD) ProductKind.CREDIT else ProductKind.DEBIT
        val issuers = catalog.issuers.associateBy { it.id }
        return catalog.products.filter { it.kind == wanted }
            .sortedWith(compareBy({ it.issuerId != i.issuerId }, { it.status != ProductStatus.ACTIVE }, { it.name }))
            .map { p ->
                val detail = listOfNotNull(
                    issuers[p.issuerId]?.shortName,
                    p.network.name.lowercase().replaceFirstChar { it.uppercase() },
                    "UPI".takeIf { p.upiCapable },
                    "discontinued".takeIf { p.status == ProductStatus.DISCONTINUED },
                ).joinToString(" · ")
                ProductOption(p.id, p.shortName, detail)
            }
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
            val subtitle = buildList {
                add(Format.instrumentKind(i.kind))
                names.issuerName(i)?.let(::add)
                if (needs) add("detected " + Format.date(i.discoveredAt.atZone(app.cccompare.core.model.serialization.INDIA).toLocalDate(), today))
            }.joinToString(" · ")
            return InstrumentRow(
                id = i.id,
                name = names.of(i),
                kind = i.kind,
                subtitle = subtitle,
                headline = b?.let { Format.balanceKind(it.anchor.kind) + " " + Format.money(it.amount) },
                needsMapping = needs,
                archived = i.archived,
                mappingOptions = if (needs) mappingOptions(i, catalog) else emptyList(),
            )
        }
        val sorted = instruments.sortedWith(compareBy({ names.of(it) }, { it.id.value }))
        val live = sorted.filterNot { it.archived }
        return CardsUiState(
            loading = false,
            newlyDetected = live.filter { it.isCard && it.productId == null }.map(::row),
            creditCards = live.filter { it.kind == InstrumentKind.CREDIT_CARD && it.productId != null }.map(::row),
            debitCards = live.filter { it.kind == InstrumentKind.DEBIT_CARD && it.productId != null }.map(::row),
            bankAccounts = live.filter { it.kind == InstrumentKind.BANK_ACCOUNT }.map(::row),
            archived = sorted.filter { it.archived }.map(::row),
        )
    }
}
