package dev.thecodepapaya.cardmaxxing.ui.benefits

import androidx.compose.runtime.Immutable
import dev.thecodepapaya.cardmaxxing.ui.carddetail.BenefitRow
import dev.thecodepapaya.cardmaxxing.ui.carddetail.BenefitStage
import dev.thecodepapaya.cardmaxxing.ui.carddetail.CardDetailPresenter
import dev.thecodepapaya.cardmaxxing.ui.common.Names
import dev.thecodepapaya.cardmaxxing.ui.format.Format
import dev.thecodepapaya.cardmaxxing.core.benefits.CardBenefits
import dev.thecodepapaya.cardmaxxing.core.model.BenefitType
import dev.thecodepapaya.cardmaxxing.core.model.Entitlement
import dev.thecodepapaya.cardmaxxing.core.model.EntitlementState
import dev.thecodepapaya.cardmaxxing.core.model.EntitlementStatus
import dev.thecodepapaya.cardmaxxing.core.model.Instrument
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentId
import dev.thecodepapaya.cardmaxxing.core.model.catalog.BenefitRule
import dev.thecodepapaya.cardmaxxing.core.model.catalog.CardProgramme
import dev.thecodepapaya.cardmaxxing.core.model.catalog.CatalogSnapshot
import dev.thecodepapaya.cardmaxxing.core.model.catalog.GateMeasuredOver
import dev.thecodepapaya.cardmaxxing.core.model.catalog.LinkZone
import dev.thecodepapaya.cardmaxxing.core.model.catalog.Lounge
import dev.thecodepapaya.cardmaxxing.core.model.catalog.LoungeDirectory
import dev.thecodepapaya.cardmaxxing.core.model.catalog.LoungeKind
import dev.thecodepapaya.cardmaxxing.core.model.catalog.LoungePlace
import dev.thecodepapaya.cardmaxxing.core.model.catalog.LoungeZone
import java.time.LocalDate

/** One benefit on one of the user's cards: the shared [BenefitRow] plus which card it is on. */
@Immutable
data class CardBenefitRow(
    val instrumentId: InstrumentId,
    /** Full card name, "Lakeshore Harbor Credit ending 7720", for TalkBack and the message after a visit is used. */
    val cardName: String,
    val benefit: BenefitRow,
    /** Stable list key. */
    val key: String = benefit.ruleId + "|" + instrumentId.value,
    /** [cardName] as drawn: "ending 7720" stays on one line when the name wraps. */
    val cardLabel: String = Names.keepEnding(cardName),
    /** The card's name without digits, for a row whose card face already shows them. */
    val cardTitle: String = cardName,
    val last4: String = "",
) {
    val type: BenefitType get() = benefit.type
}

/** Benefits of one kind that can be used now, one row per card. */
@Immutable
data class ReadyGroup(val title: String, val rows: List<CardBenefitRow>)

/** How one of the user's cards gets into a lounge, and whether a visit is available on it now. */
@Immutable
data class LoungeAccess(
    val instrumentId: InstrumentId,
    val cardName: String,
    val programme: String,
    val available: Int?,
    /** "2 left", "None left", "Not unlocked yet", or null when there is no count for this card. */
    val availableText: String? = null,
    /** Last four digits, the compact label of the card's chip in the lounge list. */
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
    /** The supporting line: place, and the zone unless the name says it, "Bengaluru · BLR · T1 · Domestic". */
    val detail: String = listOfNotNull(
        place.ifBlank { null },
        // Many are called "Sky Lounge (Domestic)" already.
        zoneLabel?.takeUnless { name.contains(it, ignoreCase = true) },
    ).joinToString(" · ")
}

/** Airport or railway lounges, one run of the grouped list. */
@Immutable
data class LoungeGroup(val key: String, val title: String, val rows: List<LoungeRow>)

/** Lounge visits that can still be used, out of all that the cards give right now. */
@Immutable
data class VisitCount(val left: Int, val of: Int)

/**
 * The one rule for "[VisitCount.left] of [VisitCount.of] visits", for every meter in the app that sums cards:
 * - a card whose visits are open counts its whole quota, used or not;
 * - a card whose visits are all used still counts, with none left, so the total does not shrink as visits are used;
 * - a card that has not unlocked its visits counts for nothing: a locked visit is not a used one.
 */
internal fun visitCount(entitlements: List<Entitlement>): VisitCount {
    val given = entitlements.filter { it.status == EntitlementStatus.UNLOCKED || it.status == EntitlementStatus.EXHAUSTED }
    return VisitCount(left = given.sumOf { it.available ?: 0 }, of = given.sumOf { it.quota ?: 0 })
}

/** One headline tile: lounge visits available now of one kind. */
@Immutable
data class LoungeSummary(
    val key: String,
    /** What is counted: "Domestic airport", "Railway", or "Airport" when it sums domestic and international. */
    val label: String,
    val value: String,
    val supporting: String,
    /** True when at least one visit is available. */
    val available: Boolean,
    /** [supporting] in a few words, for the hero's two columns: "On 3 cards", "₹14,000 more to unlock", "All used for now". */
    val short: String = supporting,
    /** Visits available now, as a number (the sum of [value] across tiles is the hero figure). */
    val count: Int = value.toIntOrNull() ?: 0,
    /** All the visits these cards give right now, used or not; 0 when none is unlocked. */
    val quota: Int = 0,
    /** What TalkBack reads for the column: "Domestic airport lounges: 4 of 5 visits left, on 3 cards". */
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
    /** Tells two messages with the same words apart. */
    val messageId: Int = 0,
    /** Visits being saved right now, by card and kind. */
    val loggingUse: Set<Pair<InstrumentId, BenefitType>> = emptySet(),
    /** [message] reports a failure: the screen plays the reject haptic instead of confirm. */
    val messageFailed: Boolean = false,
    /** At most two tiles: airport and railway lounge visits available now. */
    val summary: List<LoungeSummary> = emptyList(),
    /** [lounges] split into airport and railway runs. */
    val loungeGroups: List<LoungeGroup> = emptyList(),
    /** Lounges reachable before the search filter; decides whether the search field shows. */
    val loungeTotal: Int = 0,
    /** Cards are matched but the benefits engine has not produced a result yet. */
    val entitlementsPending: Boolean = false,
    /**
     * Cards that still need an answer to "Which card is this?". A card the user said is not listed has answered: it
     * is not counted, adds nothing here and is not an error.
     */
    val unmappedCards: Int = 0,
    /** Reading the data failed; the screen offers a retry. */
    val error: Boolean = false,
    /** The user has at least one card that is not hidden, on the list of cards or not. */
    val hasCards: Boolean = false,
) {
    private val all: List<CardBenefitRow> get() = loungeEntitlements + otherBenefits

    /** What can be used now, by kind: each kind is named once, each card under it once. */
    val ready: List<ReadyGroup>
        get() = all.filter { it.benefit.stage == BenefitStage.NOW }.groupBy { it.benefit.title }
            // Every row under it counts visits, so the label only names the kind of lounge.
            .map { (title, rows) -> ReadyGroup(if (Format.isLounge(rows.first().type)) title.removeSuffix(" visits") else title, rows) }

    /** What more spending unlocks, the closest first. */
    val close: List<CardBenefitRow>
        get() = all.filter { it.benefit.stage == BenefitStage.CLOSE }.sortedByDescending { it.benefit.gate?.fraction ?: 0f }

    /** Cashback, points and goals already reached. */
    val earned: List<CardBenefitRow> get() = all.filter { it.benefit.stage == BenefitStage.EARNED }

    /** Used up, out of reach for now, or only worth knowing about. */
    val rest: List<CardBenefitRow> get() = all.filter { it.benefit.stage == BenefitStage.REST }

    /**
     * Nothing to show and nothing coming: no card has a benefit or a lounge on the list. With cards that are all
     * answered this is "No benefits to show yet", not a prompt.
     */
    val isEmpty: Boolean
        get() = !loading && !error && !entitlementsPending &&
            loungeEntitlements.isEmpty() && otherBenefits.isEmpty() && loungeTotal == 0
}

object BenefitsPresenter {

    /** The benefits whose visits are spent in this kind of lounge. */
    private fun typesFor(l: Lounge): Set<BenefitType> = when (l.zone) {
        null -> setOf(BenefitType.RAILWAY_LOUNGE)
        LoungeZone.DOMESTIC -> setOf(BenefitType.DOMESTIC_AIRPORT_LOUNGE, BenefitType.AIRPORT_LOUNGE)
        LoungeZone.INTERNATIONAL -> setOf(BenefitType.INTERNATIONAL_AIRPORT_LOUNGE, BenefitType.AIRPORT_LOUNGE)
        LoungeZone.BOTH -> setOf(BenefitType.DOMESTIC_AIRPORT_LOUNGE, BenefitType.INTERNATIONAL_AIRPORT_LOUNGE, BenefitType.AIRPORT_LOUNGE)
    }

    /** The card's terms do not take [l] of the linked list away: it is no exception, and it is where the visits work. */
    private fun opens(link: CardProgramme, l: Lounge, place: LoungePlace): Boolean {
        val zones = link.zones
        return l.id !in link.except && (zones == null || when {
            place.country != "IN" -> LinkZone.ABROAD in zones
            l.zone == LoungeZone.BOTH -> LinkZone.DOMESTIC in zones || LinkZone.INTERNATIONAL in zones
            l.zone == LoungeZone.DOMESTIC -> LinkZone.DOMESTIC in zones
            l.zone == LoungeZone.INTERNATIONAL -> LinkZone.INTERNATIONAL in zones
            else -> false
        })
    }

    /** [CardDetailPresenter.range]: a date range whose ends are never ambiguous. */
    fun range(start: LocalDate, end: LocalDate, today: LocalDate): String = CardDetailPresenter.range(start, end, today)

    private fun plural(n: Int, one: String, many: String = one + "s") = if (n == 1) "$n $one" else "$n $many"

    internal fun cardBenefitRow(e: Entitlement, names: Names, rule: BenefitRule?, today: LocalDate): CardBenefitRow {
        val card = names.instrument(e.instrumentId)
        val title = rule?.title ?: Format.benefitType(e.benefitType)
        return CardBenefitRow(
            instrumentId = e.instrumentId,
            cardName = names.withEnding(e.instrumentId),
            benefit = CardDetailPresenter.benefitRow(e, title, today, rule, card?.let(names::issuerName)),
            cardTitle = card?.let(names::full) ?: "This card",
            last4 = card?.last4.orEmpty(),
        )
    }

    /** One summary tile over the lounge entitlements of [types]; null when no card has such a benefit. */
    private fun summary(key: String, ents: List<Entitlement>): LoungeSummary? {
        if (ents.isEmpty()) return null
        val types = ents.map { it.benefitType }.toSet()
        val mixed = types.size > 1
        val label = when {
            mixed || BenefitType.AIRPORT_LOUNGE in types -> "Airport"
            BenefitType.RAILWAY_LOUNGE in types -> "Railway"
            BenefitType.INTERNATIONAL_AIRPORT_LOUNGE in types -> "International airport"
            else -> "Domestic airport"
        }
        val visits = visitCount(ents)
        val open = ents.filter { it.status == EntitlementStatus.UNLOCKED && (it.available ?: 0) > 0 }
        val total = visits.left
        val cards = open.map { it.instrumentId }.distinct().size
        // Only spending that still counts: a period that is over cannot be spent towards any more.
        val nearestGate = ents.filter { it.status == EntitlementStatus.LOCKED }
            .mapNotNull { it.gate?.takeIf { g -> !g.met && g.measuredOver == GateMeasuredOver.CURRENT_PERIOD } }.minByOrNull { it.remainingPaise.value }
        val exhausted = ents.any { it.status == EntitlementStatus.EXHAUSTED }
        val supporting = when {
            total > 0 -> "Visits left on " + plural(cards, "card")
            nearestGate != null -> "Spend ${Format.money(nearestGate.remainingPaise)} more to unlock"
            exhausted -> "All used for now"
            else -> "None right now"
        }
        val short = when {
            // One figure over two kinds of lounge says so.
            total > 0 && mixed -> "Domestic and international, on " + plural(cards, "card")
            total > 0 -> "On " + plural(cards, "card")
            nearestGate != null -> "${Format.money(nearestGate.remainingPaise)} more to unlock"
            exhausted -> "All used for now"
            else -> "None right now"
        }
        val spoken = if (total > 0) "$label lounges: $total of ${visits.of} visits left, on ${plural(cards, "card")}" else "$label lounges: no visits left, $supporting"
        return LoungeSummary(key, label, total.toString(), supporting, available = total > 0, short = short, count = total, quota = visits.of, spoken = spoken)
    }

    fun build(
        catalog: CatalogSnapshot,
        directory: LoungeDirectory,
        instruments: List<Instrument>,
        entitlements: EntitlementState?,
        query: String,
        today: LocalDate,
    ): BenefitsUiState {
        val names = Names(catalog, instruments)
        val rules = catalog.benefitRules.associateBy { it.id }
        val ents = entitlements?.entitlements.orEmpty()
        val statusOrder = listOf(EntitlementStatus.UNLOCKED, EntitlementStatus.EARNING, EntitlementStatus.IN_PROGRESS,
            EntitlementStatus.ACHIEVED, EntitlementStatus.LOCKED, EntitlementStatus.CAPPED, EntitlementStatus.EXHAUSTED,
            EntitlementStatus.NEEDS_SETUP, EntitlementStatus.INFO, EntitlementStatus.MISSED)

        val loungeEnts = ents.filter { Format.isLounge(it.benefitType) }
        val loungeRows = loungeEnts
            .sortedWith(compareBy<Entitlement>({ statusOrder.indexOf(it.status) }, { -(it.available ?: 0) }, { names.of(it.instrumentId) }))
            .map { e -> cardBenefitRow(e, names, rules[e.ruleId], today) }
        val other = ents.filter { !Format.isLounge(it.benefitType) }
            .sortedWith(compareBy<Entitlement>({ statusOrder.indexOf(it.status) }, { names.of(it.instrumentId) }))
            .map { e -> cardBenefitRow(e, names, rules[e.ruleId], today) }
        val summary = listOfNotNull(
            summary("airport", loungeEnts.filter { it.benefitType != BenefitType.RAILWAY_LOUNGE }),
            summary("railway", loungeEnts.filter { it.benefitType == BenefitType.RAILWAY_LOUNGE }),
        )

        // Lounges reachable through a programme one of the user's mapped cards is linked to on today's date.
        val activeCards = instruments.filter { it.isCard && !it.archived }
        val cards = activeCards.filter { it.productId != null }
        val withBenefits = CardBenefits.productsWithBenefits(catalog.benefitRules)
        val programmes = directory.programmes.associateBy { it.id }
        val links = catalog.cardProgrammes.filter {
            !today.isBefore(it.effectiveFrom) && (it.effectiveTo == null || !today.isAfter(it.effectiveTo))
        }
        val q = query.trim().lowercase()
        var total = 0
        val lounges = directory.lounges.mapNotNull { l ->
            val types = typesFor(l)
            val at = directory.place(l)
            val lists = l.access.map { it.programme }
            val access = cards.flatMap { c ->
                links.filter { it.productId == c.productId && it.programmeId in lists && opens(it, l, at) }.map { link ->
                    // Only the card's own count for this kind of lounge: airport visits say nothing about railway
                    // lounges, even where one programme opens both.
                    val visits = ents.filter { it.instrumentId == c.id && it.benefitType in types }.maxByOrNull { it.available ?: -1 }
                    val available = visits?.available
                    val text = when {
                        available == null -> null
                        available > 0 -> "$available left"
                        visits.status == EntitlementStatus.LOCKED -> "Not unlocked yet"
                        else -> "None left"
                    }
                    LoungeAccess(c.id, names.withEnding(c), programmes[link.programmeId]?.name ?: link.programmeId, available,
                        availableText = text, last4 = c.last4)
                }
            }.distinctBy { it.instrumentId to it.programme }
                .sortedWith(compareBy({ -(it.available ?: -1) }, { it.cardName }))
            if (access.isEmpty()) return@mapNotNull null
            total++
            val place = listOfNotNull(at.city, at.code, l.terminal).joinToString(" · ")
            if (q.isNotEmpty() && listOf(l.name, at.city, at.code, l.terminal.orEmpty()).none { it.lowercase().contains(q) }) return@mapNotNull null
            val zoneLabel = when {
                l.kind == LoungeKind.RAILWAY -> null
                l.zone == LoungeZone.INTERNATIONAL -> "International"
                l.zone == LoungeZone.DOMESTIC -> "Domestic"
                l.zone == LoungeZone.BOTH -> "Domestic and international"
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
            // Only a card with benefits on the list has a result to wait for.
            entitlementsPending = entitlements == null && cards.any { it.productId in withBenefits },
            // The one rule behind every "Which card is this?" prompt.
            unmappedCards = activeCards.count(names::needsAnswer),
            hasCards = activeCards.isNotEmpty(),
        )
    }
}
