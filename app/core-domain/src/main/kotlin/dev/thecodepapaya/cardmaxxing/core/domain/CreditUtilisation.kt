package dev.thecodepapaya.cardmaxxing.core.domain

import dev.thecodepapaya.cardmaxxing.core.model.BalanceKind
import dev.thecodepapaya.cardmaxxing.core.model.Event
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentId
import dev.thecodepapaya.cardmaxxing.core.model.Paise
import dev.thecodepapaya.cardmaxxing.core.ports.BalanceTracker
import java.time.Instant
import java.time.LocalDate

/** A credit limit worked out from SMS: available limit plus outstanding at the moment the available limit was read. */
data class CreditLimitEstimate(
    val instrumentId: InstrumentId,
    val limit: Paise,
    /** When the available-limit reading behind it arrived. */
    val observedAt: Instant,
    /** True when the outstanding figure at that moment was itself read from an SMS rather than estimated. */
    val outstandingObserved: Boolean,
)

data class StatementUtilisation(
    val instrumentId: InstrumentId,
    val statementDate: LocalDate,
    val amount: Paise,
    val limit: Paise,
    /** amount / limit in basis points (10000 = 100%), rounded down. */
    val basisPoints: Long,
    /** True for a forecast of the next statement rather than an observed one. */
    val predicted: Boolean,
)

/** Pure. Utilisation as the bureaus see it: the amount on the statement against the credit limit. */
object CreditUtilisation {

    /**
     * Credit limit = the latest AVAILABLE_CREDIT_LIMIT reading + the OUTSTANDING estimate made from events up to that
     * reading. Null when either is missing. A limit the user knows can always be passed directly instead.
     */
    fun inferCreditLimit(instrumentId: InstrumentId, events: List<Event>, tracker: BalanceTracker = DefaultBalanceTracker()): CreditLimitEstimate? {
        val available = tracker.estimate(instrumentId, BalanceKind.AVAILABLE_CREDIT_LIMIT, events) ?: return null
        val anchorEvent = events.first { it.id == available.anchor.sourceEventId }
        val ordered = BalanceOrder.of(events.filter { it.instrumentId == instrumentId }, BalanceKind.AVAILABLE_CREDIT_LIMIT)
        val upTo = ordered.subList(0, ordered.indexOf(anchorEvent) + 1)
        val outstanding = tracker.estimate(instrumentId, BalanceKind.OUTSTANDING, upTo) ?: return null
        return CreditLimitEstimate(
            instrumentId = instrumentId,
            limit = available.anchor.amount + outstanding.amount,
            observedAt = available.anchor.observedAt,
            outstandingObserved = outstanding.eventsApplied == 0,
        )
    }

    /**
     * One entry per observed statement with a stated total due, oldest first. Pass the estimated [statementDay] so
     * statements with no stated date are dated on their statement day rather than their SMS arrival.
     */
    fun atStatements(instrumentId: InstrumentId, events: List<Event>, limit: Paise, today: LocalDate, statementDay: Int? = null): List<StatementUtilisation> =
        StatementHistory.statements(instrumentId, events, today, statementDay).mapNotNull { s ->
            val total = s.totalDue ?: return@mapNotNull null
            of(instrumentId, s.statementDate, total, limit, predicted = false)
        }

    /** Utilisation the next statement is heading for. */
    fun predicted(forecast: StatementForecast, limit: Paise): StatementUtilisation? =
        of(forecast.instrumentId, forecast.statementDate, forecast.predictedAmount, limit, predicted = true)

    private fun of(id: InstrumentId, date: LocalDate, amount: Paise, limit: Paise, predicted: Boolean): StatementUtilisation? {
        if (limit.value <= 0) return null
        val bp = Math.multiplyExact(maxOf(0L, amount.value), 10_000L) / limit.value
        return StatementUtilisation(id, date, amount, limit, bp, predicted)
    }
}
