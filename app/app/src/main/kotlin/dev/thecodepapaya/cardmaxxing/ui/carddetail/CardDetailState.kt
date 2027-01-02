package dev.thecodepapaya.cardmaxxing.ui.carddetail

import androidx.compose.runtime.Immutable
import dev.thecodepapaya.cardmaxxing.core.model.AccountKind
import dev.thecodepapaya.cardmaxxing.ui.benefits.LoungeFinder
import dev.thecodepapaya.cardmaxxing.ui.benefits.LoungeRow
import dev.thecodepapaya.cardmaxxing.ui.design.UsedMark
import dev.thecodepapaya.cardmaxxing.core.benefits.CardLounges
import dev.thecodepapaya.cardmaxxing.core.benefits.LoungeLists
import dev.thecodepapaya.cardmaxxing.core.model.BenefitUsageLogged
import dev.thecodepapaya.cardmaxxing.core.model.EventId
import dev.thecodepapaya.cardmaxxing.core.model.GateProgress
import dev.thecodepapaya.cardmaxxing.core.model.catalog.LoungeDirectory
import dev.thecodepapaya.cardmaxxing.core.model.catalog.SpendRegion
import dev.thecodepapaya.cardmaxxing.ui.common.BalanceRow
import dev.thecodepapaya.cardmaxxing.ui.common.Bills
import dev.thecodepapaya.cardmaxxing.ui.common.GateRow
import dev.thecodepapaya.cardmaxxing.ui.common.Ledger
import dev.thecodepapaya.cardmaxxing.ui.common.MoneyAbroad
import dev.thecodepapaya.cardmaxxing.ui.common.Names
import dev.thecodepapaya.cardmaxxing.ui.common.OwnMove
import dev.thecodepapaya.cardmaxxing.ui.common.balanceAbroad
import dev.thecodepapaya.cardmaxxing.ui.common.balanceRow
import dev.thecodepapaya.cardmaxxing.ui.common.gateRow
import dev.thecodepapaya.cardmaxxing.ui.cards.CardsPresenter
import dev.thecodepapaya.cardmaxxing.ui.cards.CardPerks
import dev.thecodepapaya.cardmaxxing.ui.source.CardEvidence
import dev.thecodepapaya.cardmaxxing.ui.cards.InstrumentRow
import dev.thecodepapaya.cardmaxxing.ui.format.Format
import dev.thecodepapaya.cardmaxxing.ui.settings.CycleRow
import dev.thecodepapaya.cardmaxxing.ui.settings.SettingsPresenter
import dev.thecodepapaya.cardmaxxing.ui.source.nowListedOffers
import dev.thecodepapaya.cardmaxxing.pack.CurrentPack
import dev.thecodepapaya.cardmaxxing.core.benefits.CardBenefits
import dev.thecodepapaya.cardmaxxing.core.domain.CardReporter
import dev.thecodepapaya.cardmaxxing.core.domain.DueStatus
import dev.thecodepapaya.cardmaxxing.core.domain.EVENT_ORDER
import dev.thecodepapaya.cardmaxxing.core.parsing.detect.BankSenderList
import dev.thecodepapaya.cardmaxxing.core.model.BalanceEstimate
import dev.thecodepapaya.cardmaxxing.core.model.BenefitType
import dev.thecodepapaya.cardmaxxing.core.model.BillingCycleEstimate
import dev.thecodepapaya.cardmaxxing.core.model.EmiConversion
import dev.thecodepapaya.cardmaxxing.core.model.Entitlement
import dev.thecodepapaya.cardmaxxing.core.model.EntitlementState
import dev.thecodepapaya.cardmaxxing.core.model.EntitlementStatus
import dev.thecodepapaya.cardmaxxing.core.model.Event
import dev.thecodepapaya.cardmaxxing.core.model.FeeCharged
import dev.thecodepapaya.cardmaxxing.core.model.FeeKind
import dev.thecodepapaya.cardmaxxing.core.model.Instrument
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentId
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentKind
import dev.thecodepapaya.cardmaxxing.core.model.MoneyEvent
import dev.thecodepapaya.cardmaxxing.core.model.OwnTransfer
import dev.thecodepapaya.cardmaxxing.core.model.Paise
import dev.thecodepapaya.cardmaxxing.core.model.PaymentReceived
import dev.thecodepapaya.cardmaxxing.core.model.Rail
import dev.thecodepapaya.cardmaxxing.core.model.Refund
import dev.thecodepapaya.cardmaxxing.core.model.Spend
import dev.thecodepapaya.cardmaxxing.core.model.catalog.BenefitRule
import dev.thecodepapaya.cardmaxxing.core.model.catalog.CatalogSnapshot
import dev.thecodepapaya.cardmaxxing.core.model.catalog.MccTable
import dev.thecodepapaya.cardmaxxing.core.model.catalog.Product
import dev.thecodepapaya.cardmaxxing.core.model.catalog.Delivery
import dev.thecodepapaya.cardmaxxing.core.model.catalog.EarnUnit
import dev.thecodepapaya.cardmaxxing.core.model.catalog.GateMeasuredOver
import dev.thecodepapaya.cardmaxxing.core.model.catalog.Network
import dev.thecodepapaya.cardmaxxing.core.model.catalog.PeriodType
import dev.thecodepapaya.cardmaxxing.core.model.awaitsPosting
import dev.thecodepapaya.cardmaxxing.core.model.RupeeSource
import dev.thecodepapaya.cardmaxxing.core.model.isEstimated
import dev.thecodepapaya.cardmaxxing.core.model.isUnconverted
import dev.thecodepapaya.cardmaxxing.core.model.serialization.indiaDate
import java.time.Instant
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

/** How the current bill stands, which decides the chip and colour of the payment card. */
enum class PaymentStanding {
    /** No statement yet: the next bill is forecast. */
    PREDICTED,
    /** Statement seen, nothing paid yet, due date not passed. */
    UNPAID,
    /** Something paid, less than the minimum. */
    PART_PAID,
    /** At least the minimum paid, some balance left. */
    MINIMUM_PAID,
    /** A payment was seen but the statement never stated the amount. */
    PAYMENT_SEEN,
    /** Due date passed without the minimum being paid. */
    OVERDUE,
}

/** How soon the due date is: drives amber (0 to 3 days) and red (overdue) per ui-design.md 2.2. */
enum class DueUrgency { CALM, SOON, OVERDUE }

@Immutable
data class CycleSection(
    val window: String,
    /** Purchases since the last bill, less refunds: the same net figure as every other "spent" in the app. */
    val spendThisCycle: String,
    /** "+ USD 25.00 not in rupees yet": what [spendThisCycle] leaves out. */
    val foreignNote: String? = null,
    val unbilled: String,
    /** What the next bill is expected to come to; null when there is nothing to bill, which is never shown as ₹0. */
    val predictedStatement: String?,
    val predictedStatementDate: String,
    /** Shown under the prediction when the previous statement's unpaid balance is unknown. */
    val caveat: String?,
    val dueDate: String?,
    val dueWhen: String?,
    val dueAmount: String?,
    val minimumDue: String?,
    /** "13 days to next bill", "Next bill tomorrow". */
    val daysLeft: String = "",
    /** Share of the cycle that has passed, 0..1. */
    val cycleFraction: Float = 0f,
    /** Day of month and short month of the due date, for the date badge. */
    val dueDay: String? = null,
    val dueMonth: String? = null,
    val standing: PaymentStanding = PaymentStanding.PREDICTED,
    val urgency: DueUrgency = DueUrgency.CALM,
    /** Payments that belong to the stated bill, "₹10,000". Null when nothing was paid or the bill is predicted. */
    val paidSoFar: String? = null,
    /** The stated statement total, "₹18,450". */
    val statementTotal: String? = null,
    /** Date of the statement behind the stated bill, "5 Dec". */
    val statementDate: String? = null,
    /** [predictedStatementDate] without a year ("5 Jan"), for tight spaces. */
    val predictedStatementShort: String = predictedStatementDate,
    /** The cycle's first and last day without a year ("6 Dec", "5 Jan"), for the ends of the cycle bar. */
    val cycleStartShort: String = "",
    val cycleEndShort: String = "",
)

/**
 * One benefit on one card, ready to draw. Built once by [CardDetailPresenter.benefitRow] and used as-is by Card detail
 * and Benefits, so the same benefit reads the same everywhere. Every string is final display text in plain words; the
 * engine's own explanation is not shown.
 */
@Immutable
data class BenefitRow(
    val ruleId: String,
    val title: String,
    val type: BenefitType,
    val status: EntitlementStatus,
    val statusLabel: String,
    val explanation: String,
    /**
     * Spending that still unlocks this benefit, drawn as progress. Null once met, and null when the spending had to
     * happen in a period that is already over: nothing the user does now changes that one.
     */
    val gate: GateRow?,
    /** "1 of 2 used" for quota benefits. */
    val usage: String?,
    /** Earn progress, for example "About ₹120 of ₹500 this month". */
    val earn: String?,
    val earnFraction: Float?,
    /** "1 Oct – 31 Dec"; both years when the range crosses one. */
    val period: String?,
    val canLogUse: Boolean,
    /** Big count for quota benefits that can be used now (1), with its words ("of 2 visits left this quarter"). */
    val count: Int? = null,
    val countCaption: String? = null,
    /** The quota [count] is out of ("of 4"): drawn as a level meter beside the count. */
    val countTotal: Int? = null,
    /** [earn] split for drawing: the figure ("About ₹120") and the rest ("of ₹500 this month"). */
    val earnValue: String? = null,
    val earnRest: String? = null,
    /** "Use by 31 Dec" while something is left to use. */
    val caption: String? = null,
    /** What the user gets and how to claim it, "You get: 2,000 bonus points. It comes as a voucher." */
    val howTo: String? = null,
    /** Where this comes from and how fresh it is, "From Northwind's terms, checked 12 Dec. Confirm before you travel." */
    val terms: String? = null,
    /** The page behind [terms]; https only. */
    val termsUrl: String? = null,
    /** What a marked use is stored under. */
    val series: String = ruleId,
    /** Usable as often as one likes: no count, no "Use by", nothing to mark. */
    val unlimited: Boolean = false,
    /** What the card gives, for a benefit that describes itself (concierge, insurance). */
    val gives: String? = null,
    /** The bank's own condition, as it is. */
    val note: String? = null,
    /** This period's uses the user marked, newest first. */
    val marks: List<UsedMark> = emptyList(),
) {
    val isLounge: Boolean get() = Format.isLounge(type)

    /** Where the benefit belongs on a screen that puts what matters now first. */
    val stage: BenefitStage get() = when (status) {
        EntitlementStatus.UNLOCKED -> BenefitStage.NOW
        EntitlementStatus.LOCKED, EntitlementStatus.IN_PROGRESS -> if (gate != null) BenefitStage.CLOSE else BenefitStage.REST
        EntitlementStatus.EARNING, EntitlementStatus.CAPPED, EntitlementStatus.ACHIEVED -> BenefitStage.EARNED
        EntitlementStatus.INFO -> if (type.isDescribed) BenefitStage.ALSO else BenefitStage.REST
        EntitlementStatus.EXHAUSTED, EntitlementStatus.MISSED, EntitlementStatus.NEEDS_SETUP -> BenefitStage.REST
    }
}

/** Usable now, unlocked by spending more, earned from spending, everything quieter than that, or only described. */
enum class BenefitStage { NOW, CLOSE, EARNED, REST, ALSO }

@Immutable
data class TxnRow(
    val title: String,
    val subtitle: String,
    val amount: String,
    val credit: Boolean,
    val key: String = title + subtitle + amount,
    /** A payment towards the bill, or money moved to the user's own card or account: drawn with an icon, not with initials as if it were a shop. */
    val payment: Boolean = false,
    /** Set when the money went, or would have gone, to something of the user's own: the row then opens what they can say about it. */
    val move: OwnMove? = null,
    /** What kind of account the money went to, when the user's own account it names has one. */
    val toAccount: AccountKind? = null,
)

/** One sender that reports payments on the card: whether its messages count, and what the user can change about that. */
@Immutable
data class SenderRow(
    /** The sender as the phone's messages show it, "NWBALT". */
    val key: String,
    /** "Counted" or "Not counted". */
    val status: String,
    /** "3 messages". */
    val messages: String,
    val counts: Boolean,
    /** "Count" or "Stop counting"; null when there is nothing to change. */
    val action: String?,
)

/** Who reports on a card, shown only when some of it is left out or the user has added a sender ("Who tells us about this card"). */
@Immutable
data class SendersSection(val note: String, val rows: List<SenderRow>)

/** A kind of lounge visit the app knows no lounge for, with the list's own page when it has one. */
@Immutable
data class LoungeNote(val text: String, val findUrl: String?)

/** [summary]: "23 in 14 cities", the lounges the card opens; null when none is known. */
@Immutable
data class LoungeAccessSection(val summary: String?, val notes: List<LoungeNote>)

@Immutable
data class CardDetailUiState(
    val loading: Boolean = true,
    val notFound: Boolean = false,
    /** Reading the phone's data failed; the screen offers a retry. */
    val error: Boolean = false,
    val id: InstrumentId? = null,
    val name: String = "",
    val subtitle: String = "",
    val productName: String? = null,
    val needsMapping: Boolean = false,
    val balances: List<BalanceRow> = emptyList(),
    val cycle: CycleSection? = null,
    /** Set instead of [cycle] on a credit card whose bill date is unknown; the screen offers to set it. */
    val cycleMissingHint: String? = null,
    /** Debit cards, accounts, and credit cards without a known cycle: spend this calendar month. */
    val monthSpend: String? = null,
    /** What [monthSpend] leaves out, as [CycleSection.foreignNote]. */
    val monthForeignNote: String? = null,
    val benefits: List<BenefitRow> = emptyList(),
    /** "Doesn't earn on: Fuel · Rent (6513)", last in the benefits section; null when nothing is known to be left out. */
    val notEarnedOn: String? = null,
    /** "Paying in another currency: 3.5% extra, plus tax". */
    val forexLine: String? = null,
    /** Null for a card with no lounge visits. */
    val loungeAccess: LoungeAccessSection? = null,
    /** Every lounge the user's cards open, for the finder; it starts with this card's. */
    val lounges: List<LoungeRow> = emptyList(),
    val recent: List<TxnRow> = emptyList(),
    /** There is more than [recent]: "See all" opens the whole list. */
    val moreActivity: Boolean = false,
    /** One-off feedback for a snackbar, such as a marked visit or a failed write. */
    val message: String? = null,
    /** The marked use [message] is about, for its "Undo". */
    val undo: EventId? = null,
    /** The payment [message] is about, as it was before the user's answer, for its "Undo". */
    val undoMove: OwnMove? = null,
    /** Tells two messages with the same words apart. */
    val messageId: Int = 0,
    /** [message] reports a failure: the screen plays the reject haptic instead of confirm. */
    val messageFailed: Boolean = false,
    /** Benefits whose use is being saved right now, by [BenefitRow.series]. */
    val loggingUse: Set<String> = emptySet(),
    /** Screen title: the name without the masked digits ("Northwind Aurora Credit"). */
    val title: String = "",
    val kind: InstrumentKind? = null,
    /** "1 – 23 Dec", the window behind [monthSpend]. */
    val monthWindow: String? = null,
    /** Last four digits, drawn on the card glyph beside the title. */
    val last4: String = "",
    /** What the bank's messages call the account; null for most, and for every card. */
    val accountKind: AccountKind? = null,
    /** [subtitle]'s parts, drawn stacked beside the card plate: the kind ("Credit card", null when the title already says it) and the issuer. */
    val kindLabel: String? = null,
    val issuer: String? = null,
    /** The card as the "Which card is this?" sheet needs it; null when there is nothing to pick from. */
    val picker: InstrumentRow? = null,
    /** What each card in the catalog gives, shown when the user says which one this is. */
    val perks: CardPerks? = null,
    /** This card for the bill-date sheet; null for anything but a credit card. */
    val billDate: CycleRow? = null,
    /**
     * What stands under the kind beside the card plate: the bank ([issuer]), or "Found in your messages" for a card whose
     * bank nobody has named yet. Null when neither is known.
     */
    val issuerLine: String? = issuer,
    /** The user said this card is not on the list: no benefits are listed for it, and it can be looked for again. */
    val unlisted: Boolean = false,
    /** What the user typed about this card, for the "Card details" sheet; null when there is nothing of theirs to change. */
    val details: CardDetailsForm? = null,
    /** The credit limit the user typed, "₹2,00,000". Shown beside what the bank's messages give, never worked into it. */
    val creditLimit: String? = null,
    /** Null while every message about the card counts and there is no choice to make. */
    val senders: SendersSection? = null,
    /** The user has hidden it: the last action on the page brings it back instead. */
    val hidden: Boolean = false,
    /** "Count in my spending", for a card or account of another country (P104); null for every other, and for a hidden one. */
    val countsInSpend: Boolean? = null,
    /** Of another country: no bill and no benefits are known of it, and its money is in its own currency. */
    val abroad: Boolean = false,
    /** [message] says the card was hidden, or is back: whether it was hidden before, for its "Undo". */
    val undoHide: Boolean? = null,
) {
    val isCreditCard: Boolean get() = kind == InstrumentKind.CREDIT_CARD
    /** Opened for its balance: a bank account or a wallet, which have no bill and no benefits. */
    val holdsMoney: Boolean get() = kind == InstrumentKind.BANK_ACCOUNT || kind == InstrumentKind.WALLET
    val showsBenefits: Boolean get() = !holdsMoney && !abroad

    /** What the page is about, in "Hide this …". */
    val noun: String get() = when (kind) {
        InstrumentKind.BANK_ACCOUNT -> "account"
        InstrumentKind.WALLET -> "wallet"
        else -> "card"
    }

    /** "Is it listed now? Choose your card": for a card that is not listed. */
    val canLookAgain: Boolean get() = unlisted && picker != null
}

/**
 * What the user typed about a card, as the "Card details" sheet starts with it (ui-design.md "Card detail"): name
 * on the card, network and credit limit. The credit limit is for credit cards ([asksLimit]), in whole rupees.
 */
@Immutable
data class CardDetailsForm(
    /** The card these are for, "Tidewater Summit ending 7001". */
    val cardLabel: String,
    val cardName: String = "",
    val network: Network? = null,
    val asksLimit: Boolean = false,
    val creditLimitRupees: String = "",
)

object CardDetailPresenter {

    /** How many rows "Recent activity" has before "See all". */
    internal const val RECENT = 20

    private val shortMonth: DateTimeFormatter = DateTimeFormatter.ofPattern("MMM", Locale.ENGLISH)
    private val dayMonth: DateTimeFormatter get() = Format.dayMonth

    /**
     * A date range whose ends are never ambiguous: "1 Oct – 31 Dec" inside [today]'s year, "1 Jan – 31 Mar 2027" in
     * another single year, and both years when the range crosses one ("5 Aug 2026 – 4 Aug 2027").
     */
    fun range(start: LocalDate, end: LocalDate, today: LocalDate): String = when {
        start.year != end.year -> start.format(dayMonthYear) + " – " + end.format(dayMonthYear)
        end.year == today.year -> start.format(dayMonth) + " – " + end.format(dayMonth)
        else -> start.format(dayMonth) + " – " + end.format(dayMonthYear)
    }

    private val dayMonthYear: DateTimeFormatter get() = Format.dayMonthYear

    internal fun periodName(type: PeriodType): String = when (type) {
        PeriodType.CALENDAR_MONTH -> "month"
        PeriodType.CALENDAR_QUARTER -> "quarter"
        PeriodType.CALENDAR_YEAR -> "year"
        PeriodType.STATEMENT_CYCLE -> "billing cycle"
        PeriodType.CARD_ANNIVERSARY_YEAR -> "card year"
    }

    private val rs = Regex("""\bRs\.?\s?(?=\d)""")

    /** The catalog writes "Rs 1,000"; the app writes "₹1,000". */
    internal fun rupees(text: String): String = text.replace(rs, "₹")

    /** What a benefit is called: the thing the user gets, never the name of a rule. */
    fun benefitTitle(title: String, type: BenefitType, rule: BenefitRule? = null): String = when (type) {
        BenefitType.MILESTONE_REWARD -> gives(rule) ?: rupees(title)
        // What only describes itself goes by its own title; with a count it is one of its kind.
        else -> Format.benefitKind(type)?.takeIf { !type.isDescribed || rule?.quota != null || rule?.unlimited == true } ?: rupees(title)
    }

    /** What the rule says the user gets, "2,000 bonus points". */
    private fun gives(rule: BenefitRule?): String? = rule?.rewardDescription?.trim()?.trimEnd('.')?.takeIf { it.isNotEmpty() }?.let(::rupees)

    /**
     * The marks among [uses] that count for [e] now, newest first: exactly those the engine takes off it, so each can be
     * removed where it is seen. [benefits] are the card's own. A second limit may look back before the benefit's period.
     */
    internal fun marks(e: Entitlement, uses: List<BenefitUsageLogged>, benefits: List<BenefitRule>, today: LocalDate): List<UsedMark> {
        val periods = listOfNotNull(e.period, e.quotaLimit?.period)
        return uses
            .filter { it.instrumentId == e.instrumentId && CardBenefits.usedOn(benefits, it.benefitType, it.ruleSeries)?.series == e.ruleSeries }
            .filter { use -> use.occurredAt.indiaDate().let { day -> !day.isAfter(today) && periods.any { day in it.start..it.end } } }
            .sortedWith(EVENT_ORDER.reversed())
            .map { UsedMark(it.id.value, "Used " + Format.date(it.occurredAt.indiaDate(), today)) }
    }

    /**
     * The one [BenefitRow] for an entitlement, the same on every screen that draws it. With the [rule] it also says how
     * to claim the benefit and where the terms come from ([issuerName] names the bank).
     */
    fun benefitRow(
        e: Entitlement,
        title: String,
        today: LocalDate,
        rule: BenefitRule? = null,
        issuerName: String? = null,
        marks: List<UsedMark> = emptyList(),
        /** The lounge list the visits are spent on, "Priority Pass": the card to show there. */
        listName: String? = null,
    ): BenefitRow {
        val periodType = e.availablePeriod?.type ?: rule?.period
        val thisPeriod = periodType?.let { "this " + periodName(it) }
        val p = e.earn
        val money = p?.unit == EarnUnit.PAISE
        val capped = e.status == EntitlementStatus.CAPPED
        val earnValue = p?.let { ep ->
            val figure = when {
                money -> Format.money(Paise(ep.earned))
                ep.cap != null -> Format.indianGrouping(ep.earned.coerceAtLeast(0))
                else -> Format.points(ep.earned)
            }
            // Worked out from the messages seen, so it is an estimate until it is nothing or the most there is.
            if (ep.earned == 0L || capped) figure else "About $figure"
        }
        val earnRest = p?.let { ep ->
            val cap = ep.cap
            val what = when {
                cap != null -> "of " + if (money) Format.money(Paise(cap)) else Format.points(cap)
                e.benefitType == BenefitType.FUEL_SURCHARGE_WAIVER -> "saved"
                else -> "earned"
            }
            listOfNotNull(what, thisPeriod).joinToString(" ")
        }
        val earnFraction = p?.let { ep -> ep.cap?.takeIf { it > 0 }?.let { (ep.earned.toDouble() / it).coerceIn(0.0, 1.0).toFloat() } }
        val usable = e.quota != null && e.available != null &&
            (e.status == EntitlementStatus.UNLOCKED || e.status == EntitlementStatus.EXHAUSTED)
        val shownTitle = benefitTitle(title, e.benefitType, rule)
        val citation = rule?.citations?.maxByOrNull { it.retrievedAt }
        return BenefitRow(
            ruleId = e.ruleId,
            title = shownTitle,
            type = e.benefitType,
            status = e.status,
            statusLabel = pastMonths(e) ?: Format.status(e.status, rule?.period),
            explanation = listOfNotNull(explain(e, today, rule).ifEmpty { null }, limitPart(e), estimatedPart(e), unconvertedPart(e)).joinToString(" "),
            gate = gateRow(e, today)?.takeIf { !it.met && e.gate?.measuredOver == GateMeasuredOver.CURRENT_PERIOD }?.copy(window = ""),
            usage = if (e.quota != null && e.used != null) "${e.used} of ${e.quota} used" else null,
            earn = if (earnValue != null) "$earnValue $earnRest" else null,
            earnFraction = earnFraction,
            period = e.period?.let { range(it.start, it.end, today) },
            canLogUse = usable && e.status == EntitlementStatus.UNLOCKED,
            count = if (usable) e.available else null,
            countTotal = if (usable) e.availableOf else null,
            countCaption = if (usable) listOfNotNull("of ${Format.uses(e.availableOf!!, e.benefitType)} left", thisPeriod).joinToString(" ") else null,
            earnValue = earnValue,
            earnRest = earnRest,
            caption = if (usable && e.available!! > 0) e.availablePeriod?.let { "Use by " + Format.date(it.end, today) } else null,
            howTo = rule?.let { howTo(it, shownTitle, listName) },
            terms = citation?.let { c ->
                val from = if (c.tier == 1 && issuerName != null) "$issuerName's terms" else "published card terms"
                val confirm = if (Format.isLounge(e.benefitType)) "Confirm before you travel." else "Confirm with your bank."
                "From $from, checked ${Format.date(c.retrievedAt.indiaDate(), today)}. $confirm"
            },
            termsUrl = citation?.url?.takeIf { it.startsWith("https://") },
            series = e.ruleSeries,
            unlimited = e.unlimited && e.status == EntitlementStatus.UNLOCKED,
            gives = if (e.benefitType.isDescribed) gives(rule)?.takeIf { it != shownTitle } else null,
            note = rule?.note?.let(::rupees),
            marks = marks,
        )
    }

    /** "last month", "in the last 3 months": the months a [GateMeasuredOver.PREVIOUS_MONTHS] gate looks back over. */
    private fun lastMonths(g: GateProgress): String {
        val n = ChronoUnit.MONTHS.between(g.window.start, g.window.end.plusDays(1))
        return if (n == 1L) "last month" else "in the last $n\u00A0months"
    }

    /** "₹42,000 of ₹50,000 in the last 3 months": how far a benefit is that looks back over months already gone. */
    private fun pastMonths(e: Entitlement): String? =
        e.gate?.takeIf { it.measuredOver == GateMeasuredOver.PREVIOUS_MONTHS && !it.met }
            ?.let { "${Format.money(it.eligibleSpendPaise)} of ${Format.money(it.thresholdPaise)} ${lastMonths(it)}" }

    /** Both limits in one line, "5 of 8 used this year, at most 2 a quarter." */
    private fun limitPart(e: Entitlement): String? {
        val limit = e.quotaLimit ?: return null
        val period = e.period ?: return null
        return "${e.used} of ${e.quota} used this ${periodName(period.type)}, at most ${limit.quota} a ${periodName(limit.period.type)}."
    }

    /** Said when spending in another currency could not be counted at all. */
    private fun unconvertedPart(e: Entitlement): String? = when (val n = maxOf(e.gate?.unconverted ?: 0, e.earn?.unconverted ?: 0)) {
        0 -> null
        1 -> "1 payment in another currency isn't in rupees yet, so it isn't counted."
        else -> "$n payments in other currencies aren't in rupees yet, so they aren't counted."
    }

    /** Said when the figure that decides the benefit has the phone's own estimates in it, so that a later change is no surprise. */
    private fun estimatedPart(e: Entitlement): String? {
        val part = e.gate?.estimatedPaise?.takeIf { it.value > 0 } ?: return null
        return "We estimated ${Format.about(part)} of your spending from other currencies, so this may\u00A0change."
    }

    /** Why the benefit stands where it does and what to do next, from the engine's figures only. */
    private fun explain(e: Entitlement, today: LocalDate, rule: BenefitRule?): String {
        val g = e.gate
        val name = (e.period?.type ?: rule?.period)?.let(::periodName) ?: "period"
        // Where spending has to happen to count, when it matters.
        val where = when (rule?.spendRegion) {
            SpendRegion.FOREIGN -> " abroad"
            SpendRegion.INDIA -> " in India"
            null -> ""
        }
        val spentIn = where.drop(1) + (if (where.isEmpty()) "" else " ") + when (g?.measuredOver) {
            GateMeasuredOver.PREVIOUS_PERIOD -> "last $name"
            GateMeasuredOver.PREVIOUS_MONTHS -> lastMonths(g)
            else -> "this $name"
        }
        val renews = e.availablePeriod?.end?.plusDays(1)?.let { Format.date(it, today) }
        /** The rule is known to go on, so the next period can be promised the same terms. */
        val continues = rule != null && rule.effectiveTo == null
        return when (e.status) {
            EntitlementStatus.UNLOCKED ->
                if (g == null) "Comes with your card." else "Unlocked because you spent ${Format.money(g.eligibleSpendPaise)} $spentIn."
            EntitlementStatus.EXHAUSTED -> {
                val span = e.availablePeriod?.type?.let(::periodName) ?: name
                val used = when (val q = e.availableOf) {
                    null -> "You've used this up for this $span."
                    1 -> "You've used your ${Format.uses(1, e.benefitType)} for this $span."
                    else -> "You've used all ${Format.uses(q, e.benefitType)} for this $span."
                }
                used + if (g == null && continues && renews != null) " You get more from $renews." else ""
            }
            EntitlementStatus.LOCKED, EntitlementStatus.IN_PROGRESS, EntitlementStatus.MISSED -> when {
                g == null -> "Not unlocked yet."
                g.measuredOver == GateMeasuredOver.CURRENT_PERIOD && e.status != EntitlementStatus.MISSED -> {
                    val reward = when {
                        e.unlimited -> "unlock unlimited ${Format.useNoun(e.benefitType)}s"
                        e.quota != null -> "unlock " + Format.uses(e.quota!!, e.benefitType).replace(' ', '\u00A0')
                        else -> "get this"
                    }
                    "Spend ${Format.money(g.remainingPaise)} more$where by ${Format.date(g.window.end, today)} to $reward."
                }
                else -> {
                    val need = Format.money(g.thresholdPaise)
                    val next = when {
                        !continues -> ""
                        g.measuredOver == GateMeasuredOver.PREVIOUS_PERIOD -> " Spend $need$where this $name to get it next $name."
                        g.measuredOver == GateMeasuredOver.PREVIOUS_MONTHS -> " It's worked out again on ${Format.date(g.window.end.plusDays(1).plusMonths(1), today)}."
                        else -> ""
                    }
                    "This needed $need spent $spentIn. You spent ${Format.money(g.eligibleSpendPaise)}.$next"
                }
            }
            EntitlementStatus.ACHIEVED -> if (g == null) "Done."
                else if (e.benefitType.isDescribed) "Unlocked because you spent ${Format.money(g.eligibleSpendPaise)} $spentIn."
                else "Done. You spent ${Format.money(g.eligibleSpendPaise)} $spentIn, and ${Format.money(g.thresholdPaise)} was needed."
            EntitlementStatus.EARNING -> {
                val earn = e.earn
                if (earn == null || earn.earned == 0L) "Nothing earned yet this $name."
                else "Worked out from ${Format.money(earn.eligibleSpendPaise)} you spent$where this $name. Your bank's figure may differ."
            }
            EntitlementStatus.CAPPED -> "That's the most you can get this $name." + if (continues && renews != null) " It starts again on $renews." else ""
            EntitlementStatus.INFO -> if (e.benefitType.isDescribed) "" else "Check your card app to see if you've had this."
            EntitlementStatus.NEEDS_SETUP -> when (rule?.period) {
                PeriodType.STATEMENT_CYCLE -> "Set this card's bill date and we'll start counting."
                PeriodType.CARD_ANNIVERSARY_YEAR -> {
                    val need = rule.spendGate?.let { "Spend ${Format.money(it.thresholdPaise)} in your card year to get this. " }.orEmpty()
                    need + "We can't show your progress because we don't know when your card year starts."
                }
                else -> "We don't have enough to work this out yet."
            }
        }
    }

    private fun howTo(rule: BenefitRule, shownTitle: String, listName: String?): String? {
        // A described benefit says it as its own line.
        val reward = gives(rule).takeIf { !rule.benefitType.isDescribed }
        val claim = when (rule.delivery) {
            Delivery.SWIPE -> "Show this card at the lounge.".takeIf { Format.isLounge(rule.benefitType) || rule.benefitType == BenefitType.LOUNGE_GUEST_VISIT }
            Delivery.VOUCHER -> "It comes as a voucher."
            Delivery.APP -> "You claim it in an app."
            Delivery.STATEMENT_CREDIT -> "It's credited to your card."
            Delivery.REWARD_POINTS -> "It's paid as reward points."
            Delivery.ON_REQUEST -> "You have to ask for it."
            Delivery.MEMBERSHIP_CARD ->
                if (listName != null) "Use your $listName card. Ask your bank for one if you don't have it." else "Use the membership card from your bank."
        }
        fun words(categories: List<String>, codes: List<String>) = MerchantCodes.list(categories, codes, CurrentPack.shared.pack.mcc, worded = true) {
            Format.spendCategory(it, it.replace('_', ' ')).replaceFirstChar(Char::lowercase)
        }
        val leftOut = if (rule.spendGate == null && rule.earn == null) emptyList() else
            listOfNotNull("UPI payments".takeIf { !rule.upiSpendCounts }) + words(rule.excludedCategories, rule.mccExclude)
        return listOfNotNull(
            reward?.takeIf { it != shownTitle }?.let { "You get: $it." },
            claim,
            // The title says what counts; only the codes the bank names add to it.
            rule.mccInclude.takeIf { it.isNotEmpty() }?.let { "Counts: ${words(rule.eligibleCategories, it).joinToString(", ")}." },
            leftOut.takeIf { it.isNotEmpty() }?.let { "Doesn't count: ${it.joinToString(", ")}." },
        ).joinToString(" ").ifEmpty { null }
    }

    /** The quiet line under a card's benefits; null when the card earns on everything we know of. */
    private fun notEarnedOn(catalog: CatalogSnapshot, product: Product, mcc: MccTable, today: LocalDate): String? {
        val categoryNames = catalog.spendCategories.associate { it.id to it.name }
        val on = CardBenefits.notEarnedOn(catalog.benefitRules.filter { it.productId == product.id }, product.notEarned, today)
        return MerchantCodes.list(on.categories, on.codes, mcc, counted = on.countedCodes) { Format.spendCategory(it, categoryNames[it]) }
            .takeIf { it.isNotEmpty() }?.joinToString("\u00A0· ", prefix = "Doesn't earn on: ")
    }

    /** Order on the card screen: lounge visits, then what can be used now, what is close, and the rest. */
    private val ORDER = compareBy<BenefitRow>({ !it.isLounge }, { it.stage }, { Format.benefitOrder(it.type) })

    /** What paying in another currency costs on [product], as one quiet line; null when the bank's figure is not known. */
    private fun forexLine(product: Product): String? = product.forexMarkupBp?.let {
        if (it == 0) "No extra charge for paying in another currency" else "Paying in another currency: ${Format.percent(it)} extra, plus tax"
    }

    /** The way to the lounges of [i], and what to say for a kind of visit no lounge is known for. */
    private fun loungeAccess(i: Instrument, lounges: CardLounges): LoungeAccessSection? {
        val product = i.productId ?: return null
        val lists = lounges.lists(product).ifEmpty { return null }
        val rooms = lounges.of(product)
        val opened = rooms.flatMapTo(HashSet()) { it.series }
        val (abroad, missing) = lists.filter { it.rule.series !in opened }.partition { it.abroadOnly }
        val cities = rooms.map { it.place.city }.distinct().size
        fun page(of: List<LoungeLists>) = of.flatMap { it.lists }.firstNotNullOfOrNull { it.finderUrl }
        return LoungeAccessSection(
            summary = if (rooms.isEmpty()) null else "${rooms.size} in $cities ${if (cities == 1) "city" else "cities"}",
            notes = buildList {
                if (missing.isNotEmpty()) {
                    val kinds = if (rooms.isEmpty() && abroad.isEmpty()) "" else missing.map { Format.benefitNoun(it.rule.benefitType, 1).substringBefore(" lounge") + " " }.distinct().singleOrNull().orEmpty()
                    add(LoungeNote("We don't have this card's ${kinds}lounge list yet. Check with your\u00A0bank.", page(missing)))
                }
                abroad.flatMap { b -> b.lists.map { b.rule.benefitType to it } }.distinct().forEach { (type, list) ->
                    add(LoungeNote("Use your ${Format.benefitNoun(type, 2)} at ${list.name} lounges outside\u00A0India.", list.finderUrl))
                }
            },
        )
    }

    /** "Card · 16 Dec"; the way it was paid is left out when it is not known. */
    private fun paidBy(rail: Rail?, whenText: String): String =
        if (rail == null || rail == Rail.OTHER) whenText else "${Format.rail(rail)} · $whenText"

    private fun feeName(k: FeeKind): String = when (k) {
        FeeKind.ANNUAL -> "Annual fee"
        FeeKind.JOINING -> "Joining fee"
        FeeKind.LATE_PAYMENT -> "Late payment fee"
        FeeKind.INTEREST -> "Interest"
        FeeKind.FOREX_MARKUP -> "Foreign currency fee"
        FeeKind.TAX -> "Tax on charges"
        FeeKind.OTHER -> "Bank charge"
    }

    /** Everything that happened on [id] up to [today], newest first, each with its row. Worked out as it is read. */
    internal fun activity(events: List<Event>, id: InstrumentId, names: Names, today: LocalDate): Sequence<Pair<Event, TxnRow>> =
        events.asSequence()
            .filter { it.instrumentId == id && !it.occurredAt.indiaDate().isAfter(today) }
            .sortedWith(EVENT_ORDER.reversed())
            .mapNotNull { e -> txnRow(e, names, today)?.let { e to it } }

    fun txnRow(e: Event, names: Names, today: LocalDate): TxnRow? {
        // The day is enough here, and stays on the line; non-breaking, so "16 Dec" is never split.
        val whenText = Format.date(e.occurredAt.indiaDate(), today).replace(' ', '\u00A0')
        val key = e.id.value
        val foreign = (e as? MoneyEvent)?.foreign
        if (foreign != null) {
            // The rupees, estimated or known, and the foreign amount beside the date; its own currency when there are none.
            val row = txnRow((e as MoneyEvent).withoutForeign(), names, today) ?: return null
            return when {
                // On its own page a card of another country has its own money, counted in or not.
                names.instrument(e.instrumentId)?.isAbroad == true -> row.copy(amount = MoneyAbroad.figure(e))
                e.isUnconverted -> row.copy(amount = Format.money(foreign), subtitle = row.subtitle + " · " + Format.NOT_IN_RUPEES)
                e.isEstimated -> row.copy(amount = Format.estimated(e.amount), subtitle = row.subtitle + " · " + Format.money(foreign))
                else -> row.copy(subtitle = row.subtitle + " · " + Format.money(foreign))
            }
        }
        return when (e) {
            is Spend -> if (e.loadedTo != null) TxnRow(toOwn(e.loadedTo!!, names), paidBy(e.rail, whenText), Format.money(e.amount), false, key, payment = true, move = OwnMove.of(e, names))
            else TxnRow(e.merchantRaw?.let(Format::merchant) ?: if (e.rail == Rail.ATM) "Cash withdrawal" else "Purchase", paidBy(e.rail, whenText), Format.money(e.amount), false, key, move = OwnMove.of(e, names))
            is Refund -> TxnRow(e.merchantRaw?.let(Format::merchant) ?: if (e.isReversal) "Cancelled payment" else "Refund", paidBy(e.rail, whenText), Format.money(e.amount), true, key)
            is PaymentReceived -> if (names.isWallet(e.instrumentId)) TxnRow(
                if (e.promotional) "Cashback" else "Added", paidBy(e.rail, whenText) + e.expiresOn?.let { " · " + expiry(it, today) }.orEmpty(), Format.money(e.amount), true, key, payment = true,
            ) else TxnRow("Payment received", paidBy(e.rail, whenText), Format.money(e.amount), true, key, payment = true)
            is OwnTransfer -> {
                // Moved in another currency (8.8): the rupees may be an estimate, and then say so.
                val abroad = e.foreign?.let { " · " + Format.money(it) }.orEmpty()
                val amount = if (e.foreign?.rupees == RupeeSource.ESTIMATED) Format.estimated(e.amount) else Format.money(e.amount)
                TxnRow(toOwn(e.to, names), paidBy(e.rail, whenText) + abroad, amount, false, key, payment = true, move = OwnMove.of(e, names), toAccount = names.instrument(e.to)?.accountKind)
            }
            is FeeCharged -> TxnRow(feeName(e.feeKind), whenText, Format.money(e.amount), false, key)
            is EmiConversion -> TxnRow("Changed to EMI" + (e.tenureMonths?.let { " ($it months)" } ?: ""), whenText, Format.money(e.amount), false, key)
            else -> null
        }
    }

    /** "expires 3 Jan"; "expired 3 Jan" once that day is over. */
    private fun expiry(on: LocalDate, today: LocalDate): String =
        (if (on < today) "expired " else "expires ") + Format.date(on, today).replace(' ', '\u00A0')

    /** "To your Northwind card", "To your Harbour Pay wallet"; "To your own account" when the bank is not known. */
    private fun toOwn(id: InstrumentId, names: Names): String = "To your " + OwnMove.place(id, names)

    private fun MoneyEvent.withoutForeign(): Event = when (this) {
        is Spend -> copy(foreign = null)
        is Refund -> copy(foreign = null)
        is PaymentReceived -> copy(foreign = null)
        is FeeCharged -> copy(foreign = null)
    }

    /** What "Card details" starts with for card [i], named [label] in the sheet. */
    internal fun detailsForm(i: Instrument, names: Names, label: String): CardDetailsForm = CardDetailsForm(
        cardLabel = label,
        cardName = i.cardName.orEmpty(),
        network = i.network,
        asksLimit = i.kind == InstrumentKind.CREDIT_CARD,
        creditLimitRupees = i.creditLimit?.let { (it.value / 100).toString() }.orEmpty(),
    )

    private fun standing(s: DueStatus): PaymentStanding = when (s) {
        DueStatus.PREDICTED, DueStatus.NOTHING_DUE, DueStatus.PAID -> PaymentStanding.PREDICTED
        DueStatus.UPCOMING -> PaymentStanding.UNPAID
        DueStatus.PARTIALLY_PAID -> PaymentStanding.PART_PAID
        DueStatus.MINIMUM_PAID -> PaymentStanding.MINIMUM_PAID
        DueStatus.PAYMENT_SEEN -> PaymentStanding.PAYMENT_SEEN
        DueStatus.OVERDUE -> PaymentStanding.OVERDUE
    }

    private fun daysLeftText(days: Long): String = when {
        days <= 0L -> "Next bill today"
        days == 1L -> "Next bill tomorrow"
        else -> "$days days to next bill"
    }

    /** Null unless someone's messages are left out, or more than one sender counts because the user said so. */
    internal fun senders(reporters: List<CardReporter>): SendersSection? {
        val listed = reporters.any { it.listed }
        val counting = reporters.count { it.counts }
        if (reporters.all { it.counts } && (listed || counting < 2)) return null
        return SendersSection(
            note = if (listed) "Only messages from your bank's known senders count. The others may repeat the same payments."
            else "Count a sender only if it is this card's bank. A shop or app may repeat the same payments.",
            rows = reporters.map { r ->
                SenderRow(
                    key = r.senderKey,
                    status = if (r.counts) "Counted" else "Not counted",
                    messages = "${r.messages} " + if (r.messages == 1) "message" else "messages",
                    counts = r.counts,
                    action = when {
                        listed -> null
                        !r.counts -> "Count"
                        // Somebody has to be left to count.
                        counting > 1 -> "Stop counting"
                        else -> null
                    },
                )
            },
        )
    }

    fun build(
        id: InstrumentId,
        catalog: CatalogSnapshot,
        instruments: List<Instrument>,
        events: List<Event>,
        balances: List<BalanceEstimate>,
        cycles: List<BillingCycleEstimate>,
        entitlements: EntitlementState?,
        now: Instant,
        today: LocalDate,
        reporters: List<CardReporter> = emptyList(),
        /** What the card's messages say of it (UiSource.cardEvidence). */
        evidence: CardEvidence? = null,
        mcc: MccTable = CurrentPack.shared.pack.mcc,
        /** The banks' headers and names the pack has (D104). */
        bankSenders: () -> BankSenderList = { CurrentPack.shared.pack.bankSenders },
        directory: LoungeDirectory = LoungeFinder.NO_LOUNGES,
    ): CardDetailUiState {
        val names = Names(catalog, instruments) { bankSenders().names[it] }
        val i = names.instrument(id) ?: return CardDetailUiState(loading = false, notFound = true, id = id)
        val product = names.product(i.productId)
        val rules = catalog.benefitRules.associateBy { it.id }
        val estimate = Bills.effectiveEstimate(i, cycles.firstOrNull { it.instrumentId == id }, names.issuer(i.issuerId)?.typicalGraceDays)

        var cycle: CycleSection? = null
        var hint: String? = null
        var monthSpend: String? = null
        val away = i.away
        if (i.kind == InstrumentKind.CREDIT_CARD && away == null) {
            val f = Bills.forecast(i, events, estimate, today)
            if (f != null) {
                val due = Bills.currentDue(i, events, estimate, today)
                val stated = due?.takeIf { it.status != DueStatus.PREDICTED }
                val expected = f.predictedAmount.takeIf { it.value > 0 }
                // With nothing to bill there is no expected bill, so no date for one either.
                val dueDate = due?.dueDate ?: f.dueDate.takeIf { expected != null }
                val unbilled = f.unbilledActivity.net.let { if (it.value > 0) it else Paise.ZERO }
                val totalDays = ChronoUnit.DAYS.between(f.cycle.start, f.cycle.end) + 1
                val elapsed = ChronoUnit.DAYS.between(f.cycle.start, today) + 1
                val daysToDue = dueDate?.let { ChronoUnit.DAYS.between(today, it) }
                val abroad = events.filter { it.awaitsPosting && f.unbilledWindow?.let { w -> Ledger.inWindow(it, id, w, today) } == true }
                cycle = CycleSection(
                    window = Format.date(f.cycle.start, today) + " – " + Format.date(f.cycle.end, today),
                    spendThisCycle = Format.money(f.unbilledSpend),
                    foreignNote = Format.foreignNote(abroad),
                    unbilled = Format.money(unbilled),
                    predictedStatement = expected?.let(Format::money),
                    predictedStatementDate = Format.date(f.statementDate, today),
                    caveat = if ((f.hasBaseline && abroad.isEmpty()) || expected == null) null else "Your actual bill may be higher.",
                    dueDate = dueDate?.let { Format.date(it, today) },
                    dueWhen = dueDate?.let { Format.dueIn(it, today) },
                    dueAmount = stated?.let(Bills::remaining)?.let(Format::money),
                    minimumDue = stated?.minimumDue?.let(Format::money),
                    daysLeft = daysLeftText(ChronoUnit.DAYS.between(today, f.statementDate)),
                    cycleFraction = if (totalDays <= 0) 0f else (elapsed.toFloat() / totalDays).coerceIn(0f, 1f),
                    dueDay = dueDate?.dayOfMonth?.toString(),
                    dueMonth = dueDate?.format(shortMonth),
                    standing = stated?.let { standing(it.status) } ?: PaymentStanding.PREDICTED,
                    urgency = when {
                        stated == null || daysToDue == null -> DueUrgency.CALM
                        stated.status == DueStatus.OVERDUE || daysToDue < 0 -> DueUrgency.OVERDUE
                        daysToDue <= 3 -> DueUrgency.SOON
                        else -> DueUrgency.CALM
                    },
                    paidSoFar = stated?.paid?.takeIf { it.value > 0 }?.let(Format::money),
                    statementTotal = stated?.totalDue?.let(Format::money),
                    statementDate = stated?.statementDate?.let { Format.date(it, today) },
                    predictedStatementShort = f.statementDate.format(dayMonth),
                    cycleStartShort = f.cycle.start.format(dayMonth),
                    cycleEndShort = f.cycle.end.format(dayMonth),
                )
            } else {
                hint = "We don't know this card's bill date yet."
            }
        }
        val month = Ledger.month(today)
        if (cycle == null) monthSpend = Format.money(Ledger.totals(events, id, month, today).net)

        val spentAbroad = away?.let { MoneyAbroad.spentThisMonth(it, id, events, today) }
        val monthNote = if (away != null) listOfNotNull(spentAbroad?.second, MoneyAbroad.quietSince(i, events, today)).joinToString("\n").ifEmpty { null }
        else if (cycle == null) Format.foreignNote(events.filter { Ledger.inWindow(it, id, month, today) }) else null

        // One more than is shown, to know whether there is more.
        val recent = activity(events, id, names, today).map { (_, row) -> row }.take(RECENT + 1).toList()

        val name = names.withEnding(i)
        val title = names.full(i)
        val kindLabel = Format.instrumentKind(i.kind).takeIf { !it.equals(title, ignoreCase = true) }
        val issuer = names.bankName(i)
        val issuerLine = names.issuerLine(i)
        val listed = names.product(i) != null
        // What the bank's messages give, with the limit the user typed beside it: neither is worked out from the other.
        val typedLimit = i.creditLimit?.takeIf { i.kind == InstrumentKind.CREDIT_CARD }
        val lounges = CardLounges(catalog, directory, today)
        val own = entitlements?.entitlements.orEmpty().filter { it.instrumentId == id }
        val ownBenefits = CardBenefits.of(catalog.benefitRules.filter { it.productId == i.productId }, today)
        val uses = events.filterIsInstance<BenefitUsageLogged>()
        val listNames = i.productId?.let(lounges::listNames).orEmpty()
        val benefits = own.map { e ->
            val rule = rules[e.ruleId]
            benefitRow(e, rule?.title ?: Format.benefitType(e.benefitType), today, rule, issuer, marks(e, uses, ownBenefits, today), listNames[e.ruleSeries])
        }.sortedWith(ORDER)
        return CardDetailUiState(
            loading = false,
            id = id,
            name = name,
            title = title,
            // For a card with no name the title falls back to the kind ("Credit card"); do not say it twice.
            subtitle = listOfNotNull(kindLabel, issuerLine).joinToString(" · "),
            kindLabel = kindLabel,
            issuer = issuer,
            productName = product?.name,
            // The one rule behind every "Which card is this?" prompt: answered once, either way, it is gone everywhere.
            needsMapping = names.needsAnswer(i),
            balances = if (away != null) listOfNotNull(balanceAbroad(i, names, now)) else balances.filter { it.anchor.instrumentId == id }.sortedBy { it.anchor.kind }.map { balanceRow(it, names, now) },
            cycle = cycle,
            cycleMissingHint = hint,
            monthSpend = spentAbroad?.first ?: monthSpend,
            monthForeignNote = monthNote,
            monthWindow = if (cycle == null) Format.date(month.start, today).substringBefore('\u00A0') + " – " + Format.date(today, today) else null,
            benefits = benefits,
            notEarnedOn = product?.let { notEarnedOn(catalog, it, mcc, today) },
            forexLine = product?.let(::forexLine),
            loungeAccess = loungeAccess(i, lounges),
            lounges = LoungeFinder.rows(names, lounges, directory, instruments, entitlements),
            recent = recent.take(RECENT),
            moreActivity = recent.size > RECENT,
            kind = i.kind,
            last4 = names.ending(i),
            accountKind = i.accountKind,
            // The cards the list has since gained that could be this one come first, as on the "Now listed" row.
            picker = CardsPresenter.pickerRow(
                i, catalog, instruments, today,
                offered = nowListedOffers(instruments, catalog).firstOrNull { it.card.id == id }?.products.orEmpty().map { it.id },
                evidence = evidence,
                bankSenders = bankSenders,
            ),
            issuerLine = issuerLine,
            unlisted = i.isCard && i.unlisted && !listed,
            details = detailsForm(i, names, name).takeIf { i.isCard && i.unlisted && !listed },
            creditLimit = typedLimit?.let(Format::money),
            // Every sender of a wallet is its provider's.
            senders = if (i.isWallet) null else senders(reporters),
            hidden = i.archived,
            countsInSpend = i.countsInSpend.takeIf { away != null && !i.archived },
            abroad = away != null,
            perks = CardPerks(catalog, today),
            billDate = SettingsPresenter.cycleRows(catalog, listOf(i), cycles, today).firstOrNull(),
        )
    }
}
