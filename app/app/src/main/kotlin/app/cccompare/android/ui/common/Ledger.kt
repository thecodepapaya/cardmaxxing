package app.cccompare.android.ui.common

import app.cccompare.core.model.DateWindow
import app.cccompare.core.model.DueReminder
import app.cccompare.core.model.Event
import app.cccompare.core.model.FeeCharged
import app.cccompare.core.model.InstrumentId
import app.cccompare.core.model.Paise
import app.cccompare.core.model.PaymentReceived
import app.cccompare.core.model.Rail
import app.cccompare.core.model.Refund
import app.cccompare.core.model.Spend
import app.cccompare.core.model.StatementGenerated
import app.cccompare.core.model.serialization.indiaDate
import java.time.LocalDate
import java.time.YearMonth

/**
 * Display arithmetic over the event ledger. Pure and deterministic; never used by the benefits engine (which has its
 * own eligibility rules in catalog-schema.md 4.4). Every function takes the date it should treat as today.
 */
object Ledger {

    fun clamp(ym: YearMonth, day: Int): LocalDate = ym.atDay(minOf(day, ym.lengthOfMonth()))

    /** Statement cycle containing [x] for statement day [d], exactly as catalog-schema.md 4.3. */
    fun statementCycle(x: LocalDate, d: Int): DateWindow {
        val ym = YearMonth.from(x)
        val s = clamp(ym, d)
        return if (!x.isAfter(s)) {
            DateWindow(clamp(ym.minusMonths(1), d).plusDays(1), s)
        } else {
            DateWindow(s.plusDays(1), clamp(ym.plusMonths(1), d))
        }
    }

    fun month(x: LocalDate): DateWindow = YearMonth.from(x).let { DateWindow(it.atDay(1), it.atEndOfMonth()) }

    fun inWindow(e: Event, instrumentId: InstrumentId?, w: DateWindow, today: LocalDate): Boolean {
        if (instrumentId != null && e.instrumentId != instrumentId) return false
        val d = e.occurredAt.indiaDate()
        return d in w && !d.isAfter(today)
    }

    data class Totals(
        val gross: Paise,
        val refunds: Paise,
        val fees: Paise,
        val spendCount: Int,
        val byRail: Map<Rail, Paise>,
    ) {
        /** max(0, gross - refunds). */
        val net: Paise get() = if (gross.value > refunds.value) gross - refunds else Paise.ZERO
    }

    fun totals(events: List<Event>, instrumentId: InstrumentId?, w: DateWindow, today: LocalDate): Totals {
        var gross = 0L
        var refunds = 0L
        var fees = 0L
        var count = 0
        val byRail = sortedMapOf<Rail, Long>()
        for (e in events) {
            if (!inWindow(e, instrumentId, w, today)) continue
            when (e) {
                is Spend -> {
                    gross += e.amount.value; count++
                    byRail[e.rail] = (byRail[e.rail] ?: 0L) + e.amount.value
                }
                is Refund -> {
                    refunds += e.amount.value
                    byRail[e.rail] = (byRail[e.rail] ?: 0L) - e.amount.value
                }
                is FeeCharged -> fees += e.amount.value
                else -> Unit
            }
        }
        return Totals(Paise(gross), Paise(refunds), Paise(fees), count, byRail.mapValues { Paise(it.value) })
    }

    /** The latest statement on the instrument dated on or before today, by (statement date, occurredAt, id). */
    fun lastStatement(events: List<Event>, instrumentId: InstrumentId, today: LocalDate): StatementGenerated? =
        events.asSequence()
            .filterIsInstance<StatementGenerated>()
            .filter { it.instrumentId == instrumentId && statementDate(it) <= today }
            .maxWithOrNull(compareBy<StatementGenerated>({ statementDate(it) }, { it.occurredAt }, { it.id.value }))

    fun statementDate(s: StatementGenerated): LocalDate = s.statementDate ?: s.occurredAt.indiaDate()

    /** Payments received on the instrument strictly after [after] (an India date) and on or before today. */
    fun paymentsAfter(events: List<Event>, instrumentId: InstrumentId, after: LocalDate, today: LocalDate): Paise =
        Paise(
            events.asSequence().filterIsInstance<PaymentReceived>()
                .filter { it.instrumentId == instrumentId }
                .map { it to it.occurredAt.indiaDate() }
                .filter { (_, d) -> d.isAfter(after) && !d.isAfter(today) }
                .sumOf { (p, _) -> p.amount.value },
        )

    data class Due(
        val dueDate: LocalDate,
        /** Stated total due less payments since the statement, floored at 0. Null when the SMS stated no amount. */
        val remaining: Paise?,
        val minimumDue: Paise?,
        /** True when the amount comes from a statement or reminder SMS; false when predicted from spend. */
        val stated: Boolean,
    )

    /**
     * The open due on a credit card: the latest statement or due reminder whose due date is on or after today,
     * less payments since that statement. Null when nothing stated is still open or it has been paid in full.
     */
    fun openDue(events: List<Event>, instrumentId: InstrumentId, today: LocalDate): Due? {
        data class C(val due: LocalDate, val total: Paise?, val min: Paise?, val since: LocalDate, val at: java.time.Instant)
        val candidates = events.mapNotNull { e ->
            if (e.instrumentId != instrumentId || e.occurredAt.indiaDate().isAfter(today)) return@mapNotNull null
            when (e) {
                is StatementGenerated -> e.dueDate?.let { C(it, e.totalDue, e.minimumDue, statementDate(e), e.occurredAt) }
                is DueReminder -> e.dueDate?.let {
                    val st = lastStatement(events, instrumentId, today)
                    C(it, e.totalDue ?: st?.totalDue, e.minimumDue ?: st?.minimumDue, st?.let(::statementDate) ?: e.occurredAt.indiaDate(), e.occurredAt)
                }
                else -> null
            }
        }.filter { !it.due.isBefore(today) }
        val c = candidates.maxWithOrNull(compareBy({ it.due }, { it.at })) ?: return null
        val paid = paymentsAfter(events, instrumentId, c.since, today)
        val remaining = c.total?.let { if (it.value > paid.value) it - paid else Paise.ZERO }
        if (remaining != null && remaining.value == 0L) return null
        return Due(c.due, remaining, c.min, stated = true)
    }

    data class CycleView(
        val window: DateWindow,
        /** Gross spend in the current cycle. */
        val spend: Paise,
        /** Net spend plus fees in the cycle: what will appear on the next statement as new charges. */
        val unbilled: Paise,
        /** Unbilled plus what is still unpaid from the last statement. */
        val predictedStatement: Paise,
        val predictedStatementDate: LocalDate,
        /** False when no earlier statement was seen, so carry-over is unknown and assumed zero. */
        val carryOverKnown: Boolean,
    )

    /** Current-cycle figures for a credit card with a known statement day. */
    fun cycle(events: List<Event>, instrumentId: InstrumentId, statementDay: Int, today: LocalDate): CycleView {
        val w = statementCycle(today, statementDay)
        val t = totals(events, instrumentId, w, today)
        val unbilled = t.net + t.fees
        val last = lastStatement(events, instrumentId, today)
        val carry = last?.totalDue?.let { due ->
            val paid = paymentsAfter(events, instrumentId, statementDate(last), today)
            if (due.value > paid.value) due - paid else Paise.ZERO
        }
        return CycleView(
            window = w,
            spend = t.gross,
            unbilled = unbilled,
            predictedStatement = unbilled + (carry ?: Paise.ZERO),
            predictedStatementDate = w.end,
            carryOverKnown = carry != null,
        )
    }
}
