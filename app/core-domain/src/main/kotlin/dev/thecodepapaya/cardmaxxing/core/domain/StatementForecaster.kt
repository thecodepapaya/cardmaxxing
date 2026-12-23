package dev.thecodepapaya.cardmaxxing.core.domain

import dev.thecodepapaya.cardmaxxing.core.model.BillingCycleEstimate
import dev.thecodepapaya.cardmaxxing.core.model.BillingCycleMethod
import dev.thecodepapaya.cardmaxxing.core.model.DateWindow
import dev.thecodepapaya.cardmaxxing.core.model.Event
import dev.thecodepapaya.cardmaxxing.core.model.Instrument
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentId
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentKind
import dev.thecodepapaya.cardmaxxing.core.model.Paise
import java.time.LocalDate

/** The card's bill as it stands today: what is unbilled and what the next statement should come to. */
data class StatementForecast(
    val instrumentId: InstrumentId,
    /** The statement cycle containing today, from the estimated statement day. */
    val cycle: DateWindow,
    /** Next statement date (cycle end). */
    val statementDate: LocalDate,
    /** statementDate + grace days, when grace days are known. */
    val dueDate: LocalDate?,
    /** The last statement seen on or before today, the baseline for carried-over balance. */
    val lastStatement: ObservedStatement?,
    /** Days of ledger counted as unbilled, up to today. Null when today is already past them (nothing unbilled yet). */
    val unbilledWindow: DateWindow?,
    /** Purchases minus refunds since the last statement (or cycle start), up to today. Never negative. */
    val unbilledSpend: Paise,
    /** Activity in the unbilled window: spend, refunds, fees and EMI adjustment. */
    val unbilledActivity: CardActivity,
    /**
     * Last statement's total due, plus activity between it and the current cycle (statements missed by SMS), minus
     * payments received since. Negative is a credit balance. Zero when no baseline exists.
     */
    val carriedOver: Paise,
    /** False when no earlier statement with a stated total due exists, so carriedOver is assumed zero. */
    val hasBaseline: Boolean,
    /** max(0, carriedOver + unbilled activity net). Interest and charges not seen by SMS are not included. */
    val predictedAmount: Paise,
)

/** Pure. Feed it deduplicated events (DefaultUpiDeduplicator). */
object StatementForecaster {

    private val TOLERANCE: Long =DefaultBillingCycleEstimator.TOLERANCE_DAYS.toLong()

    /** Null for anything but a credit card with an estimated statement day. */
    fun forecast(instrument: Instrument, events: List<Event>, estimate: BillingCycleEstimate, today: LocalDate): StatementForecast? {
        if (instrument.kind != InstrumentKind.CREDIT_CARD) return null
        val day = estimate.statementDay ?: return null
        if (estimate.method == BillingCycleMethod.NONE) return null

        val id = instrument.id
        val upToToday = events.filter { it.instrumentId == id && !it.date.isAfter(today) }
        val last = StatementHistory.statements(id, upToToday, today, day).lastOrNull()
        var cycle = DomainDates.statementCycle(today, day)
        // This cycle's statement already arrived (on its day or a little early): the bill being built is the next one.
        if (last != null && !last.statementDate.isBefore(cycle.end.minusDays(TOLERANCE))) {
            cycle = DomainDates.statementCycle(cycle.end.plusDays(1), day)
        }

        // The observed statement closes the previous cycle when it is within the drift tolerance of the cycle start;
        // an older one means statements were missed, and the activity in between is carried over.
        val previousEnd = cycle.start.minusDays(1)
        val closesPrevious = last != null && !last.statementDate.isBefore(previousEnd.minusDays(TOLERANCE))
        // A stated date is trusted as the cut-off. An unstated one is an arrival date, which can be later than the
        // statement was generated; never start after the cycle start then, or spend in between would be lost.
        val unbilledStart = when {
            !closesPrevious -> cycle.start
            last.dateStated -> last.statementDate.plusDays(1)
            else -> minOf(last.statementDate, previousEnd).plusDays(1)
        }
        val unbilledWindow = if (unbilledStart.isAfter(today)) null else DateWindow(unbilledStart, today)
        val unbilled = unbilledWindow?.let { CardActivity.of(id, upToToday, it) } ?: CardActivity.NONE

        val baseline = last?.totalDue
        val carried: Paise = if (last == null || baseline == null) {
            Paise.ZERO
        } else {
            val gap = if (closesPrevious) {
                Paise.ZERO
            } else {
                CardActivity.of(id, upToToday, DateWindow(last.statementDate.plusDays(1), previousEnd)).net
            }
            baseline + gap - CardActivity.payments(id, upToToday) { last.precedes(it) }
        }

        return StatementForecast(
            instrumentId = id,
            cycle = cycle,
            statementDate = cycle.end,
            dueDate = estimate.graceDays?.let { cycle.end.plusDays(it.toLong()) },
            lastStatement = last,
            unbilledWindow = unbilledWindow,
            unbilledSpend = maxZero(unbilled.spend - unbilled.refunds),
            unbilledActivity = unbilled,
            carriedOver = carried,
            hasBaseline = baseline != null,
            predictedAmount = maxZero(carried + unbilled.net),
        )
    }
}
