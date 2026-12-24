package dev.thecodepapaya.cardmaxxing.core.domain

import dev.thecodepapaya.cardmaxxing.core.model.BillingCycleEstimate
import dev.thecodepapaya.cardmaxxing.core.model.BillingCycleMethod
import dev.thecodepapaya.cardmaxxing.core.model.DueReminder
import dev.thecodepapaya.cardmaxxing.core.model.Event
import dev.thecodepapaya.cardmaxxing.core.model.Instrument
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentKind
import dev.thecodepapaya.cardmaxxing.core.model.StatementGenerated
import dev.thecodepapaya.cardmaxxing.core.model.catalog.Issuer
import dev.thecodepapaya.cardmaxxing.core.ports.BillingCycleEstimator
import java.time.LocalDate
import java.time.YearMonth
import kotlin.math.abs
import kotlin.math.min

/**
 * phone-data-model 8.3. Statement day from statement SMS (the arrival date stands in for an unstated statement
 * date), voted as the most common day of month with a tolerance of [TOLERANCE_DAYS] and month-end clamping; fallback
 * from stated due dates minus the issuer's typical grace days; manual override always wins.
 *
 * Grace days (rules 5 and 8) come from the card's own statements, else the user's pay-by day
 * ([Instrument.dueDayOverride]), else the issuer's typical grace days. A card whose bank the catalog does not know
 * has no issuer here, so without statements or a pay-by day it gets no grace days and no guessed due date. The
 * pay-by day needs a statement day to count from: with none, the issuer's figure (if any) is all that is reported.
 *
 * Only events dated on or before today are used, so the result depends only on the inputs.
 */
class DefaultBillingCycleEstimator : BillingCycleEstimator {

    override fun estimate(instrument: Instrument, events: List<Event>, issuer: Issuer?, today: LocalDate): BillingCycleEstimate {
        if (instrument.kind != InstrumentKind.CREDIT_CARD) return none(instrument, graceDays = null)

        val own = events.filter { it.instrumentId == instrument.id && !it.date.isAfter(today) }.sortedWith(EVENT_ORDER)
        val statements = own.filterIsInstance<StatementGenerated>()
        val statementObs = observations(statements.map { it.statementDate ?: it.date })
        val grace = Grace(graceDays(statements), instrument.dueDayOverride, issuer?.typicalGraceDays)

        val override = instrument.statementDayOverride
        if (override != null) {
            val support = statementObs.count { supports(it, override) }
            return build(instrument, override, BillingCycleMethod.USER_OVERRIDE, 1.0, support, statementObs.size, grace, own, today)
        }

        if (statementObs.isNotEmpty()) {
            val v = vote(statementObs)!!
            val confidence = confidence(v.support, statementObs.size)
            return build(instrument, v.day, BillingCycleMethod.STATEMENT_HISTORY, confidence, v.support, statementObs.size, grace, own, today)
        }

        val issuerGrace = issuer?.typicalGraceDays
        if (issuerGrace != null) {
            val derived = observations(statedDueDates(own).map { it.minusDays(issuerGrace.toLong()) })
            val v = vote(derived)
            if (v != null) {
                val confidence = 0.5 * confidence(v.support, derived.size)
                return build(instrument, v.day, BillingCycleMethod.DUE_DATE_MINUS_GRACE, confidence, v.support, derived.size, grace, own, today)
            }
        }
        return none(instrument, grace.fixed).copy(nextDueDate = statedDueDates(own).firstOrNull { !it.isBefore(today) })
    }

    private fun build(
        instrument: Instrument,
        day: Int,
        method: BillingCycleMethod,
        confidence: Double,
        support: Int,
        total: Int,
        grace: Grace,
        own: List<Event>,
        today: LocalDate,
    ): BillingCycleEstimate {
        val nextStatement = DomainDates.nextStatementDate(today, day)
        val lastStatement = DomainDates.lastStatementDateOnOrBefore(today, day)
        // Rule 7: the earliest computed due date on or after today. With a pay-by day the gap differs by month, so
        // the grace days reported are those of the statement that due date belongs to.
        val computed = listOf(lastStatement, nextStatement)
            .mapNotNull { s -> grace.dueAfter(s)?.let { s to it } }
            .filter { !it.second.isBefore(today) }
            .minByOrNull { it.second }
        val graceDays = if (grace.fromPayByDay) computed?.let { daysBetween(it.first, it.second).toInt() } else grace.fixed
        return BillingCycleEstimate(
            instrumentId = instrument.id,
            statementDay = day,
            method = method,
            confidence = confidence,
            supportingObservations = support,
            totalObservations = total,
            graceDays = graceDays,
            nextStatementDate = nextStatement,
            nextDueDate = statedDueDates(own).firstOrNull { !it.isBefore(today) } ?: computed?.second,
        )
    }

    private fun none(instrument: Instrument, graceDays: Int?) = BillingCycleEstimate(
        instrumentId = instrument.id,
        statementDay = null,
        method = BillingCycleMethod.NONE,
        confidence = 0.0,
        supportingObservations = 0,
        totalObservations = 0,
        graceDays = graceDays,
        nextStatementDate = null,
        nextDueDate = null,
    )

    /**
     * Where grace days come from, in the order of rule 8: the card's statements, the user's pay-by day, the issuer.
     * [fixed] is the number that does not need a statement date.
     */
    private class Grace(private val fromStatements: Int?, private val payByDay: Int?, private val fromIssuer: Int?) {
        val fromPayByDay: Boolean get() = fromStatements == null && payByDay != null
        val fixed: Int? get() = fromStatements ?: fromIssuer

        /** The due date of the statement dated [statement], or null when no grace is known. */
        fun dueAfter(statement: LocalDate): LocalDate? = when {
            fromStatements != null -> statement.plusDays(fromStatements.toLong())
            payByDay != null -> payByDate(statement, payByDay)
            fromIssuer != null -> statement.plusDays(fromIssuer.toLong())
            else -> null
        }
    }

    companion object {
        /** An observation supports day D when it is within this many days of D clamped to its month. */
        const val TOLERANCE_DAYS = 2

        /** Statement SMS this close to an earlier one are the same statement sent twice. */
        const val DUPLICATE_WINDOW_DAYS = 3L

        /** Only the most recent observations vote. */
        const val MAX_OBSERVATIONS = 12

        private data class Vote(val day: Int, val support: Int, val distance: Int)

        /** Sorted, duplicates within [DUPLICATE_WINDOW_DAYS] of the previous kept one dropped, the last 12 kept. */
        internal fun observations(dates: List<LocalDate>): List<LocalDate> {
            val kept = ArrayList<LocalDate>()
            for (d in dates.distinct().sorted()) {
                val last = kept.lastOrNull()
                if (last == null || daysBetween(last, d) > DUPLICATE_WINDOW_DAYS) kept += d
            }
            return kept.takeLast(MAX_OBSERVATIONS)
        }

        internal fun distance(o: LocalDate, day: Int): Int =
            abs(o.dayOfMonth - DomainDates.clamp(YearMonth.from(o), day).dayOfMonth)

        internal fun supports(o: LocalDate, day: Int): Boolean = distance(o, day) <= TOLERANCE_DAYS

        /** Most support wins; ties go to the smaller total distance over supporting observations, then the smaller day. */
        private fun vote(obs: List<LocalDate>): Vote? {
            if (obs.isEmpty()) return null
            var best: Vote? = null
            for (d in 1..31) {
                var support = 0
                var dist = 0
                for (o in obs) {
                    val x = distance(o, d)
                    if (x <= TOLERANCE_DAYS) {
                        support++
                        dist += x
                    }
                }
                val v = Vote(d, support, dist)
                if (best == null || v.support > best.support || (v.support == best.support && v.distance < best.distance)) best = v
            }
            return best
        }

        /**
         * Rule 8: the first date after [statement] whose day of month is [payByDay], clamped to its month's length:
         * this month's if that is still ahead, else next month's. Always 1 to 31 days after the statement.
         */
        internal fun payByDate(statement: LocalDate, payByDay: Int): LocalDate {
            val month = YearMonth.from(statement)
            val sameMonth = DomainDates.clamp(month, payByDay)
            return if (sameMonth.isAfter(statement)) sameMonth else DomainDates.clamp(month.plusMonths(1), payByDay)
        }

        internal fun confidence(support: Int, n: Int): Double =
            if (n == 0) 0.0 else support.toDouble() / n * min(1.0, n / 3.0)

        /** Rule 5: most common (due date - statement date) over statements stating both; ties to the smaller. */
        private fun graceDays(statements: List<StatementGenerated>): Int? {
            val gaps = statements.mapNotNull { s ->
                val sd = s.statementDate ?: return@mapNotNull null
                val dd = s.dueDate ?: return@mapNotNull null
                daysBetween(sd, dd).toInt().takeIf { it > 0 }
            }
            if (gaps.isEmpty()) return null
            val counts = gaps.groupingBy { it }.eachCount()
            return counts.entries.sortedWith(compareByDescending<Map.Entry<Int, Int>> { it.value }.thenBy { it.key }).first().key
        }

        /** Every due date stated by a statement or reminder, distinct and ascending. */
        internal fun statedDueDates(events: List<Event>): List<LocalDate> = events.mapNotNull {
            when (it) {
                is StatementGenerated -> it.dueDate
                is DueReminder -> it.dueDate
                else -> null
            }
        }.distinct().sorted()
    }
}
