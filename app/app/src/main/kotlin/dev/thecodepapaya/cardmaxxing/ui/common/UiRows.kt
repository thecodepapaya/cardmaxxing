package dev.thecodepapaya.cardmaxxing.ui.common

import dev.thecodepapaya.cardmaxxing.ui.format.Format
import dev.thecodepapaya.cardmaxxing.core.domain.DueStatus
import dev.thecodepapaya.cardmaxxing.core.model.BalanceEstimate
import dev.thecodepapaya.cardmaxxing.core.model.BillingCycleEstimate
import dev.thecodepapaya.cardmaxxing.core.model.Entitlement
import dev.thecodepapaya.cardmaxxing.core.model.Event
import dev.thecodepapaya.cardmaxxing.core.domain.ForeignSum
import dev.thecodepapaya.cardmaxxing.core.model.Instrument
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentId
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentKind
import dev.thecodepapaya.cardmaxxing.core.model.serialization.indiaDate
import java.time.Instant
import java.time.LocalDate

/** One balance figure with its provenance (D46). Never carries a "changed" or "corrected" flag (D47). */
data class BalanceRow(
    val instrumentId: InstrumentId,
    val instrumentName: String,
    val label: String,
    val amount: String,
    /** Empty for a wallet: its [label] says the day. */
    val provenance: String,
    val estimated: Boolean,
)

fun balanceRow(b: BalanceEstimate, names: Names, now: Instant): BalanceRow = BalanceRow(
    instrumentId = b.anchor.instrumentId,
    instrumentName = names.of(b.anchor.instrumentId),
    label = if (names.isWallet(b.anchor.instrumentId)) Format.walletBalance(b.anchor.observedAt, now.indiaDate()) else Format.balanceKind(b.anchor.kind),
    amount = Format.money(b.amount),
    provenance = if (names.isWallet(b.anchor.instrumentId)) "" else Format.balanceProvenance(b.basis, b.eventsApplied, b.anchor.observedAt, now),
    estimated = b.basis == dev.thecodepapaya.cardmaxxing.core.model.BalanceBasis.ESTIMATED,
)

/** The balance a bank of another country stated last, in its own currency (P104). Null when it stated none. */
fun balanceAbroad(i: Instrument, names: Names, now: Instant): BalanceRow? = i.away?.let { away ->
    away.balance?.let {
        BalanceRow(i.id, names.of(i), Format.balanceKind(it.kind), Format.money(ForeignSum(away.currency, it.hundredths)), "Updated " + Format.ago(it.observedAt, now), estimated = false)
    }
}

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
    /** At least the minimum has been paid, so there is no minimum left to ask for ([minimumDue] is null then). */
    val minimumPaid: Boolean = false,
)

/**
 * Dues across credit cards, earliest first: per card, the latest bill seen in SMS while it is open (an unpaid overdue
 * bill stays listed), else the predicted next bill (core-domain DuesCalendar). Bills more than [horizonDays] ahead
 * are left out, and so is a card of another country: its bills are in no rupees (P104).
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
    return instruments.filter { it.kind == InstrumentKind.CREDIT_CARD && !it.archived && !it.isAbroad }.mapNotNull { i ->
        val estimate = Bills.effectiveEstimate(i, cycleBy[i.id], names.issuer(i.issuerId)?.typicalGraceDays)
        val d = Bills.currentDue(i, events, estimate, today) ?: return@mapNotNull null
        val predicted = d.status == DueStatus.PREDICTED
        val minimum = d.minimumDue
        val minimumPaid = d.status == DueStatus.MINIMUM_PAID || (!predicted && minimum != null && minimum.value > 0 && d.paid.value >= minimum.value)
        DueRow(
            instrumentId = i.id,
            instrumentName = names.of(i),
            dueDate = d.dueDate,
            dueDateText = Format.date(d.dueDate, today),
            whenText = Format.dueIn(d.dueDate, today),
            amount = Bills.remaining(d)?.let(Format::money),
            minimumDue = if (predicted || minimumPaid) null else minimum?.let(Format::money),
            predicted = predicted,
            minimumPaid = minimumPaid,
        )
    }.filter { !it.dueDate.isAfter(today.plusDays(horizonDays)) }.sortedBy { it.dueDate }
}
