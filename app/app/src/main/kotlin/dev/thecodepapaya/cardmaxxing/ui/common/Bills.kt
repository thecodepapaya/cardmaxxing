package dev.thecodepapaya.cardmaxxing.ui.common

import dev.thecodepapaya.cardmaxxing.core.domain.DomainDates
import dev.thecodepapaya.cardmaxxing.core.domain.DueEntry
import dev.thecodepapaya.cardmaxxing.core.domain.DueStatus
import dev.thecodepapaya.cardmaxxing.core.domain.DuesCalendar
import dev.thecodepapaya.cardmaxxing.core.domain.StatementForecast
import dev.thecodepapaya.cardmaxxing.core.domain.StatementForecaster
import dev.thecodepapaya.cardmaxxing.core.domain.StatementHistory
import dev.thecodepapaya.cardmaxxing.core.model.BillingCycleEstimate
import dev.thecodepapaya.cardmaxxing.core.model.BillingCycleMethod
import dev.thecodepapaya.cardmaxxing.core.model.Event
import dev.thecodepapaya.cardmaxxing.core.model.Instrument
import dev.thecodepapaya.cardmaxxing.core.model.Paise
import dev.thecodepapaya.cardmaxxing.core.model.StatementGenerated
import dev.thecodepapaya.cardmaxxing.core.model.serialization.indiaDate
import java.time.LocalDate
import java.time.YearMonth
import java.time.temporal.ChronoUnit

/**
 * Display adapters over core-domain's [StatementForecaster] and [DuesCalendar], so card detail, Home and every other
 * consumer of core-domain agree on the bill. Of its own it chooses which entry to show and applies the user's pay-by day.
 */
object Bills {

    /** An overdue bill stays on Home for this many days after its due date (until a newer statement replaces it). */
    const val OVERDUE_VISIBLE_DAYS = 45L

    /**
     * The cycle estimate to use for [instrument]. The user's statement-day override always wins (phone-data-model
     * 8.3); when the stored estimate does not reflect it yet, an override estimate is made. Its grace days are the
     * card's own or the issuer's typical ones ([issuerGraceDays], null for a bank the list does not have). The user's
     * pay-by day is not a number of days, since months differ in length: [dues] and [forecast] apply it bill by bill.
     */
    fun effectiveEstimate(instrument: Instrument, estimate: BillingCycleEstimate?, issuerGraceDays: Int?): BillingCycleEstimate? {
        val override = instrument.statementDayOverride ?: return estimate
        if (estimate != null && estimate.statementDay == override) return estimate
        return BillingCycleEstimate(
            instrumentId = instrument.id,
            statementDay = override,
            method = BillingCycleMethod.USER_OVERRIDE,
            confidence = 1.0,
            supportingObservations = estimate?.supportingObservations ?: 0,
            totalObservations = estimate?.totalObservations ?: 0,
            graceDays = estimate?.graceDays ?: issuerGraceDays,
            nextStatementDate = null,
            nextDueDate = null,
        )
    }

    /**
     * The user's pay-by day ([Instrument.dueDayOverride]) when it decides this card's due dates (rule 8): the card's
     * own bills come first, so it does not once one of them has stated both its date and its due date.
     */
    private fun payByDay(instrument: Instrument, events: List<Event>, today: LocalDate): Int? {
        val day = instrument.dueDayOverride ?: return null
        val stated = events.any { e ->
            e is StatementGenerated && e.instrumentId == instrument.id && !e.occurredAt.indiaDate().isAfter(today) &&
                e.dueDate?.let { due -> e.statementDate?.let(due::isAfter) } == true
        }
        return day.takeUnless { stated }
    }

    /** The first date after the bill of [statement] whose day of the month is [payByDay], clamped to its own month (rule 8). */
    internal fun payByDate(statement: LocalDate, payByDay: Int): LocalDate {
        val month = YearMonth.from(statement)
        val sameMonth = DomainDates.clamp(month, payByDay)
        return if (sameMonth.isAfter(statement)) sameMonth else DomainDates.clamp(month.plusMonths(1), payByDay)
    }

    fun forecast(instrument: Instrument, events: List<Event>, estimate: BillingCycleEstimate?, today: LocalDate): StatementForecast? {
        val f = estimate?.let { StatementForecaster.forecast(instrument, events, it, today) } ?: return null
        val payBy = payByDay(instrument, events, today) ?: return f
        return f.copy(dueDate = payByDate(f.statementDate, payBy))
    }

    /**
     * [DuesCalendar] for one card, each bill with its own due date. The calendar takes one number of grace days for
     * every bill, and a pay-by day is a different number for each, so with one the calendar is worked out for each
     * number that occurs (three or four at most) and every bill is taken from its own: its status follows its date.
     */
    fun dues(instrument: Instrument, events: List<Event>, estimate: BillingCycleEstimate?, today: LocalDate): List<DueEntry> {
        val payBy = payByDay(instrument, events, today) ?: return DuesCalendar.forInstrument(instrument, events, estimate, today)
        val base = estimate ?: BillingCycleEstimate(instrument.id, null, BillingCycleMethod.NONE, 0.0, 0, 0, null, null, null)
        val calendars = HashMap<Int, List<DueEntry>>()
        fun calendarFor(statement: LocalDate): List<DueEntry> {
            val days = ChronoUnit.DAYS.between(statement, payByDate(statement, payBy)).toInt()
            return calendars.getOrPut(days) { DuesCalendar.forInstrument(instrument, events, base.copy(graceDays = days), today) }
        }
        val seen = StatementHistory.statements(instrument.id, events, today, base.statementDay).map { it.statementDate }
        val next = StatementForecaster.forecast(instrument, events, base, today)?.statementDate
        // Bills known only from a reminder stated their due date: the same in every calendar.
        val any = (next ?: seen.lastOrNull() ?: today).let(::calendarFor)
        return (
            any.filter { it.statementDate == null } +
                seen.flatMap { date -> calendarFor(date).filter { it.statementDate == date && it.status != DueStatus.PREDICTED } } +
                next?.let { date -> calendarFor(date).filter { it.status == DueStatus.PREDICTED } }.orEmpty()
            ).sortedBy { it.dueDate }
    }

    /** Statuses of an observed bill that still needs paying. MINIMUM_PAID counts only until its due date. */
    fun isOpen(d: DueEntry, today: LocalDate): Boolean = when (d.status) {
        DueStatus.UPCOMING, DueStatus.PARTIALLY_PAID, DueStatus.PAYMENT_SEEN -> true
        DueStatus.MINIMUM_PAID -> !today.isAfter(d.dueDate)
        DueStatus.OVERDUE -> !d.dueDate.isBefore(today.minusDays(OVERDUE_VISIBLE_DAYS))
        DueStatus.PREDICTED, DueStatus.NOTHING_DUE, DueStatus.PAID -> false
    }

    /**
     * The one bill to show for a credit card: the latest observed bill (statement or reminder) while it is open,
     * overdue included; otherwise the predicted next bill, when there is something to bill; null when neither exists.
     */
    fun currentDue(instrument: Instrument, events: List<Event>, estimate: BillingCycleEstimate?, today: LocalDate): DueEntry? {
        val entries = dues(instrument, events, estimate, today)
        val latestObserved = entries.filter { it.status != DueStatus.PREDICTED }.maxByOrNull { it.dueDate }
        if (latestObserved != null && isOpen(latestObserved, today)) return latestObserved
        return entries.firstOrNull { it.status == DueStatus.PREDICTED && (it.totalDue?.value ?: 0) > 0 }
    }

    /** Stated (or predicted) total less payments that belong to the bill, floored at zero. Null when no amount is known. */
    fun remaining(d: DueEntry): Paise? = d.totalDue?.let { if (it.value > d.paid.value) it - d.paid else Paise.ZERO }
}
