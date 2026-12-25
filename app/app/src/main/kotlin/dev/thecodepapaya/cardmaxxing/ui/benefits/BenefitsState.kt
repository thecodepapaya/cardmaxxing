package dev.thecodepapaya.cardmaxxing.ui.benefits

import androidx.compose.runtime.Immutable
import dev.thecodepapaya.cardmaxxing.ui.carddetail.BenefitRow
import dev.thecodepapaya.cardmaxxing.ui.carddetail.BenefitStage
import dev.thecodepapaya.cardmaxxing.ui.carddetail.CardDetailPresenter
import dev.thecodepapaya.cardmaxxing.ui.common.Names
import dev.thecodepapaya.cardmaxxing.ui.format.Format
import dev.thecodepapaya.cardmaxxing.core.benefits.CardBenefits
import dev.thecodepapaya.cardmaxxing.core.benefits.CardLounges
import dev.thecodepapaya.cardmaxxing.core.model.Event
import dev.thecodepapaya.cardmaxxing.core.model.EventId
import dev.thecodepapaya.cardmaxxing.ui.design.UsedMark
import dev.thecodepapaya.cardmaxxing.core.model.BenefitType
import dev.thecodepapaya.cardmaxxing.core.model.BenefitUsageLogged
import dev.thecodepapaya.cardmaxxing.core.model.Entitlement
import dev.thecodepapaya.cardmaxxing.core.model.EntitlementState
import dev.thecodepapaya.cardmaxxing.core.model.EntitlementStatus
import dev.thecodepapaya.cardmaxxing.core.model.Instrument
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentId
import dev.thecodepapaya.cardmaxxing.core.model.catalog.BenefitRule
import dev.thecodepapaya.cardmaxxing.core.model.catalog.CatalogSnapshot
import dev.thecodepapaya.cardmaxxing.core.model.catalog.GateMeasuredOver
import dev.thecodepapaya.cardmaxxing.core.model.catalog.LoungeDirectory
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

/** Benefits of one kind that are only described, one row per card. */
@Immutable
data class AlsoGroup(val title: String, val rows: List<CardBenefitRow>)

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
    return VisitCount(left = given.sumOf { it.available ?: 0 }, of = given.sumOf { it.availableOf ?: 0 })
}

/** One figure of the hero: the visits of one kind of lounge available now. */
@Immutable
data class LoungeSummary(
    val type: BenefitType,
    /** "Domestic", "International", "Any airport lounge", "Railway". */
    val label: String,
    /** "4", or "Unlimited" when a card has no limit. */
    val value: String,
    /** In a few words: "On 3 cards", "₹14,000 more to unlock", "All used for now". */
    val short: String,
    /** At least one visit is available. */
    val available: Boolean,
    /** Visits available now, and all the visits these cards give right now, used or not: the meter. 0 of 0 for unlimited. */
    val count: Int,
    val quota: Int,
    /** What TalkBack reads: "Domestic lounges: 4 of 5 visits left, on 3 cards". */
    val spoken: String,
) {
    val unlimited: Boolean get() = value == Format.UNLIMITED
}

@Immutable
data class BenefitsUiState(
    val loading: Boolean = true,
    /** Lounge benefits, one per card. */
    val loungeEntitlements: List<CardBenefitRow> = emptyList(),
    /** Every lounge the user's cards open. */
    val lounges: List<LoungeRow> = emptyList(),
    /** Milestones, fee waivers, cashback and rewards, one per card. */
    val otherBenefits: List<CardBenefitRow> = emptyList(),
    /** Last log action result, shown as a snackbar. */
    val message: String? = null,
    /** The marked use [message] is about, for its "Undo". */
    val undo: EventId? = null,
    /** Tells two messages with the same words apart. */
    val messageId: Int = 0,
    /** Uses being saved right now, by [CardBenefitRow.key]. */
    val loggingUse: Set<String> = emptySet(),
    /** [message] reports a failure: the screen plays the reject haptic instead of confirm. */
    val messageFailed: Boolean = false,
    /** One figure per kind of lounge the cards have visits for, airport first. */
    val summary: List<LoungeSummary> = emptyList(),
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

    /** What can be used now, by kind: each kind is named once, each card under it once. Lounges come first, by kind. */
    val ready: List<ReadyGroup>
        get() = all.filter { it.benefit.stage == BenefitStage.NOW }.sortedBy { Format.benefitOrder(it.type) }.groupBy { it.benefit.title }
            // Every row under it counts visits, so the label only names the kind of lounge.
            .map { (title, rows) -> ReadyGroup(if (Format.isLounge(rows.first().type)) title.removeSuffix(" visits") else title, rows) }

    /** What more spending unlocks, the closest first. */
    val close: List<CardBenefitRow>
        get() = all.filter { it.benefit.stage == BenefitStage.CLOSE }.sortedByDescending { it.benefit.gate?.fraction ?: 0f }

    /** Cashback, points and goals already reached. */
    val earned: List<CardBenefitRow> get() = all.filter { it.benefit.stage == BenefitStage.EARNED }

    /** What is not counted (concierge, insurance, offers), by kind. */
    val also: List<AlsoGroup>
        get() = all.filter { it.benefit.stage == BenefitStage.ALSO }.sortedBy { Format.benefitOrder(it.type) }
            .groupBy { it.type }.map { (type, rows) -> AlsoGroup(Format.benefitKind(type) ?: Format.benefitType(type), rows) }

    /** Used up, out of reach for now, or only worth knowing about. */
    val rest: List<CardBenefitRow> get() = all.filter { it.benefit.stage == BenefitStage.REST }

    /**
     * Nothing to show and nothing coming: no card has a benefit or a lounge on the list. With cards that are all
     * answered this is "No benefits to show yet", not a prompt.
     */
    val isEmpty: Boolean
        get() = !loading && !error && !entitlementsPending &&
            all.isEmpty() && lounges.isEmpty()
}

object BenefitsPresenter {

    /** [CardDetailPresenter.range]: a date range whose ends are never ambiguous. */
    fun range(start: LocalDate, end: LocalDate, today: LocalDate): String = CardDetailPresenter.range(start, end, today)

    private fun cardBenefitRow(e: Entitlement, names: Names, rule: BenefitRule?, today: LocalDate, marks: List<UsedMark>, listName: String?): CardBenefitRow {
        val card = names.instrument(e.instrumentId)
        val title = rule?.title ?: Format.benefitType(e.benefitType)
        return CardBenefitRow(
            instrumentId = e.instrumentId,
            cardName = names.withEnding(e.instrumentId),
            benefit = CardDetailPresenter.benefitRow(e, title, today, rule, card?.let(names::issuerName), marks, listName),
            cardTitle = card?.let(names::full) ?: "This card",
            last4 = card?.last4.orEmpty(),
        )
    }

    /** The hero's figure for the lounge entitlements of one kind. */
    private fun summary(type: BenefitType, ents: List<Entitlement>): LoungeSummary {
        val label = when (type) {
            BenefitType.DOMESTIC_AIRPORT_LOUNGE -> "Domestic"
            BenefitType.INTERNATIONAL_AIRPORT_LOUNGE -> "International"
            BenefitType.RAILWAY_LOUNGE -> "Railway"
            else -> "Any airport lounge"
        }
        val lounges = if (type == BenefitType.AIRPORT_LOUNGE) label else "$label lounges"
        fun on(cards: List<Entitlement>) = cards.map { it.instrumentId }.distinct().size.let { if (it == 1) "1 card" else "$it cards" }
        val open = ents.filter { it.status == EntitlementStatus.UNLOCKED }
        val free = open.filter { it.unlimited }
        if (free.isNotEmpty()) {
            return LoungeSummary(type, label, Format.UNLIMITED, "On ${on(free)}", available = true, count = 0, quota = 0, spoken = "$lounges: unlimited visits, on ${on(free)}")
        }
        val visits = visitCount(ents)
        // Only spending that still counts: a period that is over cannot be spent towards any more.
        val nearestGate = ents.filter { it.status == EntitlementStatus.LOCKED }
            .mapNotNull { it.gate?.takeIf { g -> !g.met && g.measuredOver == GateMeasuredOver.CURRENT_PERIOD } }.minByOrNull { it.remainingPaise.value }
        val short = when {
            visits.left > 0 -> "On ${on(open)}"
            nearestGate != null -> "${Format.money(nearestGate.remainingPaise)} more to unlock"
            ents.any { it.status == EntitlementStatus.EXHAUSTED } -> "All used for now"
            else -> "None right now"
        }
        val spoken = if (visits.left > 0) "$lounges: ${visits.left} of ${visits.of} visits left, on ${on(open)}" else "$lounges: no visits left, $short"
        return LoungeSummary(type, label, visits.left.toString(), short, available = visits.left > 0, count = visits.left, quota = visits.of, spoken = spoken)
    }

    fun build(
        catalog: CatalogSnapshot,
        directory: LoungeDirectory,
        instruments: List<Instrument>,
        entitlements: EntitlementState?,
        today: LocalDate,
        /** For the uses the user marked. */
        events: List<Event> = emptyList(),
    ): BenefitsUiState {
        val names = Names(catalog, instruments)
        val rules = catalog.benefitRules.associateBy { it.id }
        val ents = entitlements?.entitlements.orEmpty()
        val statusOrder = listOf(EntitlementStatus.UNLOCKED, EntitlementStatus.EARNING, EntitlementStatus.IN_PROGRESS,
            EntitlementStatus.ACHIEVED, EntitlementStatus.LOCKED, EntitlementStatus.CAPPED, EntitlementStatus.EXHAUSTED,
            EntitlementStatus.NEEDS_SETUP, EntitlementStatus.INFO, EntitlementStatus.MISSED)

        val lounges = CardLounges(catalog, directory, today)
        val rulesOf = catalog.benefitRules.groupBy { it.productId }
        val benefits = instruments.mapNotNull { it.productId }.distinct().associateWith { CardBenefits.of(rulesOf[it].orEmpty(), today) }
        val uses = events.filterIsInstance<BenefitUsageLogged>()
        val listNames = instruments.mapNotNull { it.productId }.distinct().associateWith(lounges::listNames)
        fun row(e: Entitlement) = cardBenefitRow(e, names, rules[e.ruleId], today,
            CardDetailPresenter.marks(e, uses, benefits[e.productId].orEmpty(), today), listNames[e.productId]?.get(e.ruleSeries))

        val loungeEnts = ents.filter { Format.isLounge(it.benefitType) }
        val loungeRows = loungeEnts
            .sortedWith(compareBy<Entitlement>({ statusOrder.indexOf(it.status) }, { !it.unlimited }, { -(it.available ?: 0) }, { names.of(it.instrumentId) }))
            .map(::row)
        val other = ents.filter { !Format.isLounge(it.benefitType) }
            .sortedWith(compareBy<Entitlement>({ statusOrder.indexOf(it.status) }, { names.of(it.instrumentId) }))
            .map(::row)
        // A benefit that waits for a date is no figure: "0 left" would not be true. It is told among the other benefits.
        val summary = loungeEnts.filter { it.status != EntitlementStatus.NEEDS_SETUP }.groupBy { it.benefitType }.entries.sortedBy { Format.benefitOrder(it.key) }.map { (type, of) -> summary(type, of) }

        val activeCards = instruments.filter { it.isCard && !it.archived }
        val withBenefits = CardBenefits.productsWithBenefits(catalog.benefitRules)

        return BenefitsUiState(
            loading = false,
            loungeEntitlements = loungeRows,
            lounges = LoungeFinder.rows(names, lounges, directory, instruments, entitlements),
            otherBenefits = other,
            summary = summary,
            // Only a card with benefits on the list has a result to wait for.
            entitlementsPending = entitlements == null && activeCards.any { it.productId in withBenefits },
            // The one rule behind every "Which card is this?" prompt.
            unmappedCards = activeCards.count(names::needsAnswer),
            hasCards = activeCards.isNotEmpty(),
        )
    }
}
