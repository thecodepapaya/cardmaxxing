package app.cccompare.android.ui.home

import androidx.compose.runtime.Immutable
import app.cccompare.android.ui.common.BalanceRow
import app.cccompare.android.ui.common.DueRow
import app.cccompare.android.ui.common.GateRow
import app.cccompare.android.ui.common.Names
import app.cccompare.android.ui.common.balanceRow
import app.cccompare.android.ui.common.gateRow
import app.cccompare.android.ui.common.upcomingDues
import app.cccompare.android.ui.format.Format
import app.cccompare.core.model.BalanceEstimate
import app.cccompare.core.model.BenefitType
import app.cccompare.core.model.BillingCycleEstimate
import app.cccompare.core.model.EntitlementState
import app.cccompare.core.model.EntitlementStatus
import app.cccompare.core.model.Event
import app.cccompare.core.model.Instrument
import app.cccompare.core.model.InstrumentId
import app.cccompare.core.model.RuleShape
import app.cccompare.core.model.catalog.CatalogSnapshot
import app.cccompare.core.model.catalog.GateMeasuredOver
import app.cccompare.core.model.catalog.PeriodType
import java.time.Instant
import java.time.LocalDate
import java.time.format.DateTimeFormatter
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
    /** One line under the headline count: `Across 3 cards · until 31 Dec`, `None available right now`. */
    val summary: String = "",
    /** Set when every contributing card lapses on the same day (then [summary] says it once, not every row). */
    val sharedUntil: String? = null,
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
    val balances: List<BalanceRow> = emptyList(),
    val dues: List<DueRow> = emptyList(),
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
    private val dateLine: DateTimeFormatter = DateTimeFormatter.ofPattern("EEEE, d MMMM", Locale.ENGLISH)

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
                    shortName = if (last4.isNotEmpty()) compactName(c.instrumentId, name, names).removeSuffix(" x$last4") else name,
                    reason = noWidow(reasonOf(why).substringBefore(" (")),
                    usage = usageOf(why),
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
                summary = when {
                    t.available <= 0 -> "None available right now"
                    cards.size == 1 -> "On 1 card"
                    else -> "Across ${cards.size} cards"
                } + (sharedUntil?.let { " · $it" } ?: ""),
                sharedUntil = sharedUntil,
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
                    cardName = keepLast4(compactName(e.instrumentId, names.of(e.instrumentId), names)),
                    gate = it,
                    explanation = e.explanation,
                    type = e.benefitType,
                    unlocks = e.quota?.takeIf { q -> q > 0 }?.let { q ->
                        "Unlocks $q ${noun(e.benefitType, q)}" + (e.period?.type?.let { p -> " " + thisPeriod(p) } ?: "")
                    },
                )
            }
        }

        val active = instruments.filterNot { it.archived }
        val unmapped = active.filter { it.isCard && it.productId == null }
        val needsSetup = ents.count { it.status == EntitlementStatus.NEEDS_SETUP && it.shape != RuleShape.INFO }
        val ranked = totals.sortedByDescending { it.available }
        val headline = ranked.firstOrNull()
        return HomeUiState(
            loading = false,
            benefitTotals = totals,
            gatesInProgress = gates,
            balances = balances.filter { b -> active.any { it.id == b.anchor.instrumentId } }
                .sortedWith(compareBy({ names.of(it.anchor.instrumentId) }, { it.anchor.kind }))
                .map { balanceRow(it, names, now).let { r -> r.copy(instrumentName = keepLast4(compactName(r.instrumentId, r.instrumentName, names))) } },
            dues = upcomingDues(active, events, cycles, names, today).map { it.copy(instrumentName = keepLast4(compactName(it.instrumentId, it.instrumentName, names))) },
            unmappedCards = unmapped.size,
            reviewCount = reviewCount,
            needsSetupCount = needsSetup,
            dateLine = today.format(dateLine),
            catalogReady = catalog != null,
            hasInstruments = active.isNotEmpty(),
            headline = headline,
            moreAvailable = ranked.drop(1).filter { it.available > 0 },
            attention = attention(unmapped.map { keepLast4(names.of(it)) }, reviewCount, needsSetup),
        )
    }

    private fun attention(newCards: List<String>, reviewCount: Int, needsSetup: Int): List<AttentionRow> = buildList {
        if (newCards.isNotEmpty()) add(
            if (newCards.size == 1) AttentionRow(AttentionKind.NEW_CARD, newCards.single(), noWidow("New card · choose which one it is"))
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
        val product = names.product(i.productId)?.shortName ?: return name
        val issuer = names.issuer(i.issuerId)?.shortName ?: return name
        if (name != "$product x${i.last4}" || !product.startsWith("$issuer ")) return name
        return product.removePrefix("$issuer ") + " x" + i.last4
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
