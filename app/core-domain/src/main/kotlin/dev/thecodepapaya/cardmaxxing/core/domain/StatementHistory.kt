package dev.thecodepapaya.cardmaxxing.core.domain

import dev.thecodepapaya.cardmaxxing.core.model.DateWindow
import dev.thecodepapaya.cardmaxxing.core.model.EmiConversion
import dev.thecodepapaya.cardmaxxing.core.model.Event
import dev.thecodepapaya.cardmaxxing.core.model.EventId
import dev.thecodepapaya.cardmaxxing.core.model.FeeCharged
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentId
import dev.thecodepapaya.cardmaxxing.core.model.Paise
import dev.thecodepapaya.cardmaxxing.core.model.PaymentReceived
import dev.thecodepapaya.cardmaxxing.core.model.Refund
import dev.thecodepapaya.cardmaxxing.core.model.Spend
import dev.thecodepapaya.cardmaxxing.core.model.StatementGenerated
import java.time.Instant
import java.time.LocalDate

/**
 * One statement as the SMS told it. Statement SMS within 3 days of an earlier one are the same statement sent twice
 * (phone-data-model 8.3 rule 2); their stated figures are merged, earliest first, and a stated statement date replaces
 * one inferred from arrival.
 */
data class ObservedStatement(
    val instrumentId: InstrumentId,
    /**
     * Effective statement date: the stated one; for an unstated one, the India arrival date moved back to the nominal
     * statement date it follows (estimated statement day, at most [DefaultBillingCycleEstimator.TOLERANCE_DAYS] earlier,
     * month-end clamped) when a statement day is known, else the arrival date itself.
     */
    val statementDate: LocalDate,
    /** True when an SMS stated the statement date; false when [statementDate] comes from the arrival date. */
    val dateStated: Boolean,
    /** Arrival of the first SMS for this statement. */
    val arrivedAt: Instant,
    val totalDue: Paise?,
    val minimumDue: Paise?,
    val dueDate: LocalDate?,
    val eventIds: List<EventId>,
) {
    /** True when a payment belongs after this statement: dated after it, or received after its SMS arrived. */
    fun precedes(e: Event): Boolean = e.date.isAfter(statementDate) || !e.occurredAt.isBefore(arrivedAt)
}

object StatementHistory {

    /**
     * Observed statements on one instrument dated on or before [today], oldest first. [statementDay], the estimated or
     * overridden statement day, lets a statement SMS with no stated date that arrived a day or two late be dated on
     * the statement day it belongs to rather than on its arrival.
     */
    fun statements(instrumentId: InstrumentId, events: List<Event>, today: LocalDate, statementDay: Int? = null): List<ObservedStatement> {
        val raw = events.asSequence()
            .filter { it.instrumentId == instrumentId && !it.date.isAfter(today) }
            .filterIsInstance<StatementGenerated>()
            .map { it to effectiveDate(it, statementDay) }
            .sortedWith(compareBy<Pair<StatementGenerated, LocalDate>> { it.second }.thenComparing({ it.first }, EVENT_ORDER))
            .toList()
        val out = ArrayList<ObservedStatement>()
        for ((s, date) in raw) {
            val last = out.lastOrNull()
            if (last != null && daysBetween(last.statementDate, date) <= DefaultBillingCycleEstimator.DUPLICATE_WINDOW_DAYS) {
                out[out.lastIndex] = last.copy(
                    // A date an SMS stated beats one inferred from arrival.
                    statementDate = if (!last.dateStated && s.statementDate != null) s.statementDate!! else last.statementDate,
                    arrivedAt = minOf(last.arrivedAt, s.occurredAt),
                    dateStated = last.dateStated || s.statementDate != null,
                    totalDue = last.totalDue ?: s.totalDue,
                    minimumDue = last.minimumDue ?: s.minimumDue,
                    dueDate = last.dueDate ?: s.dueDate,
                    eventIds = last.eventIds + s.id,
                )
            } else {
                out += ObservedStatement(instrumentId, date, s.statementDate != null, s.occurredAt, s.totalDue, s.minimumDue, s.dueDate, listOf(s.id))
            }
        }
        return out
    }

    /**
     * The stated statement date; else the latest nominal statement date for [statementDay] on or before the arrival
     * date and within the drift tolerance of it; else the arrival date.
     */
    internal fun effectiveDate(s: StatementGenerated, statementDay: Int?): LocalDate {
        s.statementDate?.let { return it }
        val arrival = s.date
        if (statementDay == null) return arrival
        val nominal = DomainDates.lastStatementDateOnOrBefore(arrival, statementDay)
        return if (daysBetween(nominal, arrival) <= DefaultBillingCycleEstimator.TOLERANCE_DAYS) nominal else arrival
    }
}

/**
 * What a stretch of ledger adds to a card's next bill: purchases minus refunds, plus fees, with EMI conversions moved
 * off the bill (the converted purchase is removed and its first instalment added when the tenure is known; interest
 * is not known from SMS and is left out).
 */
data class CardActivity(
    val spend: Paise,
    val refunds: Paise,
    val fees: Paise,
    /** Negative: converted purchases removed; positive part: first instalments added. */
    val emiAdjustment: Paise,
) {
    val net: Paise get() = spend - refunds + fees + emiAdjustment

    companion object {
        val NONE = CardActivity(Paise.ZERO, Paise.ZERO, Paise.ZERO, Paise.ZERO)

        fun of(instrumentId: InstrumentId, events: List<Event>, window: DateWindow): CardActivity {
            val spendById = events.filterIsInstance<Spend>().associateBy { it.id }
            var spend = 0L
            var refunds = 0L
            var fees = 0L
            var emi = 0L
            for (e in events) {
                if (e.instrumentId != instrumentId || e.date !in window) continue
                when (e) {
                    is Spend -> spend += e.amount.value
                    is Refund -> refunds += e.amount.value
                    is FeeCharged -> fees += e.amount.value
                    is EmiConversion -> {
                        // Remove the purchase only when the ledger counted it; otherwise there is nothing to remove.
                        val original = e.originalEventId
                        if (original != null && original in spendById) emi -= e.amount.value
                        val tenure = e.tenureMonths
                        if (tenure != null && tenure > 0) emi += ceilDiv(e.amount.value, tenure.toLong())
                    }
                    else -> Unit
                }
            }
            return CardActivity(Paise(spend), Paise(refunds), Paise(fees), Paise(emi))
        }

        fun payments(instrumentId: InstrumentId, events: List<Event>, filter: (PaymentReceived) -> Boolean): Paise =
            Paise(events.filterIsInstance<PaymentReceived>().filter { it.instrumentId == instrumentId && filter(it) }.sumOf { it.amount.value })

        private fun ceilDiv(a: Long, b: Long): Long = -Math.floorDiv(-a, b)
    }
}
