package app.cccompare.android.ui.common

import app.cccompare.android.ui.format.Format
import app.cccompare.core.model.BalanceEstimate
import app.cccompare.core.model.BillingCycleEstimate
import app.cccompare.core.model.Entitlement
import app.cccompare.core.model.Event
import app.cccompare.core.model.Instrument
import app.cccompare.core.model.InstrumentId
import app.cccompare.core.model.InstrumentKind
import java.time.Instant
import java.time.LocalDate

/** One balance figure with its provenance (D46). Never carries a "changed" or "corrected" flag (D47). */
data class BalanceRow(
    val instrumentId: InstrumentId,
    val instrumentName: String,
    val label: String,
    val amount: String,
    val provenance: String,
    val estimated: Boolean,
)

fun balanceRow(b: BalanceEstimate, names: Names, now: Instant): BalanceRow = BalanceRow(
    instrumentId = b.anchor.instrumentId,
    instrumentName = names.of(b.anchor.instrumentId),
    label = Format.balanceKind(b.anchor.kind),
    amount = Format.money(b.amount),
    provenance = Format.balanceProvenance(b.basis, b.eventsApplied, b.anchor.observedAt, now),
    estimated = b.basis == app.cccompare.core.model.BalanceBasis.ESTIMATED,
)

/** A spend gate's progress for display: fraction 0..1 and the words around it. */
data class GateRow(
    val fraction: Float,
    val spent: String,
    val threshold: String,
    val remaining: String,
    val met: Boolean,
    val window: String,
)

fun gateRow(e: Entitlement, today: LocalDate): GateRow? {
    val g = e.gate ?: return null
    val f = if (g.thresholdPaise.value <= 0) 1f else (g.eligibleSpendPaise.value.toDouble() / g.thresholdPaise.value).coerceIn(0.0, 1.0).toFloat()
    return GateRow(
        fraction = f,
        spent = Format.money(g.eligibleSpendPaise),
        threshold = Format.money(g.thresholdPaise),
        remaining = Format.money(g.remainingPaise),
        met = g.met,
        window = Format.date(g.window.start, today) + " – " + Format.date(g.window.end, today),
    )
}

/** An upcoming card payment. [predicted] is true when no statement stated the amount yet. */
data class DueRow(
    val instrumentId: InstrumentId,
    val instrumentName: String,
    val dueDate: LocalDate,
    val dueDateText: String,
    val whenText: String,
    val amount: String?,
    val minimumDue: String?,
    val predicted: Boolean,
)

/**
 * Upcoming dues across credit cards, earliest first. A stated due (statement or reminder SMS, less payments since)
 * wins; otherwise the billing-cycle estimate's next due date with the predicted statement amount.
 * Only dues within [horizonDays] of today are listed.
 */
fun upcomingDues(
    instruments: List<Instrument>,
    events: List<Event>,
    cycles: List<BillingCycleEstimate>,
    names: Names,
    today: LocalDate,
    horizonDays: Long = 45,
): List<DueRow> {
    val cycleBy = cycles.associateBy { it.instrumentId }
    return instruments.filter { it.kind == InstrumentKind.CREDIT_CARD && !it.archived }.mapNotNull { i ->
        val stated = Ledger.openDue(events, i.id, today)
        if (stated != null) {
            DueRow(i.id, names.of(i), stated.dueDate, Format.date(stated.dueDate, today), Format.dueIn(stated.dueDate, today),
                stated.remaining?.let(Format::money), stated.minimumDue?.let(Format::money), predicted = false)
        } else {
            val c = cycleBy[i.id] ?: return@mapNotNull null
            val due = c.nextDueDate ?: return@mapNotNull null
            val day = i.statementDayOverride ?: c.statementDay
            val amount = day?.let { Ledger.cycle(events, i.id, it, today).predictedStatement }
            DueRow(i.id, names.of(i), due, Format.date(due, today), Format.dueIn(due, today),
                amount?.takeIf { it.value > 0 }?.let(Format::money), null, predicted = true)
        }
    }.filter { !it.dueDate.isAfter(today.plusDays(horizonDays)) }.sortedBy { it.dueDate }
}
