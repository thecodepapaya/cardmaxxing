package dev.thecodepapaya.cardmaxxing.ui.common

import dev.thecodepapaya.cardmaxxing.core.domain.DomainDates
import dev.thecodepapaya.cardmaxxing.core.domain.DueEntry
import dev.thecodepapaya.cardmaxxing.core.domain.DueStatus
import dev.thecodepapaya.cardmaxxing.core.domain.DuesCalendar
import dev.thecodepapaya.cardmaxxing.core.domain.StatementForecast
import dev.thecodepapaya.cardmaxxing.core.domain.StatementForecaster
import dev.thecodepapaya.cardmaxxing.core.model.BillingCycleEstimate
import dev.thecodepapaya.cardmaxxing.core.model.BillingCycleMethod
import dev.thecodepapaya.cardmaxxing.core.model.Event
import dev.thecodepapaya.cardmaxxing.core.model.Instrument
import dev.thecodepapaya.cardmaxxing.core.model.Paise
import java.time.LocalDate
import java.time.YearMonth
import java.time.temporal.ChronoUnit

/**
 * Display adapters over core-domain's [StatementForecaster] and [DuesCalendar], so card detail, Home and every other
 * consumer of core-domain agree on the bill. No arithmetic of its own beyond choosing which entry to show.
 */
object Bills {

    /** An overdue bill stays on Home for this many days after its due date (until a newer statement replaces it). */
    const val OVERDUE_VISIBLE_DAYS = 45L

    /**
     * The cycle estimate to use for [instrument]. The user's statement-day override always wins (phone-data-model
     * 8.3); when the stored estimate does not reflect it yet, an override estimate is made. Grace days follow rule 8:
     * the card's own statements, then the user's pay-by day ([Instrument.dueDayOverride]), then the issuer's typical
     * grace days ([issuerGraceDays], null for a bank the list does not have). With none of them there are no grace
     * days, so an expected bill has no pay-by date: one is never assumed.
     *
     * The pay-by day is counted from the next bill after [today], so it is used only when [today] is given.
     */
    fun effectiveEstimate(
        instrument: Instrument,
        estimate: BillingCycleEstimate?,
        issuerGraceDays: Int?,
        today: LocalDate? = null,
    ): BillingCycleEstimate? {
        val override = instrument.statementDayOverride
        val day = override ?: estimate?.statementDay
        val payBy = if (day != null && today != null) payByGraceDays(instrument, day, today) else null
        if (override == null || (estimate != null && estimate.statementDay == override)) {
            // The stored estimate already went through rule 8; fill the pay-by day in only where it has not reached it yet.
            return if (estimate != null && estimate.graceDays == null && payBy != null) estimate.copy(graceDays = payBy) else estimate
        }
        // Grace days a stored estimate took from the card's own statements stand. Anything else it has is the
        // issuer's figure, which the user's pay-by day comes before.
        val fromStatements = estimate?.graceDays?.takeIf { estimate.totalObservations > 0 && it != issuerGraceDays }
        return BillingCycleEstimate(
            instrumentId = instrument.id,
            statementDay = override,
            method = BillingCycleMethod.USER_OVERRIDE,
            confidence = 1.0,
            supportingObservations = estimate?.supportingObservations ?: 0,
            totalObservations = estimate?.totalObservations ?: 0,
            graceDays = fromStatements ?: payBy ?: estimate?.graceDays ?: issuerGraceDays,
            nextStatementDate = null,
            nextDueDate = null,
        )
    }

    /**
     * Days from the next bill on [statementDay] to the user's pay-by day (rule 8): the first date after that bill whose
     * day of the month is the pay-by day, clamped to its own month. Null when the user set no pay-by day.
     */
    fun payByGraceDays(instrument: Instrument, statementDay: Int, today: LocalDate): Int? {
        val payBy = instrument.dueDayOverride ?: return null
        val statement = DomainDates.nextStatementDate(today, statementDay)
        val month = YearMonth.from(statement)
        val sameMonth = DomainDates.clamp(month, payBy)
        val due = if (sameMonth.isAfter(statement)) sameMonth else DomainDates.clamp(month.plusMonths(1), payBy)
        return ChronoUnit.DAYS.between(statement, due).toInt()
    }

    fun forecast(instrument: Instrument, events: List<Event>, estimate: BillingCycleEstimate?, today: LocalDate): StatementForecast? =
        estimate?.let { StatementForecaster.forecast(instrument, events, it, today) }

    /** Statuses of an observed bill that still needs paying. MINIMUM_PAID counts only until its due date. */
    fun isOpen(d: DueEntry, today: LocalDate): Boolean = when (d.status) {
        DueStatus.UPCOMING, DueStatus.PARTIALLY_PAID, DueStatus.PAYMENT_SEEN -> true
        DueStatus.MINIMUM_PAID -> !today.isAfter(d.dueDate)
        DueStatus.OVERDUE -> !d.dueDate.isBefore(today.minusDays(OVERDUE_VISIBLE_DAYS))
        DueStatus.PREDICTED, DueStatus.NOTHING_DUE, DueStatus.PAID -> false
    }

    /**
     * The one bill to show for a credit card: the latest observed bill (statement or reminder) while it is open,
     * overdue included; otherwise the predicted next bill; null when neither exists.
     */
    fun currentDue(instrument: Instrument, events: List<Event>, estimate: BillingCycleEstimate?, today: LocalDate): DueEntry? {
        val entries = DuesCalendar.forInstrument(instrument, events, estimate, today)
        val latestObserved = entries.filter { it.status != DueStatus.PREDICTED }.maxByOrNull { it.dueDate }
        if (latestObserved != null && isOpen(latestObserved, today)) return latestObserved
        return entries.firstOrNull { it.status == DueStatus.PREDICTED }
    }

    /** Stated (or predicted) total less payments that belong to the bill, floored at zero. Null when no amount is known. */
    fun remaining(d: DueEntry): Paise? = d.totalDue?.let { if (it.value > d.paid.value) it - d.paid else Paise.ZERO }
}
