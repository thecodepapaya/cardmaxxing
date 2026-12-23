package dev.thecodepapaya.cardmaxxing.ui.home

import androidx.compose.runtime.Immutable
import dev.thecodepapaya.cardmaxxing.ui.carddetail.BenefitRow
import dev.thecodepapaya.cardmaxxing.ui.carddetail.CardDetailPresenter
import dev.thecodepapaya.cardmaxxing.ui.common.BalanceRow
import dev.thecodepapaya.cardmaxxing.ui.common.Bills
import dev.thecodepapaya.cardmaxxing.ui.common.DueRow
import dev.thecodepapaya.cardmaxxing.ui.common.GateRow
import dev.thecodepapaya.cardmaxxing.ui.common.Names
import dev.thecodepapaya.cardmaxxing.ui.common.balanceRow
import dev.thecodepapaya.cardmaxxing.ui.common.gateRow
import dev.thecodepapaya.cardmaxxing.ui.common.upcomingDues
import dev.thecodepapaya.cardmaxxing.ui.design.GlyphFace
import dev.thecodepapaya.cardmaxxing.ui.design.Tone
import dev.thecodepapaya.cardmaxxing.ui.format.Format
import dev.thecodepapaya.cardmaxxing.core.model.BalanceEstimate
import dev.thecodepapaya.cardmaxxing.core.model.BenefitType
import dev.thecodepapaya.cardmaxxing.core.model.BillingCycleEstimate
import dev.thecodepapaya.cardmaxxing.core.model.EntitlementState
import dev.thecodepapaya.cardmaxxing.core.model.EntitlementStatus
import dev.thecodepapaya.cardmaxxing.core.model.Event
import dev.thecodepapaya.cardmaxxing.core.model.Instrument
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentId
import dev.thecodepapaya.cardmaxxing.core.model.Paise
import dev.thecodepapaya.cardmaxxing.core.model.RuleShape
import dev.thecodepapaya.cardmaxxing.core.model.catalog.CatalogSnapshot
import dev.thecodepapaya.cardmaxxing.core.model.catalog.GateMeasuredOver
import dev.thecodepapaya.cardmaxxing.core.model.catalog.PeriodType
import java.time.Instant
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

/** One benefit type summed across cards, with the per-card reasons. */
@Immutable
data class BenefitTotalRow(
    val type: BenefitType,
    val title: String,
    val available: Int,
    /** The engine's explanation, verbatim (catalog-schema.md 4.10). */
    val explanation: String,
    val byCard: List<ContributionRow>,
    /** What [available] counts, agreeing with it in number: `domestic airport lounge visits`, `use`. */
    val unit: String = "",
    /** The headline's label beside its count, capitalised: `Domestic airport lounge visits`, `Fee waiver`. */
    val label: String = title,
    /** One line under the headline count: `Across 3 cards · until 31 Dec`, `None available right now`. */
    val summary: String = "",
    /** Set when every contributing card lapses on the same day (then [summary] says it once, not every row). */
    val sharedUntil: String? = null,
    /** The contributing cards' faces, in [byCard] order, for the collapsed "By card" row. */
    val faces: List<GlyphFace> = byCard.map { GlyphFace(it.last4, it.instrumentId) },
    /** The period's quota across the contributing cards (used or not): the scale of the headline's level meter; 0 when unknown. */
    val quota: Int = 0,
)

@Immutable
data class ContributionRow(
    val instrumentId: InstrumentId,
    val cardName: String,
    val available: Int,
    val until: String,
    /** The engine's explanation of this card's share, verbatim. */
    val why: String,
    val last4: String = "",
    /** Compact [cardName] without the trailing ` x1234` (`Aurora Credit`), for rows whose card glyph shows the digits. */
    val shortName: String = cardName,
    /** The part of [why] after the card (catalog-schema.md 4.9 templates), capitalised: `Included with the card`. */
    val reason: String = why,
    /** Usage the engine appends in brackets, if any: `1 of 2 used`. */
    val usage: String? = null,
    /** Faint third line of the row: usage, plus [until] when the cards lapse on different days. */
    val caption: String? = null,
    /** The unit after the trailing count, agreeing with [available]: `visit`, `visits`, `uses`. */
    val availableUnit: String = "",
)

/**
 * One upcoming bill on Home: [DueRow] plus everything the row draws, worked out here so composition only lays out.
 * [urgency] is amber from today to three days ahead and red once overdue (ui-design.md "Due").
 */
@Immutable
data class HomeDueRow(
    val instrumentId: InstrumentId,
    val instrumentName: String,
    val dueDate: LocalDate,
    val dueDateText: String,
    val whenText: String,
    val amount: String?,
    val minimumDue: String?,
    val predicted: Boolean,
    val urgency: Tone,
    /** Date badge parts: `23`, `Dec`. */
    val day: String,
    val month: String,
)

/** The money headline: what the listed bills add up to. */
@Immutable
data class DuesTotal(
    /** Sum of the stated (or predicted) amounts still to pay. Null when no listed bill states one. */
    val amount: String?,
    /** True when a predicted bill is in the sum, so the figure carries `≈`. */
    val estimated: Boolean,
    /** `Across 2 cards · next due today · 1 predicted`. */
    val caption: String,
)

/**
 * A balance on Home. [provenance] is the full honest line (D46); [caption] is the same without the leading
 * `Estimated · `, because the row's chip already says it. Re-anchoring is never marked (D47).
 */
@Immutable
data class HomeBalanceRow(
    val instrumentId: InstrumentId,
    /** Card names without the digits (the glyph shows them); account names keep them. */
    val instrumentName: String,
    val label: String,
    val amount: String,
    val provenance: String,
    val caption: String,
    val estimated: Boolean,
    val last4: String,
    val isCard: Boolean,
)

/** A gated benefit still to be unlocked, so the user sees how far they are. */
@Immutable
data class GateWatchRow(
    val instrumentId: InstrumentId,
    val title: String,
    val cardName: String,
    val gate: GateRow,
    val explanation: String,
    val type: BenefitType = BenefitType.OTHER,
    /** What meeting the gate gives: `Unlocks 1 visit this quarter`. */
    val unlocks: String? = null,
    /** The benefit behind the gate, drawn with the same card as on Benefits and Card detail. */
    val benefit: BenefitRow,
)

/** Something on Home the user should act on. */
enum class AttentionKind { NEW_CARD, REVIEW, NEEDS_SETUP }

@Immutable
data class AttentionRow(val kind: AttentionKind, val title: String, val body: String)

@Immutable
data class HomeUiState(
    val loading: Boolean = true,
    val benefitTotals: List<BenefitTotalRow> = emptyList(),
    val gatesInProgress: List<GateWatchRow> = emptyList(),
    val balances: List<HomeBalanceRow> = emptyList(),
    val dues: List<HomeDueRow> = emptyList(),
    /** The screen's money headline over [dues]. Null when nothing is due. */
    val duesTotal: DuesTotal? = null,
    val unmappedCards: Int = 0,
    val reviewCount: Int = 0,
    val needsSetupCount: Int = 0,
    /** `Wednesday, 23 December`: the large title's subtitle. */
    val dateLine: String = "",
    /** False until the first catalog snapshot is installed; benefits cannot be computed before that. */
    val catalogReady: Boolean = true,
    /** At least one active card or account is known. False means the whole screen shows its empty state. */
    val hasInstruments: Boolean = false,
    /** The benefit type with the most available now, shown as the screen's headline. Null when there is none. */
    val headline: BenefitTotalRow? = null,
    /** Other benefit types with something available, below the headline. */
    val moreAvailable: List<BenefitTotalRow> = emptyList(),
    /** New cards, review-queue items and benefits that need setup, in that order. */
    val attention: List<AttentionRow> = emptyList(),
    /** Set when the screen could not load; the screen shows an error state with a retry. */
    val error: String? = null,
)

object HomePresenter {
    private val dateLine: DateTimeFormatter = DateTimeFormatter.ofPattern("EEEE, d'\u00A0'MMMM", Locale.ENGLISH)

    /** `Wednesday, 23 December`. Also used for the loading state, so the title block never shifts. */
    fun dateLine(today: LocalDate): String = today.format(dateLine)

    fun build(
        catalog: CatalogSnapshot?,
        instruments: List<Instrument>,
        events: List<Event>,
        balances: List<BalanceEstimate>,
        cycles: List<BillingCycleEstimate>,
        entitlements: EntitlementState?,
        reviewCount: Int,
        now: Instant,
        today: LocalDate,
    ): HomeUiState {
        val names = Names(catalog, instruments)
        val ents = entitlements?.entitlements.orEmpty()
        val ruleTitles = catalog?.benefitRules?.associate { it.id to it.title }.orEmpty()

        val totals = entitlements?.totals.orEmpty().map { t ->
            val cards = t.contributions.map { c ->
                val why = ents.firstOrNull { it.instrumentId == c.instrumentId && it.ruleId == c.ruleId }?.explanation.orEmpty()
                val name = names.of(c.instrumentId)
                val last4 = names.instrument(c.instrumentId)?.last4.orEmpty()
                ContributionRow(
                    instrumentId = c.instrumentId,
                    cardName = name,
                    available = c.available,
                    until = "until " + Format.date(c.periodEnd, today),
                    why = why,
                    last4 = last4,
                    shortName = if (last4.isNotEmpty()) names.short(c.instrumentId) else name,
                    reason = noWidow(reasonOf(why).substringBefore(" (")),
                    usage = usageOf(why),
                    availableUnit = shortNoun(t.benefitType, c.available),
                )
            }
            val sharedUntil = cards.map { it.until }.distinct().singleOrNull()
            val withCaptions = cards.map { c ->
                c.copy(caption = listOfNotNull(c.usage, c.until.takeIf { sharedUntil == null }).joinToString(" · ").ifEmpty { null }
                    ?.replaceFirstChar { it.uppercase() })
            }
            BenefitTotalRow(
                type = t.benefitType,
                title = Format.benefitType(t.benefitType),
                available = t.available,
                explanation = t.explanation,
                byCard = withCaptions,
                unit = noWidow(noun(t.benefitType, t.available)),
                label = if (Format.isLounge(t.benefitType)) noWidow(noun(t.benefitType, t.available)).replaceFirstChar { it.uppercase() } else Format.benefitType(t.benefitType),
                // Each part keeps its words together, so large text wraps only between parts.
                summary = listOfNotNull(
                    when {
                        t.available <= 0 -> "None available right now"
                        cards.size == 1 -> "On 1 card"
                        else -> "Across ${cards.size} cards"
                    },
                    sharedUntil,
                ).joinToString(" · ") { it.replace(' ', NBSP) },
                sharedUntil = sharedUntil,
                quota = t.contributions.sumOf { c -> ents.firstOrNull { it.instrumentId == c.instrumentId && it.ruleId == c.ruleId }?.quota ?: 0 },
            )
        }

        val gated = ents.filter {
            val g = it.gate
            g != null && !g.met && g.measuredOver == GateMeasuredOver.CURRENT_PERIOD &&
                (it.status == EntitlementStatus.LOCKED || it.status == EntitlementStatus.IN_PROGRESS)
        }
        val gates = gated.mapNotNull { e ->
            gateRow(e, today)?.let {
                GateWatchRow(
                    instrumentId = e.instrumentId,
                    title = ruleTitles[e.ruleId] ?: Format.benefitType(e.benefitType),
                    // The full name, as Benefits draws the same card; it may wrap to two lines.
                    cardName = keepLast4(names.of(e.instrumentId)),
                    gate = it,
                    explanation = e.explanation,
                    type = e.benefitType,
                    unlocks = e.quota?.takeIf { q -> q > 0 }?.let { q ->
                        "Unlocks $q ${noun(e.benefitType, q)}" + (e.period?.type?.let { p -> " " + thisPeriod(p) } ?: "")
                    },
                    benefit = CardDetailPresenter.benefitRow(e, ruleTitles[e.ruleId] ?: Format.benefitType(e.benefitType), today),
                )
            }
        }

        val active = instruments.filterNot { it.archived }
        val unmapped = active.filter { it.isCard && it.productId == null }
        val needsSetup = ents.count { it.status == EntitlementStatus.NEEDS_SETUP && it.shape != RuleShape.INFO }
        val ranked = totals.sortedByDescending { it.available }
        val headline = ranked.firstOrNull()
        val dueRows = upcomingDues(active, events, cycles, names, today)
            .map { due(it.copy(instrumentName = keepLast4(dueName(compactName(it.instrumentId, it.instrumentName, names)))), today) }
        // With no benefit totals the benefits card itself asks for the mapping, so the attention row would repeat it.
        val benefitsCardAsks = catalog != null && headline == null
        return HomeUiState(
            loading = false,
            benefitTotals = totals,
            gatesInProgress = gates,
            balances = balances.filter { b -> active.any { it.id == b.anchor.instrumentId } }
                .sortedWith(compareBy({ names.of(it.anchor.instrumentId) }, { it.anchor.kind }))
                .map { homeBalance(balanceRow(it, names, now), names) },
            dues = dueRows,
            duesTotal = duesTotal(dueRows, active, events, cycles, names, today),
            unmappedCards = unmapped.size,
            reviewCount = reviewCount,
            needsSetupCount = needsSetup,
            dateLine = today.format(dateLine),
            catalogReady = catalog != null,
            hasInstruments = active.isNotEmpty(),
            headline = headline,
            moreAvailable = ranked.drop(1).filter { it.available > 0 },
            attention = attention(if (benefitsCardAsks) emptyList() else unmapped.map { keepLast4(names.of(it)) }, reviewCount, needsSetup),
        )
    }

    private val monthShort: DateTimeFormatter = DateTimeFormatter.ofPattern("MMM", Locale.ENGLISH)

    /** A bill row with its urgency and badge text, from the due date. */
    internal fun due(row: DueRow, today: LocalDate): HomeDueRow {
        val days = ChronoUnit.DAYS.between(today, row.dueDate)
        return HomeDueRow(
            instrumentId = row.instrumentId,
            instrumentName = row.instrumentName,
            dueDate = row.dueDate,
            dueDateText = row.dueDateText,
            whenText = row.whenText,
            amount = row.amount,
            minimumDue = row.minimumDue,
            predicted = row.predicted,
            urgency = dueTone(days),
            day = row.dueDate.dayOfMonth.toString(),
            month = row.dueDate.format(monthShort),
        )
    }

    /** Red once overdue, amber from today to three days ahead, otherwise plain. */
    internal fun dueTone(daysUntilDue: Long): Tone = when {
        daysUntilDue < 0 -> Tone.Negative
        daysUntilDue <= 3 -> Tone.Warning
        else -> Tone.Neutral
    }

    /** The same bill moved to [date], with its wording and urgency redone (previews of near and overdue bills). */
    internal fun redate(row: HomeDueRow, date: LocalDate, today: LocalDate): HomeDueRow = due(
        DueRow(row.instrumentId, row.instrumentName, date, Format.date(date, today), Format.dueIn(date, today), row.amount, row.minimumDue, row.predicted),
        today,
    )

    /**
     * What the listed bills add up to, from the same core-domain entries the rows show ([Bills.currentDue]). Bills
     * with no stated amount are left out of the sum and said so; a predicted bill makes the sum an estimate.
     */
    private fun duesTotal(
        rows: List<HomeDueRow>,
        instruments: List<Instrument>,
        events: List<Event>,
        cycles: List<BillingCycleEstimate>,
        names: Names,
        today: LocalDate,
    ): DuesTotal? {
        if (rows.isEmpty()) return null
        val cycleBy = cycles.associateBy { it.instrumentId }
        val byId = instruments.associateBy { it.id }
        val stated = rows.filter { it.amount != null }
        val sum = stated.sumOf { r ->
            val i = byId[r.instrumentId] ?: return@sumOf 0L
            val estimate = Bills.effectiveEstimate(i, cycleBy[i.id], names.issuer(i.issuerId)?.typicalGraceDays)
            Bills.currentDue(i, events, estimate, today)?.let(Bills::remaining)?.value ?: 0L
        }
        val predicted = stated.count { it.predicted }
        return DuesTotal(
            amount = if (stated.isEmpty()) null else Format.money(Paise(sum)),
            estimated = predicted > 0,
            caption = duesCaption(rows),
        )
    }

    /**
     * `Across 2 cards · next due today · 1 predicted`. Each part keeps its words together, so a narrow or large-text
     * screen wraps only between parts.
     */
    internal fun duesCaption(rows: List<HomeDueRow>): String {
        val overdue = rows.count { it.urgency == Tone.Negative }
        val predicted = rows.count { it.predicted && it.amount != null }
        val unstated = rows.count { it.amount == null }
        return listOfNotNull(
            if (rows.size == 1) "On 1 card" else "Across ${rows.size} cards",
            if (overdue > 0) "$overdue overdue" else rows.firstOrNull()?.let { "next ${it.whenText}" },
            predicted.takeIf { it > 0 }?.let { "$it predicted" },
            unstated.takeIf { it > 0 }?.let { if (it == 1) "1 amount not stated" else "$it amounts not stated" },
        ).joinToString(" · ") { it.replace(' ', NBSP) }
    }

    /** Home's balance row: card names lose the digits their glyph shows; the caption drops the chip's word. */
    internal fun homeBalance(r: BalanceRow, names: Names): HomeBalanceRow {
        val i = names.instrument(r.instrumentId)
        val isCard = i?.isCard ?: false
        val last4 = i?.last4.orEmpty()
        val compact = compactName(r.instrumentId, r.instrumentName, names)
        return HomeBalanceRow(
            instrumentId = r.instrumentId,
            instrumentName = if (isCard && last4.isNotEmpty()) names.short(r.instrumentId) else keepLast4(compact),
            label = r.label,
            amount = r.amount,
            provenance = r.provenance,
            caption = r.provenance,
            estimated = r.estimated,
            last4 = last4,
            isCard = isCard,
        )
    }

    /**
     * A bill row's card name. Only credit cards have bills, so a generic name drops the word: `Lakeshore card x7720`
     * for `Lakeshore credit card x7720`. That keeps the digits within two lines at large text beside the amount.
     */
    internal fun dueName(name: String): String = when {
        name.startsWith("Credit card x") -> "Card x" + name.removePrefix("Credit card x")
        name.contains(" credit card x") -> name.replace(" credit card x", " card x")
        else -> name
    }

    /** The unit after a per-card count: `visit`, `visits`, `use`, `uses`. */
    internal fun shortNoun(type: BenefitType, n: Int): String {
        val base = if (Format.isLounge(type)) "visit" else "use"
        return if (n == 1) base else base + "s"
    }

    private fun attention(newCards: List<String>, reviewCount: Int, needsSetup: Int): List<AttentionRow> = buildList {
        if (newCards.isNotEmpty()) add(
            if (newCards.size == 1) AttentionRow(AttentionKind.NEW_CARD, "Match your new card", newCards.single())
            else AttentionRow(AttentionKind.NEW_CARD, "${newCards.size} new cards detected", noWidow("Match each one to its product")),
        )
        if (reviewCount > 0) add(
            AttentionRow(
                AttentionKind.REVIEW,
                if (reviewCount == 1) "1 message to review" else "$reviewCount messages to review",
                noWidow("Bank SMS not read yet"),
            ),
        )
        if (needsSetup > 0) add(
            AttentionRow(
                AttentionKind.NEEDS_SETUP,
                if (needsSetup == 1) "1 benefit needs setup" else "$needsSetup benefits need setup",
                noWidow(if (needsSetup == 1) "A card detail is missing" else "Some card details are missing"),
            ),
        )
    }

    private const val NBSP = '\u00A0'

    /** Joins the last two words, so a wrapped line never ends with one word on its own. */
    internal fun noWidow(text: String): String {
        val i = text.lastIndexOf(' ')
        return if (i <= 0) text else text.substring(0, i) + NBSP + text.substring(i + 1)
    }

    /** `Lakeshore Harbor Credit x7720`: keeps the digits on the same line as the word before them. */
    internal fun keepLast4(name: String): String {
        val i = name.lastIndexOf(" x")
        if (i <= 0 || name.length == i + 2 || name.substring(i + 2).any { !it.isDigit() }) return name
        return name.substring(0, i) + NBSP + name.substring(i + 1)
    }

    /**
     * `Aurora Credit x4401` for `Northwind Aurora Credit x4401`: drops the issuer when the product name starts with it,
     * for rows that share their width with an amount. Nicknames and generic names are returned unchanged.
     */
    internal fun compactName(id: InstrumentId, name: String, names: Names): String {
        val i = names.instrument(id) ?: return name
        return if (name == names.of(i)) names.shortWithDigits(id) else name
    }

    /** The reason part of an entitlement explanation (`… on {card}: {reason}`), capitalised; the whole text otherwise. */
    internal fun reasonOf(explanation: String): String {
        val i = explanation.indexOf(": ")
        val reason = if (i < 0) explanation else explanation.substring(i + 2)
        return reason.replaceFirstChar { it.uppercase() }
    }

    /** The bracketed usage the engine appends to an unlocked quota (`… (1 of 2 used)`), or null. */
    internal fun usageOf(explanation: String): String? {
        if (!explanation.endsWith(" used)")) return null
        val open = explanation.lastIndexOf(" (")
        return if (open < 0) null else explanation.substring(open + 2, explanation.length - 1)
    }

    /** `noun(type, n)` of catalog-schema.md 4.9. */
    internal fun noun(type: BenefitType, n: Int): String {
        val base = when (type) {
            BenefitType.DOMESTIC_AIRPORT_LOUNGE -> "domestic airport lounge visit"
            BenefitType.INTERNATIONAL_AIRPORT_LOUNGE -> "international airport lounge visit"
            BenefitType.RAILWAY_LOUNGE -> "railway lounge visit"
            else -> "use"
        }
        return if (n == 1) base else base + "s"
    }

    private fun thisPeriod(p: PeriodType): String = when (p) {
        PeriodType.CALENDAR_MONTH -> "this month"
        PeriodType.CALENDAR_QUARTER -> "this quarter"
        PeriodType.CALENDAR_YEAR -> "this year"
        PeriodType.STATEMENT_CYCLE -> "this statement cycle"
        PeriodType.CARD_ANNIVERSARY_YEAR -> "this card year"
    }
}
