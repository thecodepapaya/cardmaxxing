package app.cccompare.core.domain

import app.cccompare.core.model.BillingCycleEstimate
import app.cccompare.core.model.BillingCycleMethod
import app.cccompare.core.model.DateWindow
import app.cccompare.core.model.Event
import app.cccompare.core.model.Instrument
import app.cccompare.core.model.InstrumentId
import app.cccompare.core.model.InstrumentKind
import app.cccompare.core.model.Paise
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

    /** Null for anything but a credit card with an estimated statement day. */
    fun forecast(instrument: Instrument, events: List<Event>, estimate: BillingCycleEstimate, today: LocalDate): StatementForecast? {
        if (instrument.kind != InstrumentKind.CREDIT_CARD) return null
        val day = estimate.statementDay ?: return null
        if (estimate.method == BillingCycleMethod.NONE) return null

        val id = instrument.id
        val upToToday = events.filter { it.instrumentId == id && !it.date.isAfter(today) }
        val cycle = DomainDates.statementCycle(today, day)
        val last = StatementHistory.statements(id, upToToday, today).lastOrNull()

        val unbilledStart = if (last == null) cycle.start else maxOf(cycle.start, last.statementDate.plusDays(1))
        val unbilledWindow = if (unbilledStart.isAfter(today)) null else DateWindow(unbilledStart, today)
        val unbilled = unbilledWindow?.let { CardActivity.of(id, upToToday, it) } ?: CardActivity.NONE

        val baseline = last?.totalDue
        val carried: Paise = if (last == null || baseline == null) {
            Paise.ZERO
        } else {
            val gapStart = last.statementDate.plusDays(1)
            val gap = if (gapStart.isBefore(cycle.start)) {
                CardActivity.of(id, upToToday, DateWindow(gapStart, cycle.start.minusDays(1))).net
            } else {
                Paise.ZERO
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
