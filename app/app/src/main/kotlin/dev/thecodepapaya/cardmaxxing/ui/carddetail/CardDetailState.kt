package dev.thecodepapaya.cardmaxxing.ui.carddetail

import androidx.compose.runtime.Immutable
import dev.thecodepapaya.cardmaxxing.ui.common.BalanceRow
import dev.thecodepapaya.cardmaxxing.ui.common.Bills
import dev.thecodepapaya.cardmaxxing.ui.common.GateRow
import dev.thecodepapaya.cardmaxxing.ui.common.Ledger
import dev.thecodepapaya.cardmaxxing.ui.common.Names
import dev.thecodepapaya.cardmaxxing.ui.common.balanceRow
import dev.thecodepapaya.cardmaxxing.ui.common.gateRow
import dev.thecodepapaya.cardmaxxing.ui.format.Format
import dev.thecodepapaya.cardmaxxing.core.domain.DueStatus
import dev.thecodepapaya.cardmaxxing.core.model.BalanceEstimate
import dev.thecodepapaya.cardmaxxing.core.model.BenefitType
import dev.thecodepapaya.cardmaxxing.core.model.BillingCycleEstimate
import dev.thecodepapaya.cardmaxxing.core.model.EmiConversion
import dev.thecodepapaya.cardmaxxing.core.model.Entitlement
import dev.thecodepapaya.cardmaxxing.core.model.EntitlementState
import dev.thecodepapaya.cardmaxxing.core.model.EntitlementStatus
import dev.thecodepapaya.cardmaxxing.core.model.Event
import dev.thecodepapaya.cardmaxxing.core.model.FeeCharged
import dev.thecodepapaya.cardmaxxing.core.model.Instrument
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentId
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentKind
import dev.thecodepapaya.cardmaxxing.core.model.Paise
import dev.thecodepapaya.cardmaxxing.core.model.PaymentReceived
import dev.thecodepapaya.cardmaxxing.core.model.Refund
import dev.thecodepapaya.cardmaxxing.core.model.Spend
import dev.thecodepapaya.cardmaxxing.core.model.catalog.CatalogSnapshot
import dev.thecodepapaya.cardmaxxing.core.model.catalog.EarnUnit
import dev.thecodepapaya.cardmaxxing.core.model.catalog.PeriodType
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
    val spendThisCycle: String,
    val unbilled: String,
    val predictedStatement: String,
    val predictedStatementDate: String,
    /** Shown under the prediction when the previous statement's unpaid balance is unknown. */
    val caveat: String?,
    val dueDate: String?,
    val dueWhen: String?,
    val dueAmount: String?,
    val minimumDue: String?,
    /** "13 days left", "Statement today". */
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
 * One benefit on one card, ready for the design system's one `BenefitCard`. Built once by
 * [CardDetailPresenter.benefitRow] and used as-is by Card detail, Benefits and Home, so the same benefit reads the
 * same everywhere. Every string is final display text; nothing is parsed while drawing.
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
     * Spend gate still to meet, drawn as threshold progress. Null once met (the status chip and the explanation say
     * so). Its window is blank when it repeats [period].
     */
    val gate: GateRow?,
    /** "1 of 2 used" for quota benefits. */
    val usage: String?,
    /** Earn progress, for example "₹120 of ₹500 cap". */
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
    /** [earn] split for drawing: the figure ("₹120") and the rest ("of ₹500 cap", "earned"). */
    val earnValue: String? = null,
    val earnRest: String? = null,
    /** The card's footer: "Valid till 31 Dec" beside a count, otherwise usage and period ("1 of 2 used · Period …"). */
    val caption: String? = null,
)

@Immutable
data class TxnRow(val title: String, val subtitle: String, val amount: String, val credit: Boolean, val key: String = title + subtitle + amount)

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
    /**
     * Set instead of [cycle] on a credit card whose statement day is unknown. Not drawn on this screen: how sure the
     * app is of a billing cycle belongs in advanced settings only (D23).
     */
    val cycleMissingHint: String? = null,
    /** Debit cards, accounts, and credit cards without a known cycle: spend this calendar month. */
    val monthSpend: String? = null,
    val benefits: List<BenefitRow> = emptyList(),
    val recent: List<TxnRow> = emptyList(),
    /** One-off feedback for a snackbar, such as a logged visit or a failed write. */
    val message: String? = null,
    /** Screen title: the name without the masked digits ("Northwind Aurora Credit"). */
    val title: String = "",
    val kind: InstrumentKind? = null,
    /** "1 – 23 Dec", the window behind [monthSpend]. */
    val monthWindow: String? = null,
    /** Last four digits, drawn on the card glyph beside the title. */
    val last4: String = "",
    /** The card catalog has not downloaded yet, so product names and benefits are not known. */
    val catalogMissing: Boolean = false,
    /** [subtitle]'s parts, drawn stacked beside the card plate: the kind ("Credit card", null when the title already says it) and the issuer. */
    val kindLabel: String? = null,
    val issuer: String? = null,
) {
    val isCreditCard: Boolean get() = kind == InstrumentKind.CREDIT_CARD
    /** Bank accounts have no benefits section. */
    val showsBenefits: Boolean get() = kind != InstrumentKind.BANK_ACCOUNT
}

object CardDetailPresenter {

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

    private fun thisPeriod(type: PeriodType?): String? = when (type) {
        PeriodType.CALENDAR_MONTH -> "this month"
        PeriodType.CALENDAR_QUARTER -> "this quarter"
        PeriodType.CALENDAR_YEAR -> "this year"
        PeriodType.STATEMENT_CYCLE -> "this cycle"
        PeriodType.CARD_ANNIVERSARY_YEAR -> "this card year"
        null -> null
    }

    /** The one [BenefitRow] for an entitlement, the same on every screen that draws it. */
    fun benefitRow(e: Entitlement, title: String, today: LocalDate): BenefitRow {
        val p = e.earn
        fun u(v: Long) = if (p?.unit == EarnUnit.PAISE) Format.money(Paise(v)) else Format.points(v)
        val earnValue = p?.let { u(it.earned) }
        val earnRest = p?.let { if (it.cap != null) "of ${u(it.cap!!)} cap" else "earned" }
        val earnFraction = p?.let { ep -> ep.cap?.takeIf { it > 0 }?.let { (ep.earned.toDouble() / it).coerceIn(0.0, 1.0).toFloat() } }
        val usable = e.quota != null && e.available != null &&
            (e.status == EntitlementStatus.UNLOCKED || e.status == EntitlementStatus.EXHAUSTED)
        val unit = if (Format.isLounge(e.benefitType)) "visit" else "use"
        val period = e.period?.let { range(it.start, it.end, today) }
        val usage = if (e.quota != null && e.used != null) "${e.used} of ${e.quota} used" else null
        val gate = gateRow(e, today)?.takeIf { !it.met }?.let { g ->
            val window = e.gate?.window?.let { w -> range(w.start, w.end, today) } ?: g.window
            g.copy(window = if (window == period) "" else window)
        }
        return BenefitRow(
            ruleId = e.ruleId,
            title = title,
            type = e.benefitType,
            status = e.status,
            statusLabel = Format.status(e.status),
            explanation = e.explanation,
            gate = gate,
            usage = usage,
            earn = if (earnValue != null) "$earnValue $earnRest" else null,
            earnFraction = earnFraction,
            period = period,
            canLogUse = Format.isLounge(e.benefitType) && e.status == EntitlementStatus.UNLOCKED,
            count = if (usable) e.available else null,
            countTotal = if (usable) e.quota else null,
            countCaption = if (usable) {
                listOfNotNull("of ${e.quota} ${unit}${if (e.quota == 1) "" else "s"} left", thisPeriod(e.period?.type)).joinToString(" ")
            } else null,
            earnValue = earnValue,
            earnRest = earnRest,
            caption = if (usable) {
                e.period?.let { "Valid till " + Format.date(it.end, today) }
            } else {
                listOfNotNull(usage, period?.let { "Period $it" }).joinToString(" · ").ifEmpty { null }
            },
        )
    }

    private val usedNote = Regex("""\s*\(\d+ of \d+ used\)$""")

    /**
     * The engine's explanation, scoped to this card: the engine writes "<count or title> on <card> x1234: <reason>",
     * and this screen already shows the card, the title and the count, so only the reason is kept. With a count
     * headline ("1 of 2 visits left") the trailing "(1 of 2 used)" repeats it and goes too. Explanations in any other
     * shape are kept whole.
     */
    fun cardScopedExplanation(explanation: String, last4: String, hasHeadline: Boolean): String {
        val marker = " x$last4: "
        val at = explanation.indexOf(marker)
        if (last4.isEmpty() || at < 0) return explanation
        var reason = explanation.substring(at + marker.length).trim()
        if (hasHeadline) reason = reason.replace(usedNote, "")
        if (reason.isEmpty()) return explanation
        return reason.replaceFirstChar { it.titlecase(Locale.ENGLISH) }
    }

    /** Order on the card screen: what can be used now first, then what is close, then the rest. */
    private fun rank(s: EntitlementStatus): Int = when (s) {
        EntitlementStatus.UNLOCKED, EntitlementStatus.EARNING -> 0
        EntitlementStatus.NEEDS_SETUP -> 1
        EntitlementStatus.IN_PROGRESS, EntitlementStatus.LOCKED -> 2
        EntitlementStatus.ACHIEVED, EntitlementStatus.CAPPED, EntitlementStatus.EXHAUSTED -> 3
        EntitlementStatus.INFO, EntitlementStatus.MISSED -> 4
    }

    fun txnRow(e: Event, names: Names, today: LocalDate): TxnRow? {
        // Non-breaking spaces keep "16 Dec" and "3:10 PM" whole when a large font wraps the line.
        val whenText = Format.dateTime(e.occurredAt, today).replace(' ', '\u00A0').replace(",\u00A0", ", ")
        val key = e.id.value
        return when (e) {
            is Spend -> TxnRow(e.merchantRaw?.let(Format::merchant) ?: "Spend", "${Format.rail(e.rail)} · $whenText", Format.money(e.amount), false, key)
            is Refund -> TxnRow(e.merchantRaw?.let(Format::merchant) ?: if (e.isReversal) "Reversal" else "Refund", "${Format.rail(e.rail)} · $whenText", Format.money(e.amount), true, key)
            is PaymentReceived -> TxnRow("Payment received", "${Format.rail(e.rail)} · $whenText", Format.money(e.amount), true, key)
            is FeeCharged -> TxnRow("Fee: " + e.feeKind.name.lowercase().replace('_', ' '), whenText, Format.money(e.amount), false, key)
            is EmiConversion -> TxnRow("Converted to EMI" + (e.tenureMonths?.let { " ($it months)" } ?: ""), whenText, Format.money(e.amount), false, key)
            else -> null
        }
    }

    private fun standing(s: DueStatus): PaymentStanding = when (s) {
        DueStatus.PREDICTED, DueStatus.NOTHING_DUE, DueStatus.PAID -> PaymentStanding.PREDICTED
        DueStatus.UPCOMING -> PaymentStanding.UNPAID
        DueStatus.PARTIALLY_PAID -> PaymentStanding.PART_PAID
        DueStatus.MINIMUM_PAID -> PaymentStanding.MINIMUM_PAID
        DueStatus.PAYMENT_SEEN -> PaymentStanding.PAYMENT_SEEN
        DueStatus.OVERDUE -> PaymentStanding.OVERDUE
    }

    private fun daysLeftText(days: Long): String = when {
        days <= 0L -> "Statement today"
        days == 1L -> "1 day left"
        else -> "$days days left"
    }

    fun build(
        id: InstrumentId,
        catalog: CatalogSnapshot?,
        instruments: List<Instrument>,
        events: List<Event>,
        balances: List<BalanceEstimate>,
        cycles: List<BillingCycleEstimate>,
        entitlements: EntitlementState?,
        now: Instant,
        today: LocalDate,
    ): CardDetailUiState {
        val names = Names(catalog, instruments)
        val i = names.instrument(id) ?: return CardDetailUiState(loading = false, notFound = true, id = id)
        val product = names.product(i.productId)
        val titles = catalog?.benefitRules?.associate { it.id to it.title }.orEmpty()
        val estimate = Bills.effectiveEstimate(i, cycles.firstOrNull { it.instrumentId == id }, names.issuer(i.issuerId)?.typicalGraceDays)

        var cycle: CycleSection? = null
        var hint: String? = null
        var monthSpend: String? = null
        if (i.kind == InstrumentKind.CREDIT_CARD) {
            val f = Bills.forecast(i, events, estimate, today)
            if (f != null) {
                val due = Bills.currentDue(i, events, estimate, today)
                val stated = due?.takeIf { it.status != DueStatus.PREDICTED }
                val dueDate = due?.dueDate ?: f.dueDate ?: estimate?.nextDueDate
                val unbilled = f.unbilledActivity.net.let { if (it.value > 0) it else Paise.ZERO }
                val totalDays = ChronoUnit.DAYS.between(f.cycle.start, f.cycle.end) + 1
                val elapsed = ChronoUnit.DAYS.between(f.cycle.start, today) + 1
                val daysToDue = dueDate?.let { ChronoUnit.DAYS.between(today, it) }
                cycle = CycleSection(
                    window = Format.date(f.cycle.start, today) + " – " + Format.date(f.cycle.end, today),
                    spendThisCycle = Format.money(f.unbilledActivity.spend),
                    unbilled = Format.money(unbilled),
                    predictedStatement = Format.money(f.predictedAmount),
                    predictedStatementDate = Format.date(f.statementDate, today),
                    caveat = if (f.hasBaseline) null else "No earlier statement seen, so any unpaid balance is not included",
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
                hint = "Statement day not known yet. It is estimated from statement SMS, or you can set it in Settings › Advanced."
            }
        }
        val month = Ledger.month(today)
        if (cycle == null) monthSpend = Format.money(Ledger.totals(events, id, month, today).net)

        val recent = events.asSequence()
            .filter { it.instrumentId == id && !it.occurredAt.indiaDate().isAfter(today) }
            .sortedWith(compareByDescending<Event> { it.occurredAt }.thenByDescending { it.id.value })
            .mapNotNull { txnRow(it, names, today) }
            .take(20).toList()

        val name = names.of(i)
        val title = names.full(i)
        val kindLabel = Format.instrumentKind(i.kind).takeIf { !it.equals(title, ignoreCase = true) }
        val issuer = names.issuerName(i)
        return CardDetailUiState(
            loading = false,
            id = id,
            name = name,
            title = title,
            // Without a catalog the title falls back to the kind ("Credit card"); do not say it twice.
            subtitle = listOfNotNull(kindLabel, issuer).joinToString(" · "),
            kindLabel = kindLabel,
            issuer = issuer,
            productName = product?.name,
            needsMapping = catalog != null && i.isCard && i.productId == null,
            balances = balances.filter { it.anchor.instrumentId == id }.sortedBy { it.anchor.kind }.map { balanceRow(it, names, now) },
            cycle = cycle,
            cycleMissingHint = hint,
            monthSpend = monthSpend,
            monthWindow = if (cycle == null) Format.date(month.start, today).substringBefore('\u00A0') + " – " + Format.date(today, today) else null,
            benefits = entitlements?.entitlements.orEmpty().filter { it.instrumentId == id }
                .map { benefitRow(it, titles[it.ruleId] ?: Format.benefitType(it.benefitType), today) }
                .map { it.copy(explanation = cardScopedExplanation(it.explanation, i.last4, it.count != null)) }
                .sortedBy { rank(it.status) },
            recent = recent,
            kind = i.kind,
            catalogMissing = catalog == null,
            last4 = i.last4,
        )
    }
}
