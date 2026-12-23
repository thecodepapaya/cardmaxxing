package app.cccompare.android.ui.spend

import app.cccompare.android.ui.common.Ledger
import app.cccompare.android.ui.common.Names
import app.cccompare.android.ui.format.Format
import app.cccompare.core.model.DateWindow
import app.cccompare.core.model.Event
import app.cccompare.core.model.Instrument
import app.cccompare.core.model.InstrumentId
import app.cccompare.core.model.Paise
import app.cccompare.core.model.Rail
import app.cccompare.core.model.Refund
import app.cccompare.core.model.Spend
import app.cccompare.core.model.catalog.CatalogSnapshot
import java.time.LocalDate
import java.time.YearMonth

enum class SpendPeriod(val label: String) {
    THIS_MONTH("This month"),
    LAST_MONTH("Last month"),
    LAST_3_MONTHS("Last 3 months"),
    THIS_YEAR("This year"),
    ;

    fun window(today: LocalDate): DateWindow {
        val ym = YearMonth.from(today)
        return when (this) {
            THIS_MONTH -> DateWindow(ym.atDay(1), ym.atEndOfMonth())
            LAST_MONTH -> ym.minusMonths(1).let { DateWindow(it.atDay(1), it.atEndOfMonth()) }
            LAST_3_MONTHS -> DateWindow(ym.minusMonths(2).atDay(1), ym.atEndOfMonth())
            THIS_YEAR -> DateWindow(LocalDate.of(today.year, 1, 1), LocalDate.of(today.year, 12, 31))
        }
    }
}

data class SpendFilters(
    val period: SpendPeriod = SpendPeriod.THIS_MONTH,
    /** Null = every instrument. */
    val instrumentId: InstrumentId? = null,
    /** Null = every rail. */
    val rail: Rail? = null,
)

data class AmountRow(val key: String, val label: String, val amount: String, val fraction: Float)

data class SpendTxn(val title: String, val subtitle: String, val amount: String, val refund: Boolean)

data class SpendUiState(
    val loading: Boolean = true,
    val filters: SpendFilters = SpendFilters(),
    val window: String = "",
    val instrumentChoices: List<Pair<InstrumentId, String>> = emptyList(),
    val total: String = Format.money(Paise.ZERO),
    val count: Int = 0,
    val byCard: List<AmountRow> = emptyList(),
    val byRail: List<AmountRow> = emptyList(),
    val byCategory: List<AmountRow> = emptyList(),
    val transactions: List<SpendTxn> = emptyList(),
)

object SpendPresenter {

    private fun rows(map: Map<String, Long>, label: (String) -> String): List<AmountRow> {
        val positive = map.filterValues { it > 0 }
        val max = positive.values.maxOrNull() ?: return emptyList()
        return positive.entries.sortedWith(compareByDescending<Map.Entry<String, Long>> { it.value }.thenBy { it.key })
            .map { AmountRow(it.key, label(it.key), Format.money(Paise(it.value)), (it.value.toDouble() / max).toFloat()) }
    }

    /**
     * Net spend (spends minus refunds, each group floored at zero for display) for the filters. Only Spend and Refund
     * count; payments, fees and EMI conversions are not spend. UPI is a rail like any other, so UPI on a credit card
     * counts under that card and under UPI (D35).
     */
    fun build(catalog: CatalogSnapshot?, instruments: List<Instrument>, events: List<Event>, filters: SpendFilters, today: LocalDate): SpendUiState {
        val names = Names(catalog, instruments)
        val w = filters.period.window(today)
        val categories = catalog?.spendCategories?.associate { it.id to it.name }.orEmpty()

        val selected = events.filter { e ->
            (e is Spend || e is Refund) &&
                Ledger.inWindow(e, filters.instrumentId, w, today) &&
                (filters.rail == null || railOf(e) == filters.rail)
        }
        fun signed(e: Event): Long = when (e) { is Spend -> e.amount.value; is Refund -> -e.amount.value; else -> 0 }

        val byCard = selected.groupBy { it.instrumentId.value }.mapValues { (_, es) -> es.sumOf(::signed) }
        val byRail = selected.groupBy { railOf(it)!!.name }.mapValues { (_, es) -> es.sumOf(::signed) }
        val byCat = selected.groupBy { categoryOf(it) ?: "" }.mapValues { (_, es) -> es.sumOf(::signed) }
        val net = maxOf(0L, selected.sumOf(::signed))

        return SpendUiState(
            loading = false,
            filters = filters,
            window = Format.date(w.start, today) + " – " + Format.date(minOf(w.end, today), today),
            instrumentChoices = instruments.filterNot { it.archived }.map { it.id to names.of(it) }.sortedBy { it.second },
            total = Format.money(Paise(net)),
            count = selected.count { it is Spend },
            byCard = rows(byCard) { names.of(InstrumentId(it)) },
            byRail = rows(byRail) { Format.rail(Rail.valueOf(it)) },
            byCategory = rows(byCat) { if (it.isEmpty()) "Uncategorised" else categories[it] ?: it },
            transactions = selected.sortedWith(compareByDescending<Event> { it.occurredAt }.thenByDescending { it.id.value }).take(100).map { e ->
                val merchant = (e as? Spend)?.merchantRaw ?: (e as? Refund)?.merchantRaw
                SpendTxn(
                    title = merchant ?: if (e is Refund) "Refund" else "Spend",
                    subtitle = listOf(names.of(e.instrumentId), Format.rail(railOf(e)), Format.dateTime(e.occurredAt, today)).joinToString(" · "),
                    amount = (if (e is Refund) "+" else "") + Format.money(Paise(kotlin.math.abs(signed(e)))),
                    refund = e is Refund,
                )
            },
        )
    }

    private fun railOf(e: Event): Rail? = when (e) { is Spend -> e.rail; is Refund -> e.rail; else -> null }
    private fun categoryOf(e: Event): String? = when (e) { is Spend -> e.category; is Refund -> e.category; else -> null }
}
