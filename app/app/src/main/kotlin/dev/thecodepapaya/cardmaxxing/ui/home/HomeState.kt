package dev.thecodepapaya.cardmaxxing.ui.home

import androidx.compose.runtime.Immutable
import dev.thecodepapaya.cardmaxxing.ui.benefits.visitCount
import dev.thecodepapaya.cardmaxxing.ui.carddetail.CardDetailPresenter
import dev.thecodepapaya.cardmaxxing.ui.common.DueRow
import dev.thecodepapaya.cardmaxxing.ui.common.GateRow
import dev.thecodepapaya.cardmaxxing.ui.common.Ledger
import dev.thecodepapaya.cardmaxxing.ui.common.Names
import dev.thecodepapaya.cardmaxxing.ui.common.gateRow
import dev.thecodepapaya.cardmaxxing.ui.common.upcomingDues
import dev.thecodepapaya.cardmaxxing.ui.design.GlyphFace
import dev.thecodepapaya.cardmaxxing.ui.design.ReadingUi
import dev.thecodepapaya.cardmaxxing.ui.design.Tone
import dev.thecodepapaya.cardmaxxing.ui.format.Format
import dev.thecodepapaya.cardmaxxing.ui.source.NowListedOffer
import dev.thecodepapaya.cardmaxxing.ui.source.ReviewEntry
import dev.thecodepapaya.cardmaxxing.ui.spend.SpendPeriod
import dev.thecodepapaya.cardmaxxing.ui.spend.SpendPresenter
import dev.thecodepapaya.cardmaxxing.core.benefits.CardBenefits
import dev.thecodepapaya.cardmaxxing.core.model.BenefitType
import dev.thecodepapaya.cardmaxxing.core.model.BillingCycleEstimate
import dev.thecodepapaya.cardmaxxing.core.model.EntitlementState
import dev.thecodepapaya.cardmaxxing.core.model.EntitlementStatus
import dev.thecodepapaya.cardmaxxing.core.model.DateWindow
import dev.thecodepapaya.cardmaxxing.core.model.Event
import dev.thecodepapaya.cardmaxxing.core.model.Instrument
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentId
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentKind
import dev.thecodepapaya.cardmaxxing.core.model.Refund
import dev.thecodepapaya.cardmaxxing.core.model.ReviewReason
import dev.thecodepapaya.cardmaxxing.core.model.RuleShape
import dev.thecodepapaya.cardmaxxing.core.model.Spend
import dev.thecodepapaya.cardmaxxing.core.model.catalog.CatalogSnapshot
import dev.thecodepapaya.cardmaxxing.core.model.catalog.GateMeasuredOver
import dev.thecodepapaya.cardmaxxing.core.model.catalog.PeriodType
import dev.thecodepapaya.cardmaxxing.core.model.isUnconverted
import dev.thecodepapaya.cardmaxxing.core.model.serialization.indiaDate
import java.time.LocalDate
import java.time.YearMonth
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
    /** One line under the headline count: `On 3 cards · use by 31 Dec`. */
    val summary: String = "",
    /** Set when every contributing card lapses on the same day (then [summary] says it once, not every row). */
    val sharedUntil: String? = null,
    /** The contributing cards' faces, in [byCard] order, for the collapsed "Which cards" row. */
    val faces: List<GlyphFace> = byCard.map { GlyphFace(it.last4, it.instrumentId) },
    /** The period's quota across the contributing cards (used or not): the scale of the headline's level meter; 0 when unknown. */
    val quota: Int = 0,
    /** [available] as drawn, or "Unlimited" when a card has no limit. */
    val figure: String = available.toString(),
) {
    val unlimited: Boolean get() = figure == Format.UNLIMITED
    val usable: Boolean get() = unlimited || available > 0
}

@Immutable
data class ContributionRow(
    val instrumentId: InstrumentId,
    val cardName: String,
    val available: Int,
    val until: String,
    /** The engine's explanation of this card's share, verbatim. */
    val why: String,
    val last4: String = "",
    /** Compact [cardName] without the trailing ` ending 1234` (`Aurora Credit`), for rows whose card glyph shows the digits. */
    val shortName: String = cardName,
    /** Why the card gives it, in the words Card detail and Benefits use: `Comes with your card.` */
    val reason: String = why,
    /** Usage the engine appends in brackets, if any: `1 of 2 used`. */
    val usage: String? = null,
    /** Faint third line of the row: usage, plus [until] when the cards lapse on different days. */
    val caption: String? = null,
    /** The unit after the trailing count, agreeing with [available]: `visit`, `visits`, `uses`. */
    val availableUnit: String = "",
    /** [available] as drawn, or "Unlimited". */
    val figure: String = available.toString(),
)

/**
 * One bill on Home: [DueRow] plus everything the row draws, worked out here so composition only lays out. Either one the
 * bank texted, or ([predicted]) one the app only expects, which reads as an estimate. [urgency] is amber from today to
 * three days ahead and red once overdue (ui-design.md "Due"); an expected bill is never urgent.
 */
@Immutable
data class HomeDueRow(
    val instrumentId: InstrumentId,
    /** `Aurora Credit ending 4401`: what TalkBack reads. */
    val instrumentName: String,
    val dueDate: LocalDate,
    val dueDateText: String,
    val whenText: String,
    val amount: String?,
    val minimumDue: String?,
    val urgency: Tone,
    /** Date badge parts: `23`, `Dec`. */
    val day: String,
    val month: String,
    /** `Aurora ··4401`: what the row draws, so the amount stays on the first line. */
    val shortName: String = instrumentName,
    val minimumPaid: Boolean = false,
    val predicted: Boolean = false,
)

/** The hero: what was spent this month, on every card and account (the same figure Spend opens with). */
@Immutable
data class SpentThisMonth(
    val amount: String,
    /** One line that gives the figure meaning: `₹2,000 less than this time last month`, else the dates it covers. */
    val caption: String,
    /** Set when some of this month's bank messages could not be read, so the figure may be short: `2 messages not counted`. */
    val note: String? = null,
    /** `+ USD 25.00 not in rupees yet`: what [amount] leaves out. */
    val foreignNote: String? = null,
)

/** A benefit a little more spending would unlock: what to spend, by when, and what it gives. */
@Immutable
data class GateWatchRow(
    val instrumentId: InstrumentId,
    val ruleId: String,
    val title: String,
    val cardName: String,
    val gate: GateRow,
    /** `Spend ₹14,000 more by 31 Dec`. */
    val ask: String,
    /** What that gives: `Unlocks 1 railway lounge visit`, or the benefit's title when it is not counted in uses. */
    val reward: String,
    val type: BenefitType = BenefitType.OTHER,
)

/**
 * Something on Home only the user can supply, in the order Home offers them: a card that still needs an answer, a card
 * the list of cards has since gained ("Now listed"), a bill date.
 */
enum class AttentionKind { NEW_CARD, NOW_LISTED, NEEDS_SETUP }

/** [card] is set for [AttentionKind.NOW_LISTED]: the row draws that card's glyph. */
@Immutable
data class AttentionRow(val kind: AttentionKind, val title: String, val body: String, val card: GlyphFace? = null)

@Immutable
data class HomeUiState(
    val loading: Boolean = true,
    /** The screen's one hero. Null only while loading or after an error. */
    val spent: SpentThisMonth? = null,
    val benefitTotals: List<BenefitTotalRow> = emptyList(),
    val gatesInProgress: List<GateWatchRow> = emptyList(),
    /** Bills the bank has stated and that still need paying, the soonest first. */
    val dues: List<HomeDueRow> = emptyList(),
    /** Bills only expected so far, and soon. Listed after [dues], marked as estimates and never added to them. */
    val laterBills: List<HomeDueRow> = emptyList(),
    /** Any active credit card: without one there are no bills to talk about, so the section is left out. */
    val hasCreditCards: Boolean = false,
    /** Any active card (not only bank accounts): without one the benefits section is left out. */
    val hasCards: Boolean = false,
    /** Any spend or refund at all, in any month, on a card or account that is not hidden. */
    val hasActivity: Boolean = false,
    /** Past bank messages are still being read, so figures may still grow. */
    val readingMessages: Boolean = false,
    /** How far that reading is; null until the messages are counted. */
    val reading: ReadingUi? = null,
    /** Cards that still need an answer to "Which card is this?" (ui-design.md "Cards layout"); one the user said is not listed is not counted. */
    val unmappedCards: Int = 0,
    /**
     * Whether "Ready to use" is on the screen. False when every card is answered and none has benefits on the list
     * of cards: Home then neither asks again nor explains.
     */
    val showBenefits: Boolean = true,
    /** Unread bank messages the user can do something about: the dot on the Settings icon. */
    val reviewCount: Int = 0,
    val needsSetupCount: Int = 0,
    /** `Wednesday, 23 December`: the large title's subtitle. */
    val dateLine: String = "",
    /** At least one active card or account is known. False means the whole screen shows its empty state. */
    val hasInstruments: Boolean = false,
    /** The benefit type with the most to use now. Null when there is nothing to use. */
    val headline: BenefitTotalRow? = null,
    /** Other benefit types with something available, below the headline. */
    val moreAvailable: List<BenefitTotalRow> = emptyList(),
    /** What only the user can supply, the most useful first. The screen shows one at a time. */
    val attention: List<AttentionRow> = emptyList(),
    /** Set when the screen could not load; the screen shows an error state with a retry. */
    val error: String? = null,
)

object HomePresenter {
    private val dateLine: DateTimeFormatter = DateTimeFormatter.ofPattern("EEEE, d'\u00A0'MMMM", Locale.ENGLISH)

    /** `Wednesday, 23 December`. Also used for the loading state, so the title block never shifts. */
    fun dateLine(today: LocalDate): String = today.format(dateLine)

    fun build(
        catalog: CatalogSnapshot,
        instruments: List<Instrument>,
        events: List<Event>,
        cycles: List<BillingCycleEstimate>,
        entitlements: EntitlementState?,
        reviewCount: Int,
        today: LocalDate,
        readingMessages: Boolean = false,
        notCounted: Int = 0,
        /** "Now listed" offers, the first one to show first ([dev.thecodepapaya.cardmaxxing.ui.source.UiSource.nowListedOffers]). */
        offers: List<NowListedOffer> = emptyList(),
    ): HomeUiState {
        val names = Names(catalog, instruments)
        val counted = Ledger.counted(events, instruments)
        val ents = entitlements?.entitlements.orEmpty()
        val ruleTitles = catalog.benefitRules.associate { it.id to it.title }
        val rules = catalog.benefitRules.associateBy { it.id }

        val totals = entitlements?.totals.orEmpty().map { t ->
            val unlimited = ents.filter { it.benefitType == t.benefitType && it.unlimited && it.status == EntitlementStatus.UNLOCKED }
            val counted = t.contributions.map { c ->
                val entitlement = ents.firstOrNull { it.instrumentId == c.instrumentId && it.ruleId == c.ruleId }
                val why = entitlement?.explanation.orEmpty()
                val reason = entitlement?.let {
                    CardDetailPresenter.benefitRow(it, ruleTitles[it.ruleId] ?: Format.benefitType(it.benefitType), today, rules[it.ruleId]).explanation
                }.orEmpty()
                val name = names.of(c.instrumentId)
                val last4 = names.instrument(c.instrumentId)?.let(names::ending).orEmpty()
                ContributionRow(
                    instrumentId = c.instrumentId,
                    cardName = name,
                    available = c.available,
                    until = "use by " + Format.date(c.periodEnd, today),
                    why = why,
                    last4 = last4,
                    shortName = if (last4.isNotEmpty()) names.short(c.instrumentId) else name,
                    reason = noWidow(reason),
                    usage = usageOf(why),
                    availableUnit = shortNoun(t.benefitType, c.available),
                )
            }
            // Cards without a limit come first: they are what the figure says.
            val free = unlimited.map { e ->
                val name = names.of(e.instrumentId)
                val last4 = names.instrument(e.instrumentId)?.let(names::ending).orEmpty()
                ContributionRow(
                    instrumentId = e.instrumentId, cardName = name, available = 0, until = "", why = e.explanation, last4 = last4,
                    shortName = if (last4.isNotEmpty()) names.short(e.instrumentId) else name,
                    reason = noWidow(CardDetailPresenter.benefitRow(e, ruleTitles[e.ruleId] ?: Format.benefitType(e.benefitType), today, rules[e.ruleId]).explanation),
                    availableUnit = shortNoun(e.benefitType, 0), figure = Format.UNLIMITED,
                )
            }
            val cards = free + counted
            val sharedUntil = if (free.isEmpty()) cards.map { it.until }.distinct().singleOrNull() else null
            val withCaptions = cards.map { c ->
                c.copy(caption = listOfNotNull(c.usage, c.until.takeIf { sharedUntil == null && it.isNotEmpty() }).joinToString(" · ").ifEmpty { null }
                    ?.replaceFirstChar { it.uppercase() })
            }
            BenefitTotalRow(
                type = t.benefitType,
                title = Format.benefitType(t.benefitType),
                available = t.available,
                explanation = t.explanation,
                byCard = withCaptions,
                unit = noWidow(noun(t.benefitType, if (free.isEmpty()) t.available else 0)),
                label = if (Format.benefitKind(t.benefitType) == null || t.benefitType == BenefitType.MEET_AND_GREET) Format.benefitType(t.benefitType)
                else noWidow(noun(t.benefitType, if (free.isEmpty()) t.available else 0)).replaceFirstChar { it.uppercase() },
                // Each part keeps its words together, so large text wraps only between parts.
                summary = listOfNotNull(
                    when {
                        free.size == 1 -> "On 1 card"
                        free.isNotEmpty() -> "On ${free.size} cards"
                        t.available <= 0 -> "None left right now"
                        cards.size == 1 -> "On 1 card"
                        else -> "On ${cards.size} cards"
                    },
                    "${t.available} more on other cards".takeIf { free.isNotEmpty() && t.available > 0 },
                    sharedUntil,
                ).joinToString(" · ") { it.replace(' ', NBSP) },
                sharedUntil = sharedUntil,
                // The one rule Benefits uses too, so both screens show the same meter.
                quota = if (free.isEmpty()) visitCount(ents.filter { it.benefitType == t.benefitType }).of else 0,
                figure = if (free.isEmpty()) t.available.toString() else Format.UNLIMITED,
            )
        }

        val gated = ents.filter {
            val g = it.gate
            g != null && !g.met && g.measuredOver == GateMeasuredOver.CURRENT_PERIOD &&
                (it.status == EntitlementStatus.LOCKED || it.status == EntitlementStatus.IN_PROGRESS)
        }
        val gates = gated.mapNotNull { e ->
            val end = e.gate?.window?.end ?: return@mapNotNull null
            gateRow(e, today)?.let { g ->
                val title = ruleTitles[e.ruleId] ?: Format.benefitType(e.benefitType)
                GateWatchRow(
                    instrumentId = e.instrumentId,
                    ruleId = e.ruleId,
                    title = title,
                    cardName = Names.keepEnding(names.shortWithDigits(e.instrumentId)),
                    gate = g,
                    ask = "Spend ${g.remaining} more by ${Format.date(end, today)}",
                    reward = when (val q = e.quota) {
                        null -> if (e.unlimited) noWidow("Unlocks unlimited ${noun(e.benefitType, 0)}") else title
                        else -> noWidow("Unlocks $q ${noun(e.benefitType, q)}")
                    },
                    type = e.benefitType,
                )
            }
        }.filter { it.gate.fraction >= ALMOST_THERE }.sortedByDescending { it.gate.fraction }.take(1)

        val active = instruments.filterNot { it.archived }
        // The one rule behind every "Which card is this?" prompt: a card the user said is not listed has answered.
        val unmapped = active.filter(names::needsAnswer)
        val withBenefits = CardBenefits.productsWithBenefits(catalog.benefitRules)
        val cardsHaveBenefits = active.any { it.isCard && it.productId in withBenefits }
        // Only what the user can supply: the bill date is set in Settings; a card's anniversary cannot be entered yet.
        val rulePeriods = catalog.benefitRules.associate { it.id to it.period }
        val needsSetup = ents.count {
            it.status == EntitlementStatus.NEEDS_SETUP && it.shape != RuleShape.INFO && rulePeriods[it.ruleId] == PeriodType.STATEMENT_CYCLE
        }
        val ranked = totals.filter { it.usable }.sortedWith(compareBy({ !it.unlimited }, { -it.available }))
        val headline = ranked.firstOrNull()
        val (expected, stated) = upcomingDues(active, events, cycles, names, today).partition { it.predicted }
        // With nothing to use yet the benefits card itself asks which card it is, so the attention row would repeat it.
        val benefitsCardAsks = headline == null
        // An offer for a card that is hidden, or has a card from the list by now, has nothing left to ask.
        val offer = offers.firstOrNull { o -> active.any { it.id == o.card.id && it.unlisted } }
        return HomeUiState(
            loading = false,
            spent = spentThisMonth(counted, today, readingMessages, notCounted),
            benefitTotals = totals,
            gatesInProgress = gates,
            dues = stated.map { due(it, today, names) },
            // An expected bill is worth a row only when it is close; before that the card's own page has it.
            laterBills = expected.filter { !it.dueDate.isAfter(today.plusDays(EXPECTED_WITHIN_DAYS)) }
                .take(MAX_LATER_BILLS).map { due(it, today, names) },
            hasActivity = counted.any { it is Spend || it is Refund },
            hasCreditCards = active.any { it.kind == InstrumentKind.CREDIT_CARD && !it.isAbroad },
            hasCards = active.any { it.isCard },
            readingMessages = readingMessages,
            unmappedCards = unmapped.size,
            showBenefits = headline != null || unmapped.isNotEmpty() || cardsHaveBenefits,
            reviewCount = reviewCount,
            needsSetupCount = needsSetup,
            dateLine = today.format(dateLine),
            hasInstruments = active.isNotEmpty(),
            headline = headline,
            moreAvailable = ranked.drop(1).take(MAX_MORE_BENEFITS),
            attention = attention(if (benefitsCardAsks) emptyList() else unmapped.map { Names.keepEnding(names.of(it)) }, offer, needsSetup, names),
        )
    }

    /** Home nudges only when a benefit is this close; anything further off stays on Benefits, so the app never pushes spending. */
    private const val ALMOST_THERE = 0.8f
    private const val MAX_MORE_BENEFITS = 2
    private const val MAX_LATER_BILLS = 2

    /** Three weeks: a bill falls due about 18 to 20 days after its statement, so this is when the bank's text is about to come. */
    private const val EXPECTED_WITHIN_DAYS = 21L

    /**
     * Net spend this month over [events] ([Ledger.counted]), with [Ledger.totals]' rule, so it equals the total Spend
     * opens with. [notCounted] is how many of this month's messages could not be read. The caption compares it with the same days of last month, but only when the phone has messages from before
     * last month began: with less history last month's figure would be too low and the comparison false.
     */
    internal fun spentThisMonth(events: List<Event>, today: LocalDate, readingMessages: Boolean, notCounted: Int = 0): SpentThisMonth {
        val month = SpendPeriod.THIS_MONTH.window(today)
        val totals = Ledger.totals(events, null, month, today)
        val net = totals.net
        return SpentThisMonth(
            amount = Format.money(net),
            caption = when {
                readingMessages -> noWidow("So far. We're still reading your bank messages")
                totals.spendCount == 0 -> noWidow("No spends found yet this month")
                // Refunds took everything off: there were spends, so the zero says why.
                net.value == 0L && totals.refunds.value > 0 -> noWidow("After ${Format.money(totals.refunds)} in refunds")
                else -> againstLastMonth(events, net.value, today) ?: SpendPresenter.windowLabel(month.start, today, today)
            },
            foreignNote = Format.foreignNote(events.filter { Ledger.inWindow(it, null, month, today) }),
            note = when {
                notCounted <= 0 -> null
                notCounted == 1 -> "1 message not counted"
                else -> "$notCounted messages not counted"
            },
        )
    }

    private fun againstLastMonth(events: List<Event>, net: Long, today: LocalDate): String? {
        val last = YearMonth.from(today).minusMonths(1)
        val start = last.atDay(1)
        if (events.none { it.occurredAt.indiaDate().isBefore(start) }) return null
        val sameDays = DateWindow(start, last.atDay(minOf(today.dayOfMonth, last.lengthOfMonth())))
        val before = Ledger.totals(events, null, sameDays, today).net.value
        if (before == 0L) return null
        // Payments with no rupee value are in neither figure, so "less" or "more" could be wrong.
        if (events.any { it.isUnconverted && it is Spend && (Ledger.inWindow(it, null, sameDays, today) || Ledger.inWindow(it, null, Ledger.month(today), today)) }) return null
        val by = SpendPresenter.wholeRupees(kotlin.math.abs(net - before))
        return when {
            by == SpendPresenter.wholeRupees(0) -> noWidow("About the same as this time last month")
            net > before -> noWidow("$by more than this time last month")
            else -> noWidow("$by less than this time last month")
        }
    }

    /**
     * How many messages the app couldn't read are worth raising on Home. Ones the user chose not to share stay on the
     * Review screen only: they have already answered.
     */
    internal fun needingTheUser(queue: List<ReviewEntry>): Int =
        queue.count { it.item.reason != ReviewReason.UPLOAD_DECLINED }

    /**
     * How many of this month's messages could not be read, so may be missing from the month's total. Unlike
     * [needingTheUser] it includes the ones the user chose not to share: those are not counted either.
     */
    internal fun notCountedThisMonth(queue: List<ReviewEntry>, today: LocalDate): Int {
        val month = Ledger.month(today)
        return queue.count { e -> e.item.resolvedAt == null && e.sms.receivedAt.indiaDate().let { it in month && !it.isAfter(today) } }
    }

    private val monthShort: DateTimeFormatter = DateTimeFormatter.ofPattern("MMM", Locale.ENGLISH)

    /** A bill row with its names, urgency and badge text. An expected bill says "around" its date. */
    internal fun due(row: DueRow, today: LocalDate, names: Names): HomeDueRow {
        val days = ChronoUnit.DAYS.between(today, row.dueDate)
        return HomeDueRow(
            instrumentId = row.instrumentId,
            instrumentName = Names.keepEnding(names.shortWithDigits(row.instrumentId)),
            dueDate = row.dueDate,
            dueDateText = row.dueDateText,
            whenText = if (row.predicted) "around ${row.dueDateText}" else row.whenText,
            amount = row.amount,
            minimumDue = row.minimumDue,
            urgency = if (row.predicted) Tone.Neutral else dueTone(days),
            day = row.dueDate.dayOfMonth.toString(),
            month = row.dueDate.format(monthShort),
            shortName = names.tight(row.instrumentId),
            minimumPaid = row.minimumPaid,
            predicted = row.predicted,
        )
    }

    /** Red once overdue, amber from today to three days ahead, otherwise plain. */
    internal fun dueTone(daysUntilDue: Long): Tone = when {
        daysUntilDue < 0 -> Tone.Negative
        daysUntilDue <= 3 -> Tone.Warning
        else -> Tone.Neutral
    }

    /** The same bill moved to [date], with its wording and urgency redone (previews of near and overdue bills). */
    internal fun redate(row: HomeDueRow, date: LocalDate, today: LocalDate): HomeDueRow = row.copy(
        dueDate = date,
        dueDateText = Format.date(date, today),
        whenText = Format.dueIn(date, today),
        urgency = dueTone(ChronoUnit.DAYS.between(today, date)),
        day = date.dayOfMonth.toString(),
        month = date.format(monthShort),
    )

    /** The unit after a per-card count: `visit`, `visits`, `round`, `uses`. */
    internal fun shortNoun(type: BenefitType, n: Int): String = Format.uses(n, type).substringAfter(' ')

    private fun attention(newCards: List<String>, offer: NowListedOffer?, needsSetup: Int, names: Names): List<AttentionRow> = buildList {
        if (newCards.isNotEmpty()) add(
            if (newCards.size == 1) AttentionRow(AttentionKind.NEW_CARD, "Which card is this?", newCards.single())
            else AttentionRow(AttentionKind.NEW_CARD, "Which cards are these?", "${newCards.size} new cards found"),
        )
        if (offer != null) add(
            // The same row as at the top of Cards: the card, then the question.
            AttentionRow(
                AttentionKind.NOW_LISTED,
                names.full(offer.card),
                noWidow(Format.nowListed(offer.bank.shortName) + " " + Format.NOW_LISTED_ASK),
                card = GlyphFace(offer.card.last4, offer.card.id),
            ),
        )
        if (needsSetup > 0) add(
            AttentionRow(AttentionKind.NEEDS_SETUP, "Add your bill date", "Needed to count some benefits"),
        )
    }

    private const val NBSP = '\u00A0'

    /** Joins the last two words, so a wrapped line never ends with one word on its own. */
    internal fun noWidow(text: String): String {
        val i = text.lastIndexOf(' ')
        return if (i <= 0) text else text.substring(0, i) + NBSP + text.substring(i + 1)
    }

    /** The bracketed usage the engine appends to an unlocked quota (`… (1 of 2 used)`), or null. */
    internal fun usageOf(explanation: String): String? {
        if (!explanation.endsWith(" used)")) return null
        val open = explanation.lastIndexOf(" (")
        return if (open < 0) null else explanation.substring(open + 2, explanation.length - 1)
    }

    /** What a count counts, in the words every screen uses (ui-design.md "Voice and wording"). */
    internal fun noun(type: BenefitType, n: Int): String = Format.benefitNoun(type, n)
}
