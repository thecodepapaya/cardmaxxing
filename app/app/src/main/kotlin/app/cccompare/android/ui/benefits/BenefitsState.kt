package app.cccompare.android.ui.benefits

import androidx.compose.runtime.Immutable
import app.cccompare.android.ui.carddetail.BenefitRow
import app.cccompare.android.ui.carddetail.CardDetailPresenter
import app.cccompare.android.ui.common.GateRow
import app.cccompare.android.ui.common.Names
import app.cccompare.android.ui.format.Format
import app.cccompare.core.model.BenefitType
import app.cccompare.core.model.Entitlement
import app.cccompare.core.model.EntitlementState
import app.cccompare.core.model.EntitlementStatus
import app.cccompare.core.model.Instrument
import app.cccompare.core.model.InstrumentId
import app.cccompare.core.model.catalog.CatalogSnapshot
import app.cccompare.core.model.catalog.LoungeKind
import app.cccompare.core.model.catalog.LoungeZone
import app.cccompare.core.model.catalog.PeriodType
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

/** A lounge entitlement on one card, with the one-tap log action when a visit is available. */
@Immutable
data class LoungeEntitlementRow(
    val instrumentId: InstrumentId,
    val cardName: String,
    val type: BenefitType,
    val benefit: BenefitRow,
    /** Stable list key. */
    val key: String = benefit.ruleId + "|" + instrumentId.value,
    /** The big count: visits left now; null when the benefit is locked or needs setup. */
    val count: Int? = null,
    /** What the count means: "of 2 left this quarter". */
    val availableCaption: String? = null,
    /** "Valid till 31 Dec". */
    val validity: String? = null,
    /** Spend still needed to unlock, shown as a progress bar; null once the gate is met (the explanation says how). */
    val pendingGate: GateRow? = null,
)

/** How one of the user's cards gets into a lounge, and whether a visit is available on it now. */
@Immutable
data class LoungeAccess(
    val instrumentId: InstrumentId,
    val cardName: String,
    val programme: String,
    val available: Int?,
    /** "2 left", "None left", or null when the engine has no count for this card. */
    val availableText: String? = null,
    /** Last four digits, the compact label of the card's chip in the lounge list ("x4401"). */
    val last4: String = "",
)

@Immutable
data class LoungeRow(
    val id: String,
    val name: String,
    /** "Bengaluru · BLR · T1". */
    val place: String,
    val kind: LoungeKind,
    val zone: LoungeZone?,
    val access: List<LoungeAccess>,
    /** "Domestic" or "International" for airport lounges; null for railway. */
    val zoneLabel: String? = null,
) {
    /** The supporting line: place and zone, "Bengaluru · BLR · T1 · Domestic". */
    val detail: String = listOfNotNull(place.ifBlank { null }, zoneLabel).joinToString(" · ")
}

/** Airport or railway lounges, one run of the grouped list. */
@Immutable
data class LoungeGroup(val key: String, val title: String, val rows: List<LoungeRow>)

/** One headline tile: lounge visits available now of one kind. */
@Immutable
data class LoungeSummary(
    val key: String,
    val label: String,
    val value: String,
    val supporting: String,
    /** True when at least one visit is available (accent supporting line). */
    val available: Boolean,
)

/** A non-lounge benefit (milestone, fee waiver, cashback) on one card. */
@Immutable
data class OtherBenefitRow(
    val key: String,
    val instrumentId: InstrumentId,
    val cardName: String,
    val benefit: BenefitRow,
    /** Spend gate, without its window when that is the same as the period shown in the footer. */
    val gate: GateRow? = benefit.gate?.let { BenefitsPresenter.dedupeWindow(it, benefit.period) },
    /** Footer caption: usage and period, "1 of 2 used · Period 1 Oct – 31 Dec". */
    val caption: String? = listOfNotNull(benefit.usage, benefit.period?.let { "Period $it" }).joinToString(" · ").ifEmpty { null },
)

@Immutable
data class BenefitsUiState(
    val loading: Boolean = true,
    val query: String = "",
    val loungeEntitlements: List<LoungeEntitlementRow> = emptyList(),
    /** Lounges the user's cards admit, filtered by [query], airport first. */
    val lounges: List<LoungeRow> = emptyList(),
    val otherBenefits: List<OtherBenefitRow> = emptyList(),
    /** Last log action result, shown as a snackbar. */
    val message: String? = null,
    /** At most two tiles: airport and railway lounge visits available now. */
    val summary: List<LoungeSummary> = emptyList(),
    /** [lounges] split into airport and railway runs. */
    val loungeGroups: List<LoungeGroup> = emptyList(),
    /** Lounges reachable before the search filter; decides whether the search field shows. */
    val loungeTotal: Int = 0,
    /** False until the card catalog has been downloaded once. */
    val catalogReady: Boolean = true,
    /** Cards are matched but the benefits engine has not produced a result yet. */
    val entitlementsPending: Boolean = false,
    /** Cards not matched to a catalog product, whose benefits are therefore not counted. */
    val unmappedCards: Int = 0,
    /** Reading the data failed; the screen offers a retry. */
    val error: Boolean = false,
) {
    /** Nothing to show and nothing coming: no matched card has any benefit or lounge. */
    val isEmpty: Boolean
        get() = !loading && !error && catalogReady && !entitlementsPending &&
            loungeEntitlements.isEmpty() && otherBenefits.isEmpty() && loungeTotal == 0
}

object BenefitsPresenter {

    private fun benefitTypeFor(kind: LoungeKind, zone: LoungeZone?): BenefitType = when {
        kind == LoungeKind.RAILWAY -> BenefitType.RAILWAY_LOUNGE
        zone == LoungeZone.INTERNATIONAL -> BenefitType.INTERNATIONAL_AIRPORT_LOUNGE
        else -> BenefitType.DOMESTIC_AIRPORT_LOUNGE
    }

    private fun thisPeriod(type: PeriodType?): String = when (type) {
        PeriodType.CALENDAR_MONTH -> "this month"
        PeriodType.CALENDAR_QUARTER -> "this quarter"
        PeriodType.CALENDAR_YEAR -> "this year"
        PeriodType.STATEMENT_CYCLE -> "this cycle"
        PeriodType.CARD_ANNIVERSARY_YEAR -> "this card year"
        null -> "now"
    }

    /** Drops a gate's "Counted …" window when it repeats the benefit period shown elsewhere on the card. */
    fun dedupeWindow(g: GateRow, period: String?): GateRow = if (g.window == period) g.copy(window = "") else g

    /**
     * A date range whose ends are never ambiguous: "1 Oct – 31 Dec" inside [today]'s year, "1 Jan – 31 Mar 2027" in
     * another single year, and both years when the range crosses one ("5 Aug 2026 – 4 Aug 2027").
     */
    fun range(start: LocalDate, end: LocalDate, today: LocalDate): String = when {
        start.year != end.year -> start.format(dayMonthYear) + " – " + end.format(dayMonthYear)
        end.year == today.year -> start.format(dayMonth) + " – " + end.format(dayMonth)
        else -> start.format(dayMonth) + " – " + end.format(dayMonthYear)
    }

    private val dayMonth = DateTimeFormatter.ofPattern("d MMM", Locale.ENGLISH)
    private val dayMonthYear = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH)

    /** [CardDetailPresenter.benefitRow] with its period and gate window written by [range]. */
    internal fun benefitRow(e: Entitlement, title: String, today: LocalDate): BenefitRow {
        val b = CardDetailPresenter.benefitRow(e, title, today)
        return b.copy(
            period = e.period?.let { range(it.start, it.end, today) },
            gate = b.gate?.let { g -> e.gate?.window?.let { w -> g.copy(window = range(w.start, w.end, today)) } ?: g },
        )
    }

    private fun plural(n: Int, one: String, many: String = one + "s") = if (n == 1) "$n $one" else "$n $many"

    internal fun loungeRow(e: Entitlement, cardName: String, title: String, today: LocalDate): LoungeEntitlementRow {
        val benefit = benefitRow(e, title, today)
        val showCount = e.quota != null && e.available != null &&
            (e.status == EntitlementStatus.UNLOCKED || e.status == EntitlementStatus.EXHAUSTED)
        return LoungeEntitlementRow(
            instrumentId = e.instrumentId,
            cardName = cardName,
            type = e.benefitType,
            benefit = benefit,
            count = if (showCount) e.available else null,
            availableCaption = if (showCount) "of ${e.quota} left ${thisPeriod(e.period?.type)}" else null,
            validity = e.period?.let { "Valid till " + Format.date(it.end, today) },
            pendingGate = benefit.gate?.takeIf { !it.met }?.let { dedupeWindow(it, benefit.period) },
        )
    }

    /** One summary tile over the lounge entitlements of [types]; null when no card has such a benefit. */
    private fun summary(key: String, label: String, ents: List<Entitlement>): LoungeSummary? {
        if (ents.isEmpty()) return null
        val open = ents.filter { it.status == EntitlementStatus.UNLOCKED && (it.available ?: 0) > 0 }
        val total = open.sumOf { it.available ?: 0 }
        val cards = open.map { it.instrumentId }.distinct().size
        val nearestGate = ents.filter { it.status == EntitlementStatus.LOCKED }
            .mapNotNull { it.gate?.takeIf { g -> !g.met } }.minByOrNull { it.remainingPaise.value }
        val supporting = when {
            total > 0 -> "Visits left on " + plural(cards, "card")
            nearestGate != null -> "Spend ${Format.money(nearestGate.remainingPaise)} more to unlock"
            ents.any { it.status == EntitlementStatus.EXHAUSTED } -> "All used this period"
            else -> "None available now"
        }
        return LoungeSummary(key, label, total.toString(), supporting, available = total > 0)
    }

    fun build(
        catalog: CatalogSnapshot?,
        instruments: List<Instrument>,
        entitlements: EntitlementState?,
        query: String,
        today: LocalDate,
    ): BenefitsUiState {
        val names = Names(catalog, instruments)
        val titles = catalog?.benefitRules?.associate { it.id to it.title }.orEmpty()
        val ents = entitlements?.entitlements.orEmpty()
        val statusOrder = listOf(EntitlementStatus.UNLOCKED, EntitlementStatus.EARNING, EntitlementStatus.IN_PROGRESS,
            EntitlementStatus.ACHIEVED, EntitlementStatus.LOCKED, EntitlementStatus.CAPPED, EntitlementStatus.EXHAUSTED,
            EntitlementStatus.NEEDS_SETUP, EntitlementStatus.INFO, EntitlementStatus.MISSED)

        val loungeEnts = ents.filter { Format.isLounge(it.benefitType) }
        val loungeRows = loungeEnts
            .sortedWith(compareBy<Entitlement>({ statusOrder.indexOf(it.status) }, { -(it.available ?: 0) }, { names.of(it.instrumentId) }))
            .map { e -> loungeRow(e, names.of(e.instrumentId), titles[e.ruleId] ?: Format.benefitType(e.benefitType), today) }
        val other = ents.filter { !Format.isLounge(it.benefitType) }
            .sortedWith(compareBy<Entitlement>({ statusOrder.indexOf(it.status) }, { names.of(it.instrumentId) }))
            .map {
                OtherBenefitRow("o|" + it.ruleId + "|" + it.instrumentId.value, it.instrumentId, names.of(it.instrumentId),
                    benefitRow(it, titles[it.ruleId] ?: Format.benefitType(it.benefitType), today))
            }
        val summary = listOfNotNull(
            summary("airport", "Airport lounges", loungeEnts.filter { it.benefitType != BenefitType.RAILWAY_LOUNGE }),
            summary("railway", "Railway lounges", loungeEnts.filter { it.benefitType == BenefitType.RAILWAY_LOUNGE }),
        )

        // Lounges reachable through a programme one of the user's mapped cards is linked to on today's date.
        val activeCards = instruments.filter { it.isCard && !it.archived }
        val cards = activeCards.filter { it.productId != null }
        val programmes = catalog?.loungeProgrammes?.associateBy { it.id }.orEmpty()
        val links = catalog?.cardProgrammes.orEmpty().filter {
            !today.isBefore(it.effectiveFrom) && (it.effectiveTo == null || !today.isAfter(it.effectiveTo))
        }
        val q = query.trim().lowercase()
        var total = 0
        val lounges = catalog?.lounges.orEmpty().mapNotNull { l ->
            val type = benefitTypeFor(l.kind, l.zone)
            val access = cards.flatMap { c ->
                links.filter { it.productId == c.productId && it.programmeId in l.programmeIds }.map { link ->
                    val available = ents.firstOrNull { it.instrumentId == c.id && it.ruleSeries == link.ruleSeries }?.available
                        ?: ents.filter { it.instrumentId == c.id && it.benefitType == type }.mapNotNull { it.available }.maxOrNull()
                    LoungeAccess(c.id, names.of(c), programmes[link.programmeId]?.name ?: link.programmeId, available,
                        availableText = available?.let { if (it > 0) "$it left" else "None left" }, last4 = c.last4)
                }
            }.distinctBy { it.instrumentId to it.programme }
                .sortedWith(compareBy({ -(it.available ?: -1) }, { it.cardName }))
            if (access.isEmpty()) return@mapNotNull null
            total++
            val place = listOfNotNull(l.city, l.locationCode, l.terminal).joinToString(" · ")
            if (q.isNotEmpty() && listOf(l.name, l.city, l.locationCode, l.terminal.orEmpty()).none { it.lowercase().contains(q) }) return@mapNotNull null
            val zoneLabel = when {
                l.kind == LoungeKind.RAILWAY -> null
                l.zone == LoungeZone.INTERNATIONAL -> "International"
                l.zone == LoungeZone.DOMESTIC -> "Domestic"
                else -> null
            }
            LoungeRow(l.id, l.name, place, l.kind, l.zone, access, zoneLabel)
        }.sortedWith(compareBy({ it.kind != LoungeKind.AIRPORT }, { it.place }, { it.name }))

        val groups = listOfNotNull(
            lounges.filter { it.kind == LoungeKind.AIRPORT }.takeIf { it.isNotEmpty() }?.let { LoungeGroup("airport", "Airport", it) },
            lounges.filter { it.kind == LoungeKind.RAILWAY }.takeIf { it.isNotEmpty() }?.let { LoungeGroup("railway", "Railway", it) },
        )

        return BenefitsUiState(
            loading = false,
            query = query,
            loungeEntitlements = loungeRows,
            lounges = lounges,
            otherBenefits = other,
            summary = summary,
            loungeGroups = groups,
            loungeTotal = total,
            catalogReady = catalog != null,
            entitlementsPending = catalog != null && entitlements == null && cards.isNotEmpty(),
            unmappedCards = activeCards.count { it.productId == null },
        )
    }
}
