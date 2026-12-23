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
    /**
     * The engine's explanation without what the card already shows: the card name (drawn under the title) and, beside
     * a count, the trailing "(1 of 2 used)". Built by [BenefitsPresenter.reason]; shown when the card is opened.
     */
    val reason: String = benefit.explanation,
    /**
     * What the row leads with. Every row of a Benefits section is the same kind of benefit ("Domestic airport lounge
     * access" four times), so the card is the headline ([cardLabel]) and the kind ([kindLabel]) the line under it.
     */
    val headline: String = cardLabel,
    /** The benefit's kind, the row's secondary line: the engine's title ("Domestic airport lounge access"). */
    val kindLabel: String = benefit.title,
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
    /** [supporting] in a few words, for the hero's two columns: "On 3 cards", "₹14,000 to unlock", "All used". */
    val short: String = supporting,
    /** Visits available now, as a number (the sum of [value] across tiles is the hero figure). */
    val count: Int = value.toIntOrNull() ?: 0,
    /** The period's visits across these cards (used or not), the scale of the hero's level meter; 0 when unknown. */
    val quota: Int = 0,
    /** What TalkBack reads for the column: "Airport lounge visits: 4 of 5 left, Visits left on 3 cards". */
    val spoken: String = "$label: $value, $supporting",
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
    /** [message] reports a failure: the screen plays the reject haptic instead of confirm. */
    val messageFailed: Boolean = false,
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
    internal fun cardBenefitRow(e: Entitlement, cardName: String, title: String, today: LocalDate, last4: String = ""): CardBenefitRow {
        val row = CardDetailPresenter.benefitRow(e, title, today)
        return CardBenefitRow(e.instrumentId, cardName, row, reason = reason(row.explanation, cardName, last4, row.count != null))
    }

    /**
     * The engine's explanation shortened for a card that already shows the card name (and the count, when
     * [hasCount]): first [CardDetailPresenter.cardScopedExplanation] ("<what> on <card> x1234: <reason>" keeps the
     * reason); otherwise " on <card name>" is cut out of the sentence. Anything else is kept whole. The engine's
     * wording is otherwise untouched.
     */
    fun reason(explanation: String, cardName: String, last4: String, hasCount: Boolean): String {
        val scoped = CardDetailPresenter.cardScopedExplanation(explanation, last4, hasCount)
        if (scoped != explanation) return scoped
        val on = " on $cardName"
        val at = if (cardName.isBlank()) -1 else explanation.indexOf(on)
        if (at < 0) return explanation
        return (explanation.substring(0, at) + explanation.substring(at + on.length)).trim().ifEmpty { explanation }
    }

    /** One summary tile over the lounge entitlements of [types]; null when no card has such a benefit. */
    private fun summary(key: String, label: String, ents: List<Entitlement>): LoungeSummary? {
        if (ents.isEmpty()) return null
        val open = ents.filter { it.status == EntitlementStatus.UNLOCKED && (it.available ?: 0) > 0 }
        val total = open.sumOf { it.available ?: 0 }
        val cards = open.map { it.instrumentId }.distinct().size
        val nearestGate = ents.filter { it.status == EntitlementStatus.LOCKED }
            .mapNotNull { it.gate?.takeIf { g -> !g.met } }.minByOrNull { it.remainingPaise.value }
        val exhausted = ents.any { it.status == EntitlementStatus.EXHAUSTED }
        val supporting = when {
            total > 0 -> "Visits left on " + plural(cards, "card")
            nearestGate != null -> "Spend ${Format.money(nearestGate.remainingPaise)} more to unlock"
            exhausted -> "All used this period"
            else -> "None available now"
        }
        val short = when {
            total > 0 -> "On " + plural(cards, "card")
            nearestGate != null -> "${Format.money(nearestGate.remainingPaise)} to unlock"
            exhausted -> "All used"
            else -> "None now"
        }
        val quota = ents.sumOf { it.quota ?: 0 }
        val spoken = if (quota > 0) "$label: $total of $quota left, $supporting" else "$label: $total, $supporting"
        return LoungeSummary(key, label, total.toString(), supporting, available = total > 0, short = short, count = total, quota = quota, spoken = spoken)
    }

    fun build(
        catalog: CatalogSnapshot?,
        instruments: List<Instrument>,
        entitlements: EntitlementState?,
        query: String,
        today: LocalDate,
    ): BenefitsUiState {
        val names = Names(catalog, instruments)
        val last4 = instruments.associate { it.id to it.last4 }
        val titles = catalog?.benefitRules?.associate { it.id to it.title }.orEmpty()
        val ents = entitlements?.entitlements.orEmpty()
        val statusOrder = listOf(EntitlementStatus.UNLOCKED, EntitlementStatus.EARNING, EntitlementStatus.IN_PROGRESS,
            EntitlementStatus.ACHIEVED, EntitlementStatus.LOCKED, EntitlementStatus.CAPPED, EntitlementStatus.EXHAUSTED,
            EntitlementStatus.NEEDS_SETUP, EntitlementStatus.INFO, EntitlementStatus.MISSED)

        val loungeEnts = ents.filter { Format.isLounge(it.benefitType) }
        val loungeRows = loungeEnts
            .sortedWith(compareBy<Entitlement>({ statusOrder.indexOf(it.status) }, { -(it.available ?: 0) }, { names.of(it.instrumentId) }))
            .map { e -> cardBenefitRow(e, names.of(e.instrumentId), titles[e.ruleId] ?: Format.benefitType(e.benefitType), today, last4[e.instrumentId].orEmpty()) }
        val other = ents.filter { !Format.isLounge(it.benefitType) }
            .sortedWith(compareBy<Entitlement>({ statusOrder.indexOf(it.status) }, { names.of(it.instrumentId) }))
            .map { e -> cardBenefitRow(e, names.of(e.instrumentId), titles[e.ruleId] ?: Format.benefitType(e.benefitType), today, last4[e.instrumentId].orEmpty()) }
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
