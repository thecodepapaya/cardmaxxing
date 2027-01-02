package dev.thecodepapaya.cardmaxxing.ui.common

import dev.thecodepapaya.cardmaxxing.core.model.DateWindow
import dev.thecodepapaya.cardmaxxing.core.model.Event
import dev.thecodepapaya.cardmaxxing.core.model.FeeCharged
import dev.thecodepapaya.cardmaxxing.core.model.Instrument
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentId
import dev.thecodepapaya.cardmaxxing.core.model.Paise
import dev.thecodepapaya.cardmaxxing.core.model.Rail
import dev.thecodepapaya.cardmaxxing.core.model.Refund
import dev.thecodepapaya.cardmaxxing.core.model.Spend
import dev.thecodepapaya.cardmaxxing.core.model.serialization.indiaDate
import java.time.LocalDate
import java.time.YearMonth

/**
 * Display arithmetic over the event ledger (spend totals by window and rail). Pure and deterministic; never used by
 * the benefits engine (which has its own eligibility rules in catalog-schema.md 4.4). Statement forecasts and dues are
 * not computed here: they come from core-domain's StatementForecaster and DuesCalendar (see [Bills]).
 * Every function takes the date it should treat as today.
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

    /**
     * The events that count towards spending: everything except what happened on a hidden card or account, which the app
     * promises is "not counted in your spending", and on one of another country, whose money stays in its own currency ([Instrument.leftOut], P104). The one place that rule lives, so the totals of Home, Spend and first
     * launch always agree. An event whose card is not in [instruments] is kept: only the user hides one. Money a card put in
     * the user's own wallet ([Spend.loadedTo], P95) is left out too: what the wallet pays counts. The card's own figures
     * ([totals] of one card) keep it, as its bill does.
     */
    fun counted(events: List<Event>, instruments: List<Instrument>): List<Event> {
        val leftOut = instruments.filter { it.leftOut }.mapTo(HashSet()) { it.id }
        return events.filterNot { it.instrumentId in leftOut || it is Spend && it.loadedTo != null }
    }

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
}
