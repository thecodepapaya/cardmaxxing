package dev.thecodepapaya.cardmaxxing.ui.spend

import dev.thecodepapaya.cardmaxxing.core.model.AccountKind
import dev.thecodepapaya.cardmaxxing.ui.design.SERIES_HUES
import dev.thecodepapaya.cardmaxxing.ui.design.SERIES_SLOTS
import androidx.compose.runtime.Immutable
import dev.thecodepapaya.cardmaxxing.ui.common.Ledger
import dev.thecodepapaya.cardmaxxing.ui.common.Names
import dev.thecodepapaya.cardmaxxing.ui.common.OwnMove
import dev.thecodepapaya.cardmaxxing.ui.format.Format
import dev.thecodepapaya.cardmaxxing.core.domain.EVENT_ORDER
import dev.thecodepapaya.cardmaxxing.core.model.DateWindow
import dev.thecodepapaya.cardmaxxing.core.model.Event
import dev.thecodepapaya.cardmaxxing.core.model.Instrument
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentId
import dev.thecodepapaya.cardmaxxing.core.model.MoneyEvent
import dev.thecodepapaya.cardmaxxing.core.model.Paise
import dev.thecodepapaya.cardmaxxing.core.model.Rail
import dev.thecodepapaya.cardmaxxing.core.model.Refund
import dev.thecodepapaya.cardmaxxing.core.model.RupeeSource
import dev.thecodepapaya.cardmaxxing.core.model.Spend
import dev.thecodepapaya.cardmaxxing.core.model.catalog.CatalogSnapshot
import dev.thecodepapaya.cardmaxxing.core.model.catalog.SpendCategory
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs
import dev.thecodepapaya.cardmaxxing.core.model.isEstimated
import dev.thecodepapaya.cardmaxxing.core.model.isUnconverted

enum class SpendPeriod(val label: String, /** Hero label: "Spent this month". */ val heroLabel: String) {
    THIS_MONTH("This month", "Spent this month"),
    LAST_MONTH("Last month", "Spent last month"),
    LAST_3_MONTHS("Last 3 months", "Spent in the last 3 months"),
    THIS_YEAR("This year", "Spent this year"),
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
    /** An [AmountRow.key] of the category breakdown. Null = every category; empty = spends no category fits ("Other"). */
    val category: String? = null,
)

/**
 * One line of a breakdown. [fraction] is relative to the largest line (bar length); [share] is the line's part of the
 * total ("52%"). [seriesIndex] is stable per key, so a category or card keeps its colour across filters.
 */
@Immutable
data class AmountRow(
    val key: String,
    val label: String,
    val amount: String,
    val fraction: Float,
    val share: String = "",
    val shareOfTotal: Float = 0f,
    val seriesIndex: Int = 0,
    /** [label] as drawn when it ends in a card's last four: the name part, ellipsized when short of room. */
    val name: String = label,
    /** The card's last four ("ending 7720") drawn after [name]; never ellipsized. Empty for categories and rails. */
    val digits: String = "",
)

/**
 * One spend or refund. [title] is the merchant; [subtitle] the category and card (or rail when one card is
 * selected); [caption] the rail and time. [canRecategorise] is true when it has a merchant and a catalog with
 * categories is installed.
 */
@Immutable
data class SpendTxn(
    val title: String,
    val subtitle: String,
    val amount: String,
    val refund: Boolean,
    val id: String = "",
    val caption: String = "",
    val categoryId: String? = null,
    val categoryLabel: String = "",
    /** The category's series slot, the one its breakdown row uses, so the tile and the row share a colour. */
    val categorySeries: Int = 0,
    val canRecategorise: Boolean = false,
    /** The second half of the supporting line in full: the card ("Harbor Credit ending 7720") when all cards show, else the time. TalkBack reads it. */
    val detail: String = "",
    /** The rail under the amount: "UPI", "Card". */
    val rail: String = "",
    /** [detail] as drawn: the card's tight name ("Harbor") or the time, ellipsized when short of room... */
    val detailName: String = detail,
    /** ...and the card's last four after it ("··7720"), never ellipsized. Empty when [detail] is the time. */
    val detailDigits: String = "",
    /** A quiet line under the amount: the foreign amount ("USD 25.00"), or "Not in rupees yet" when [amount] is that. */
    val note: String = "",
    /** Set when the user may type the rupee value: what the sheet's "Amount in rupees" starts with. */
    val rupees: RupeeEntry? = null,
    /** Set when the user said that this was a spend and no money moved to their own: the sheet offers the way back. */
    val move: OwnMove? = null,
) {
    /** A tap has something to offer. */
    val opens: Boolean get() = canRecategorise || rupees != null || move != null
}

/**
 * The rupee value of a payment in another currency, as typed: [value] is empty until the user has given one ("2104.55").
 * [foreign] is the payment's own amount and [basis] what the phone's estimate was worked out from, null when it has none.
 */
@Immutable
data class RupeeEntry(val value: String = "", val foreign: String = "", val basis: String? = null)

/** The transactions of one India day, newest first, with the day's net spend ([credit] when refunds outweigh it; `≈` when some of it is estimated). */
@Immutable
data class SpendDay(val key: String, val label: String, val total: String, val credit: Boolean, val transactions: List<SpendTxn>)

/** A choice in the period sheet: "This month" with its window "1 – 23 Dec". */
@Immutable
data class PeriodChoice(val period: SpendPeriod, val label: String, val window: String)

/** A choice in the card sheet. [last4] drives the card glyph; [account] is a bank account (no card face). */
@Immutable
data class CardChoice(val id: InstrumentId, val name: String, val last4: String, val account: Boolean, val accountKind: AccountKind? = null)

/**
 * A category a transaction can be corrected to. [used] is true when any of the user's spends or refunds already carry
 * it; the sheet lists those first under their own label (ui-design.md, `PickerSheetContent`).
 */
@Immutable
data class CategoryChoice(val id: String, val label: String, val used: Boolean = false)

/** One choice of the category filter: a breakdown row's key, its label and what was spent on it. */
@Immutable
data class CategoryFilter(val key: String, val label: String, val amount: String)

@Immutable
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
    /** "Spent this month". */
    val heroLabel: String = filters.period.heroLabel,
    /** "1 – 23 Dec · after ₹560 in refunds". */
    val heroCaption: String = "",
    /** "Includes about ₹2,105 we estimated", "+ KWD 25.00 not in rupees yet": what is estimated in [total], and what it leaves out. */
    val heroNote: String? = null,
    /** [transactions] grouped by day, newest day first. */
    val days: List<SpendDay> = emptyList(),
    /** Transactions in the period beyond the [transactions] shown. */
    val hiddenCount: Int = 0,
    val periodChoices: List<PeriodChoice> = emptyList(),
    val cardChoices: List<CardChoice> = emptyList(),
    val railChoices: List<Rail> = RAILS,
    val categoryChoices: List<CategoryChoice> = emptyList(),
    /** Chip labels: "All cards" or the selected card's name; "Any payment" or how it was paid. */
    val cardLabel: String = "All cards",
    val railLabel: String = "Any payment",
    val categoryLabel: String = "Any category",
    /** The categories spent on under the other filters, biggest first, plus the picked one: the category filter's sheet. */
    val categoryFilters: List<CategoryFilter> = emptyList(),
    /** Any spend or refund at all, in any period: false shows the first-run empty state. */
    val hasAnyActivity: Boolean = false,
    /** Loading the data failed; the screen offers a retry. */
    val error: Boolean = false,
    /** One-off message for a snackbar (category corrected, or failed). */
    val message: String? = null,
    /** Tells two messages with the same words apart. */
    val messageId: Int = 0,
    /** [message] reports a refused or failed action (reject haptic) rather than a success (confirm haptic). */
    val messageIsError: Boolean = false,
    /** The payment [message] is about, as it was before the user's answer, for its "Undo". */
    val undoMove: OwnMove? = null,
) {
    val filtered: Boolean get() = filters.instrumentId != null || filters.rail != null || filters.category != null

    companion object {
        val RAILS: List<Rail> = listOf(Rail.CARD, Rail.UPI, Rail.BANK_TRANSFER, Rail.ATM, Rail.OTHER)
    }
}

/** The "Amount in rupees" field: digits and at most two decimals, up to ₹99,99,99,999.99. */
object RupeeInput {
    private const val MAX_WHOLE = 9

    /** [raw] as the field keeps it: grouping commas and anything else that is no figure are dropped. */
    fun clean(raw: String): String {
        val figure = raw.filter { it in '0'..'9' || it == '.' }
        val whole = figure.substringBefore('.').trimStart('0').take(MAX_WHOLE)
        if ('.' !in figure) return whole
        return whole.ifEmpty { "0" } + "." + figure.substringAfter('.').filter { it != '.' }.take(2)
    }

    /** The value typed; null while it is empty or zero. */
    fun paise(typed: String): Paise? {
        val whole = typed.substringBefore('.').ifEmpty { "0" }.toLongOrNull() ?: return null
        val part = typed.substringAfter('.', "").padEnd(2, '0').toLongOrNull() ?: return null
        return Paise(whole * 100 + part).takeIf { it.value > 0 }
    }

    /** [p] as it would be typed: "2104.55", "2104". */
    fun of(p: Paise): String = "${p.value / 100}" + if (p.value % 100 == 0L) "" else ".${(p.value % 100).toString().padStart(2, '0')}"
}

object SpendPresenter {
    /** How many transactions the list shows; the rest are counted in [SpendUiState.hiddenCount]. */
    const val MAX_TRANSACTIONS = 100

    private val INDIA: ZoneId = ZoneId.of("Asia/Kolkata")
    private const val NBSP = '\u00A0'
    private val dayLabel: DateTimeFormatter get() = Format.weekdayDayMonth
    private val dayLabelYear: DateTimeFormatter get() = Format.weekdayDayMonthYear
    private val dayOnly: DateTimeFormatter = DateTimeFormatter.ofPattern("d", Locale.ENGLISH)
    private val dayMonth: DateTimeFormatter get() = Format.dayMonth
    private val dayMonthYear: DateTimeFormatter get() = Format.dayMonthYear

    /** "1 – 23 Dec", "1 Nov – 23 Dec", "1 Dec 2025 – 3 Jan" (the year only where it differs from today's). */
    fun windowLabel(start: LocalDate, end: LocalDate, today: LocalDate): String {
        fun full(d: LocalDate) = if (d.year == today.year) d.format(dayMonth) else d.format(dayMonthYear)
        return when {
            start == end -> full(start)
            start.year == end.year && start.month == end.month -> start.format(dayOnly) + " – " + full(end)
            else -> full(start) + " – " + full(end)
        }
    }

    private fun percent(part: Long, whole: Long): String {
        if (whole <= 0) return ""
        val p = part * 100.0 / whole
        return when {
            p > 0 && p < 1 -> "<1%"
            else -> "${Math.round(p)}%"
        }
    }

    /**
     * Breakdown amounts in whole rupees (half up), so a column of them lines up on the right edge; the hero and the
     * transaction rows keep their paise. Shares and bar lengths use the exact paise.
     */
    fun wholeRupees(paise: Long): String = Format.wholeRupees(Paise(paise))

    /**
     * A card's series colour: the same index [dev.thecodepapaya.cardmaxxing.ui.design.CardGlyph] derives from its seed (the
     * instrument id), so a card's breakdown dot matches its card face on Cards and Settings.
     */
    fun cardSeries(id: InstrumentId): Int = Format.cardSeries(id)

    /** Common categories take the first slots, the clearest colours (groups 0 and 1 of [seriesColor]). */
    private val COMMON_FIRST = listOf(
        "telecom", "transport", "groceries", "dining", "online_shopping", "travel", "fuel", "utilities",
        "pharmacy", "rent", "entertainment", "insurance",
    )

    /** A slot per catalog category: [COMMON_FIRST] present in the catalog in that order, then the rest in catalog order. */
    internal fun categorySlots(ids: List<String>): Map<String, Int> {
        val present = ids.distinct()
        val ordered = COMMON_FIRST.filter { it in present } + present.filter { it !in COMMON_FIRST }
        return ordered.withIndex().associate { (i, id) -> id to i }
    }

    /** Slot of a category key: its table slot, the slot after the table for "no category", else a hash into the slots. */
    internal fun categorySlot(key: String, order: Map<String, Int>): Int = when {
        key.isEmpty() -> minOf(order.size, SERIES_SLOTS - 1)
        else -> order[key] ?: Math.floorMod(key.hashCode(), SERIES_SLOTS)
    }

    /**
     * One series slot per card: the hue is the card face's (`cardSeries % 6`); if an earlier card (by id) already has that
     * slot, the next tone of the same hue, then the next free slot. Different cards never share a slot while there are
     * at most [SERIES_SLOTS] of them.
     */
    internal fun cardSlots(ids: List<InstrumentId>): Map<InstrumentId, Int> {
        val taken = HashSet<Int>()
        return ids.distinct().sortedBy { it.value }.associateWith { id ->
            val hue = Math.floorMod(cardSeries(id), SERIES_HUES)
            val slot = listOf(0, 2, 3, 1).map { hue + SERIES_HUES * it }.firstOrNull { it !in taken }
                ?: (0 until SERIES_SLOTS).firstOrNull { it !in taken } ?: hue
            taken += slot
            slot
        }
    }

    private fun rows(
        map: Map<String, Long>,
        seriesOf: (String) -> Int,
        parts: ((String) -> Pair<String, String>)? = null,
        label: (String) -> String,
    ): List<AmountRow> {
        val positive = map.filterValues { it > 0 }
        val max = positive.values.maxOrNull() ?: return emptyList()
        val sum = positive.values.sum()
        return positive.entries.sortedWith(compareByDescending<Map.Entry<String, Long>> { it.value }.thenBy { it.key })
            .map {
                AmountRow(
                    key = it.key,
                    label = label(it.key),
                    name = parts?.invoke(it.key)?.first ?: label(it.key),
                    digits = parts?.invoke(it.key)?.second.orEmpty(),
                    amount = wholeRupees(it.value),
                    fraction = (it.value.toDouble() / max).toFloat(),
                    share = percent(it.value, sum),
                    shareOfTotal = (it.value.toDouble() / sum).toFloat(),
                    seriesIndex = seriesOf(it.key),
                )
            }
    }

    /**
     * Net spend (spends minus refunds, each group floored at zero for display) for the filters. Only Spend and Refund
     * count; payments, fees and EMI conversions are not spend. UPI is a rail like any other, so UPI on a credit card
     * counts under that card and under UPI (D35).
     */
    fun build(catalog: CatalogSnapshot, instruments: List<Instrument>, events: List<Event>, filters: SpendFilters, today: LocalDate): SpendUiState {
        val names = Names(catalog, instruments)
        val w = filters.period.window(today)
        val catalogCategories = catalog.spendCategories
        val categories = catalogCategories.associate { it.id to it.name }
        // A category's colour slot is its fixed slot (common categories first, the rest in catalog order), so it keeps it whatever
        // the filters do to its rank and no two catalog categories share one (24 slots; see seriesColor).
        val categoryOrder = categorySlots(catalogCategories.map { it.id })
        fun categorySeries(key: String): Int = categorySlot(key, categoryOrder)
        // A card keeps the hue of its card face; two cards of one hue get different tones, settled over all cards so the
        // slot does not move with the filters.
        val cardSlots = cardSlots(instruments.map { it.id })
        val active = instruments.filterNot { it.leftOut }

        // Hidden cards, and those of another country not counted in, are left out of every figure, list and choice here, as on Home.
        val spendLike = Ledger.counted(events, instruments).filter { it is Spend || it is Refund }
        val anyCategory = spendLike.filter { e ->
            Ledger.inWindow(e, filters.instrumentId, w, today) &&
                (filters.rail == null || railOf(e) == filters.rail)
        }
        val selected = if (filters.category == null) anyCategory else anyCategory.filter { categoryOf(it).orEmpty() == filters.category }
        fun signed(e: Event): Long = when (e) { is Spend -> e.amount.value; is Refund -> -e.amount.value; else -> 0 }

        val byCard = selected.groupBy { it.instrumentId.value }.mapValues { (_, es) -> es.sumOf(::signed) }
        val byRail = selected.groupBy { railOf(it)!!.name }.mapValues { (_, es) -> es.sumOf(::signed) }
        val byCat = selected.groupBy { categoryOf(it) ?: "" }.mapValues { (_, es) -> es.sumOf(::signed) }
        val net = maxOf(0L, selected.sumOf(::signed))
        val spends = selected.count { it is Spend }
        val refunded = selected.filterIsInstance<Refund>().sumOf { it.amount.value }
        val windowText = windowLabel(w.start, minOf(w.end, today), today)
        val foreignNote = Format.foreignNote(selected)

        fun categoryLabel(id: String?): String = Format.spendCategory(id, categories[id.orEmpty()])

        val sorted = selected.sortedWith(EVENT_ORDER.reversed())
        val txns = sorted.take(MAX_TRANSACTIONS).map { e ->
            val merchant = (e as? Spend)?.merchantRaw ?: (e as? Refund)?.merchantRaw
            val merchantKey = (e as? Spend)?.merchantKey ?: (e as? Refund)?.merchantKey
            val category = categoryOf(e)
            val cat = categoryLabel(category)
            val rail = Format.rail(railOf(e))
            val at = Format.time(e.occurredAt)
            val foreign = (e as? MoneyEvent)?.foreign
            SpendTxn(
                title = merchant?.let(Format::merchant) ?: untitled(e),
                subtitle = cat,
                amount = (if (e is Refund) "+" else "").let { sign ->
                    val rupees = Paise(abs(signed(e)))
                    if (e.isEstimated) Format.estimated(rupees, sign) else sign + if (foreign != null && e.isUnconverted) Format.money(foreign) else Format.money(rupees)
                },
                refund = e is Refund,
                id = e.id.value,
                caption = if (filters.instrumentId == null) "${cardLabel(names, e.instrumentId, medium = false)} · $rail" else "$rail · $at",
                categoryId = category,
                categoryLabel = cat,
                categorySeries = categorySeries(category.orEmpty()),
                canRecategorise = merchantKey != null && catalogCategories.isNotEmpty(),
                // "ending 7720" never breaks apart when the line wraps.
                detail = if (filters.instrumentId == null) Names.keepEnding(cardLabel(names, e.instrumentId, medium = false)) else at,
                detailName = if (filters.instrumentId == null) tightParts(names, e.instrumentId).first else at,
                detailDigits = if (filters.instrumentId == null) tightParts(names, e.instrumentId).second else "",
                rail = rail,
                move = OwnMove.of(e, names),
                note = when {
                    foreign == null -> ""
                    e.isUnconverted -> Format.NOT_IN_RUPEES
                    else -> Format.money(foreign)
                },
                rupees = foreign?.takeUnless { it.fromBank }?.let { f ->
                    RupeeEntry(
                        value = if (f.rupees == RupeeSource.USER) RupeeInput.of(Paise(abs(signed(e)))) else "",
                        foreign = Format.money(f),
                        basis = f.estimate?.let { Format.estimateBasis(f, it, today) },
                    )
                },
            )
        }
        val days = sorted.take(MAX_TRANSACTIONS).zip(txns).groupBy { (e, _) -> e.occurredAt.atZone(INDIA).toLocalDate() }
            .map { (date, pairs) ->
                val dayNet = pairs.sumOf { signed(it.first) }
                SpendDay(
                    key = date.toString(),
                    label = when (date) {
                        today -> "Today"
                        today.minusDays(1) -> "Yesterday"
                        else -> date.format(if (date.year == today.year) dayLabel else dayLabelYear)
                    },
                    // Nothing in rupees that day: no figure is better than a zero.
                    total = (if (dayNet < 0) "+" else "").let { sign ->
                        when {
                            pairs.all { it.first.isUnconverted } -> ""
                            pairs.any { it.first.isEstimated } -> Format.estimated(Paise(abs(dayNet)), sign)
                            else -> sign + Format.money(Paise(abs(dayNet)))
                        }
                    },
                    credit = dayNet < 0,
                    transactions = pairs.map { it.second },
                )
            }

        val selectedCard = filters.instrumentId?.let { chipLabel(names, it) }

        val categoryTotals = anyCategory.groupBy { categoryOf(it).orEmpty() }.mapValues { (_, es) -> es.sumOf(::signed) }
        // The picked one stays in the list even when the other filters leave nothing in it.
        val categoryFilters = categoryTotals.filter { (key, sum) -> sum > 0 || key == filters.category }
            .let { if (filters.category == null || filters.category in it) it else it + (filters.category to 0L) }
            .entries.sortedWith(compareByDescending<Map.Entry<String, Long>> { it.value }.thenBy { it.key })
            .map { CategoryFilter(it.key, categoryLabel(it.key), wholeRupees(maxOf(0L, it.value))) }

        return SpendUiState(
            loading = false,
            filters = filters,
            window = windowText,
            instrumentChoices = active.map { it.id to names.of(it) }.sortedBy { it.second },
            total = Format.money(Paise(net)),
            count = spends,
            byCard = rows(byCard, { cardSlots[InstrumentId(it)] ?: cardSeries(InstrumentId(it)) }, { cardParts(names, InstrumentId(it)) }) { cardLabel(names, InstrumentId(it), medium = false) },
            byRail = rows(byRail, { Rail.valueOf(it).ordinal }) { Format.rail(Rail.valueOf(it)) },
            byCategory = rows(byCat, ::categorySeries) { categoryLabel(it) },
            transactions = txns,
            heroLabel = filters.period.heroLabel,
            heroCaption = buildString {
                // The card and rail picked are on the chips right above the hero; the caption does not repeat them.
                // No-break spaces keep "1 – 23 Dec" and "after ₹560 in refunds" whole when the caption wraps.
                append(windowText.replace(' ', NBSP))
                if (refunded > 0) append(" · ").append("after ${Format.money(Paise(refunded))} in refunds".replace(' ', NBSP))
            },
            heroNote = foreignNote,
            days = days,
            hiddenCount = (sorted.size - MAX_TRANSACTIONS).coerceAtLeast(0),
            periodChoices = SpendPeriod.entries.map { p ->
                val pw = p.window(today)
                PeriodChoice(p, p.label, windowLabel(pw.start, minOf(pw.end, today), today))
            },
            cardChoices = active.sortedBy { names.of(it) }.map {
                CardChoice(it.id, Names.keepEnding(names.of(it)), names.ending(it), account = !it.isCard, accountKind = it.accountKind)
            },
            categoryChoices = categoryChoices(catalogCategories, spendLike),
            cardLabel = selectedCard ?: "All cards",
            railLabel = filters.rail?.let { Format.rail(it) } ?: "Any payment",
            categoryLabel = filters.category?.let { categoryLabel(it) } ?: "Any category",
            categoryFilters = categoryFilters,
            hasAnyActivity = spendLike.isNotEmpty(),
        )
    }

    /**
     * A card in text with no glyph beside it, by the app's one naming rule ([Names]): the short name with the digits
     * ("Harbor Credit ending 7720") for rows, or the full name ("Lakeshore Harbor Credit ending 7720", [medium]) for the hero
     * caption.
     */
    fun cardLabel(names: Names, id: InstrumentId, medium: Boolean): String = if (medium) names.of(id) else names.shortWithDigits(id)

    /** [cardLabel]'s short form split for drawing: the name ("Harbor Credit") and the digits ("ending 7720"), kept apart so
     * a row can ellipsize the name and never the digits. */
    fun cardParts(names: Names, id: InstrumentId): Pair<String, String> {
        val i = names.instrument(id) ?: return "Card" to ""
        return names.short(i) to Format.last4(names.ending(i))
    }

    /** [cardParts] where every payment repeats the card: "Harbor" and "··7720". */
    private fun tightParts(names: Names, id: InstrumentId): Pair<String, String> {
        val i = names.instrument(id) ?: return "Card" to ""
        return names.tightName(i) to Format.tightLast4(names.ending(i))
    }

    /**
     * The card filter chip: the tight name ("Harbor ··7720"), cut when it is long, so the whole chip fits on the row
     * beside the period and the digits always show.
     */
    private fun chipLabel(names: Names, id: InstrumentId): String {
        val (name, digits) = tightParts(names, id)
        val shown = if (name.length > CHIP_NAME_MAX) name.take(CHIP_NAME_MAX - 1).trimEnd() + "…" else name
        return listOf(shown, digits).filter { it.isNotEmpty() }.joinToString(" ")
    }

    private const val CHIP_NAME_MAX = 16

    /**
     * The category sheet's list. With 20-odd catalog categories a flat list buries the few a user needs, so the ones
     * their spends already carry come first, most used first, then the rest A to Z. Uses every spend and refund, not
     * just the filtered ones, so the order does not jump with the filters.
     */
    fun categoryChoices(catalogCategories: List<SpendCategory>, events: List<Event>): List<CategoryChoice> {
        val uses = events.mapNotNull(::categoryOf).groupingBy { it }.eachCount()
        val (used, rest) = catalogCategories.partition { (uses[it.id] ?: 0) > 0 }
        fun name(c: SpendCategory) = Format.spendCategory(c.id, c.name)
        return used.sortedWith(compareByDescending<SpendCategory> { uses.getValue(it.id) }.thenBy { name(it).lowercase() })
            .map { CategoryChoice(it.id, name(it), used = true) } +
            rest.sortedBy { name(it).lowercase() }.map { CategoryChoice(it.id, name(it)) }
    }

    /** The row title when the bank's message names no shop or person: what kind of payment it was. */
    private fun untitled(e: Event): String = when {
        e is Refund -> "Refund"
        else -> when (railOf(e)) {
            Rail.CARD -> "Card payment"
            Rail.UPI -> "UPI payment"
            Rail.BANK_TRANSFER -> "Bank transfer"
            Rail.ATM -> "Cash withdrawal"
            Rail.OTHER, null -> "Payment"
        }
    }

    private fun railOf(e: Event): Rail? = when (e) { is Spend -> e.rail; is Refund -> e.rail; else -> null }
    private fun categoryOf(e: Event): String? = when (e) { is Spend -> e.category; is Refund -> e.category; else -> null }
}
