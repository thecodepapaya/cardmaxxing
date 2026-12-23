package dev.thecodepapaya.cardmaxxing.ui.benefits

import androidx.compose.runtime.Immutable
import dev.thecodepapaya.cardmaxxing.ui.carddetail.BenefitRow
import dev.thecodepapaya.cardmaxxing.ui.carddetail.CardDetailPresenter
import dev.thecodepapaya.cardmaxxing.ui.common.Names
import dev.thecodepapaya.cardmaxxing.ui.format.Format
import dev.thecodepapaya.cardmaxxing.ui.home.HomePresenter
import dev.thecodepapaya.cardmaxxing.core.model.BenefitType
import dev.thecodepapaya.cardmaxxing.core.model.Entitlement
import dev.thecodepapaya.cardmaxxing.core.model.EntitlementState
import dev.thecodepapaya.cardmaxxing.core.model.EntitlementStatus
import dev.thecodepapaya.cardmaxxing.core.model.Instrument
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentId
import dev.thecodepapaya.cardmaxxing.core.model.catalog.CatalogSnapshot
import dev.thecodepapaya.cardmaxxing.core.model.catalog.LoungeKind
import dev.thecodepapaya.cardmaxxing.core.model.catalog.LoungeZone
import java.time.LocalDate

/**
 * One benefit on one of the user's cards, as the Benefits screen lists it: the shared [BenefitRow] (count, caption,
 * gate and explanation are the same as on Card detail) plus which card it is on.
 */
@Immutable
data class CardBenefitRow(
    val instrumentId: InstrumentId,
    /** Full card name, "Lakeshore Harbor Credit x7720", for TalkBack and the log action's message. */
    val cardName: String,
    val benefit: BenefitRow,
    /** Stable list key. */
    val key: String = benefit.ruleId + "|" + instrumentId.value,
    /** [cardName] as drawn: a no-break space keeps "x7720" with the word before it when the name wraps. */
    val cardLabel: String = HomePresenter.keepLast4(cardName),
) {
    val type: BenefitType get() = benefit.type
}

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
    /** True when at least one visit is available. */
    val available: Boolean,
)

@Immutable
data class BenefitsUiState(
    val loading: Boolean = true,
    val query: String = "",
    /** Lounge benefits, one per card. */
    val loungeEntitlements: List<CardBenefitRow> = emptyList(),
    /** Lounges the user's cards admit, filtered by [query], airport first. */
    val lounges: List<LoungeRow> = emptyList(),
    /** Milestones, fee waivers, cashback and rewards, one per card. */
    val otherBenefits: List<CardBenefitRow> = emptyList(),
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

    /** [CardDetailPresenter.range]: a date range whose ends are never ambiguous. */
    fun range(start: LocalDate, end: LocalDate, today: LocalDate): String = CardDetailPresenter.range(start, end, today)

    private fun plural(n: Int, one: String, many: String = one + "s") = if (n == 1) "$n $one" else "$n $many"

    /** One benefit on one card: the shared [CardDetailPresenter.benefitRow] with the card it is on. */
    internal fun cardBenefitRow(e: Entitlement, cardName: String, title: String, today: LocalDate): CardBenefitRow =
        CardBenefitRow(e.instrumentId, cardName, CardDetailPresenter.benefitRow(e, title, today))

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
            .map { e -> cardBenefitRow(e, names.of(e.instrumentId), titles[e.ruleId] ?: Format.benefitType(e.benefitType), today) }
        val other = ents.filter { !Format.isLounge(it.benefitType) }
            .sortedWith(compareBy<Entitlement>({ statusOrder.indexOf(it.status) }, { names.of(it.instrumentId) }))
            .map { e -> cardBenefitRow(e, names.of(e.instrumentId), titles[e.ruleId] ?: Format.benefitType(e.benefitType), today) }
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
