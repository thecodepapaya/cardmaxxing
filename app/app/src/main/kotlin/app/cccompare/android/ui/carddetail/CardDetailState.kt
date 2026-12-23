package app.cccompare.android.ui.carddetail

import app.cccompare.android.ui.common.BalanceRow
import app.cccompare.android.ui.common.Bills
import app.cccompare.android.ui.common.GateRow
import app.cccompare.android.ui.common.Ledger
import app.cccompare.android.ui.common.Names
import app.cccompare.android.ui.common.balanceRow
import app.cccompare.android.ui.common.gateRow
import app.cccompare.android.ui.format.Format
import app.cccompare.core.domain.DueStatus
import app.cccompare.core.model.BalanceEstimate
import app.cccompare.core.model.BenefitType
import app.cccompare.core.model.BillingCycleEstimate
import app.cccompare.core.model.EmiConversion
import app.cccompare.core.model.Entitlement
import app.cccompare.core.model.EntitlementState
import app.cccompare.core.model.EntitlementStatus
import app.cccompare.core.model.Event
import app.cccompare.core.model.FeeCharged
import app.cccompare.core.model.Instrument
import app.cccompare.core.model.InstrumentId
import app.cccompare.core.model.InstrumentKind
import app.cccompare.core.model.Paise
import app.cccompare.core.model.PaymentReceived
import app.cccompare.core.model.Refund
import app.cccompare.core.model.Spend
import app.cccompare.core.model.catalog.CatalogSnapshot
import app.cccompare.core.model.catalog.EarnUnit
import app.cccompare.core.model.serialization.indiaDate
import java.time.Instant
import java.time.LocalDate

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
)

data class BenefitRow(
    val ruleId: String,
    val title: String,
    val type: BenefitType,
    val status: EntitlementStatus,
    val statusLabel: String,
    val explanation: String,
    val gate: GateRow?,
    /** "1 of 2 used" for quota benefits. */
    val usage: String?,
    /** Earn progress, for example "₹120 of ₹500 cap". */
    val earn: String?,
    val earnFraction: Float?,
    val period: String?,
    val canLogUse: Boolean,
)

data class TxnRow(val title: String, val subtitle: String, val amount: String, val credit: Boolean)

data class CardDetailUiState(
    val loading: Boolean = true,
    val notFound: Boolean = false,
    val id: InstrumentId? = null,
    val name: String = "",
    val subtitle: String = "",
    val productName: String? = null,
    val needsMapping: Boolean = false,
    val balances: List<BalanceRow> = emptyList(),
    val cycle: CycleSection? = null,
    /** Shown instead of [cycle] on a credit card whose statement day is unknown. */
    val cycleMissingHint: String? = null,
    /** Debit cards and accounts: spend this calendar month. */
    val monthSpend: String? = null,
    val benefits: List<BenefitRow> = emptyList(),
    val recent: List<TxnRow> = emptyList(),
    /** One-off feedback for a snackbar, such as a logged visit or a failed write. */
    val message: String? = null,
)

object CardDetailPresenter {

    fun benefitRow(e: Entitlement, title: String, today: LocalDate): BenefitRow {
        val earnText = e.earn?.let { p ->
            fun u(v: Long) = if (p.unit == EarnUnit.PAISE) Format.money(app.cccompare.core.model.Paise(v)) else Format.points(v)
            if (p.cap != null) "${u(p.earned)} of ${u(p.cap!!)} cap" else "${u(p.earned)} earned"
        }
        val earnFraction = e.earn?.let { p -> p.cap?.takeIf { it > 0 }?.let { (p.earned.toDouble() / it).coerceIn(0.0, 1.0).toFloat() } }
        return BenefitRow(
            ruleId = e.ruleId,
            title = title,
            type = e.benefitType,
            status = e.status,
            statusLabel = Format.status(e.status),
            explanation = e.explanation,
            gate = gateRow(e, today),
            usage = if (e.quota != null && e.used != null) "${e.used} of ${e.quota} used" else null,
            earn = earnText,
            earnFraction = earnFraction,
            period = e.period?.let { Format.date(it.start, today) + " – " + Format.date(it.end, today) },
            canLogUse = Format.isLounge(e.benefitType) && e.status == EntitlementStatus.UNLOCKED,
        )
    }

    fun txnRow(e: Event, names: Names, today: LocalDate): TxnRow? {
        val whenText = Format.dateTime(e.occurredAt, today)
        return when (e) {
            is Spend -> TxnRow(e.merchantRaw ?: "Spend", "${Format.rail(e.rail)} · $whenText", Format.money(e.amount), false)
            is Refund -> TxnRow(e.merchantRaw ?: if (e.isReversal) "Reversal" else "Refund", "${Format.rail(e.rail)} · $whenText", Format.money(e.amount), true)
            is PaymentReceived -> TxnRow("Payment received", "${Format.rail(e.rail)} · $whenText", Format.money(e.amount), true)
            is FeeCharged -> TxnRow("Fee: " + e.feeKind.name.lowercase().replace('_', ' '), whenText, Format.money(e.amount), false)
            is EmiConversion -> TxnRow("Converted to EMI" + (e.tenureMonths?.let { " ($it months)" } ?: ""), whenText, Format.money(e.amount), false)
            else -> null
        }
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
                )
            } else {
                hint = "Statement day not known yet. It is estimated from statement SMS, or you can set it in Settings › Advanced."
            }
        } else {
            monthSpend = Format.money(Ledger.totals(events, id, Ledger.month(today), today).net)
        }

        val recent = events.asSequence()
            .filter { it.instrumentId == id && !it.occurredAt.indiaDate().isAfter(today) }
            .sortedWith(compareByDescending<Event> { it.occurredAt }.thenByDescending { it.id.value })
            .mapNotNull { txnRow(it, names, today) }
            .take(20).toList()

        return CardDetailUiState(
            loading = false,
            id = id,
            name = names.of(i),
            subtitle = listOfNotNull(Format.instrumentKind(i.kind), names.issuerName(i)).joinToString(" · "),
            productName = product?.name,
            needsMapping = i.isCard && i.productId == null,
            balances = balances.filter { it.anchor.instrumentId == id }.sortedBy { it.anchor.kind }.map { balanceRow(it, names, now) },
            cycle = cycle,
            cycleMissingHint = hint,
            monthSpend = monthSpend,
            benefits = entitlements?.entitlements.orEmpty().filter { it.instrumentId == id }
                .map { benefitRow(it, titles[it.ruleId] ?: Format.benefitType(it.benefitType), today) },
            recent = recent,
        )
    }
}
