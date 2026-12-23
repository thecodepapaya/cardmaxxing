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
 * Only events dated on or before today are used, so the result depends only on the inputs.
 */
class DefaultBillingCycleEstimator : BillingCycleEstimator {

    override fun estimate(instrument: Instrument, events: List<Event>, issuer: Issuer?, today: LocalDate): BillingCycleEstimate {
        if (instrument.kind != InstrumentKind.CREDIT_CARD) return none(instrument, graceDays = null)

        val own = events.filter { it.instrumentId == instrument.id && !it.date.isAfter(today) }.sortedWith(EVENT_ORDER)
        val statements = own.filterIsInstance<StatementGenerated>()
        val statementObs = observations(statements.map { it.statementDate ?: it.date })
        val graceDays = graceDays(statements) ?: issuer?.typicalGraceDays

        val override = instrument.statementDayOverride
        if (override != null) {
            val support = statementObs.count { supports(it, override) }
            return build(instrument, override, BillingCycleMethod.USER_OVERRIDE, 1.0, support, statementObs.size, graceDays, own, today)
        }

        if (statementObs.isNotEmpty()) {
            val v = vote(statementObs)!!
            val confidence = confidence(v.support, statementObs.size)
            return build(instrument, v.day, BillingCycleMethod.STATEMENT_HISTORY, confidence, v.support, statementObs.size, graceDays, own, today)
        }

        val issuerGrace = issuer?.typicalGraceDays
        if (issuerGrace != null) {
            val derived = observations(statedDueDates(own).map { it.minusDays(issuerGrace.toLong()) })
            val v = vote(derived)
            if (v != null) {
                val confidence = 0.5 * confidence(v.support, derived.size)
                return build(instrument, v.day, BillingCycleMethod.DUE_DATE_MINUS_GRACE, confidence, v.support, derived.size, graceDays, own, today)
            }
        }
        return none(instrument, graceDays).copy(nextDueDate = statedDueDates(own).firstOrNull { !it.isBefore(today) })
    }

    private fun build(
        instrument: Instrument,
        day: Int,
        method: BillingCycleMethod,
        confidence: Double,
        support: Int,
        total: Int,
        graceDays: Int?,
        own: List<Event>,
        today: LocalDate,
    ): BillingCycleEstimate {
        val nextStatement = DomainDates.nextStatementDate(today, day)
        return BillingCycleEstimate(
            instrumentId = instrument.id,
            statementDay = day,
            method = method,
            confidence = confidence,
            supportingObservations = support,
            totalObservations = total,
            graceDays = graceDays,
            nextStatementDate = nextStatement,
            nextDueDate = nextDueDate(own, today, day, nextStatement, graceDays),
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

    /** Rule 7: the earliest stated due date on or after today, else the earliest computed one on or after today. */
    private fun nextDueDate(own: List<Event>, today: LocalDate, day: Int, nextStatement: LocalDate, graceDays: Int?): LocalDate? {
        statedDueDates(own).firstOrNull { !it.isBefore(today) }?.let { return it }
        if (graceDays == null) return null
        val g = graceDays.toLong()
        return listOf(DomainDates.lastStatementDateOnOrBefore(today, day).plusDays(g), nextStatement.plusDays(g))
            .filter { !it.isBefore(today) }
            .minOrNull()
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
