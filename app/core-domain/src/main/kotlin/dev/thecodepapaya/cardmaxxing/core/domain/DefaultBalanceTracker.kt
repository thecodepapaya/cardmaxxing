package dev.thecodepapaya.cardmaxxing.core.domain

import dev.thecodepapaya.cardmaxxing.core.model.BalanceAnchor
import dev.thecodepapaya.cardmaxxing.core.model.BalanceBasis
import dev.thecodepapaya.cardmaxxing.core.model.BalanceEstimate
import dev.thecodepapaya.cardmaxxing.core.model.BalanceKind
import dev.thecodepapaya.cardmaxxing.core.model.Event
import dev.thecodepapaya.cardmaxxing.core.model.FeeCharged
import dev.thecodepapaya.cardmaxxing.core.model.Instrument
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentId
import dev.thecodepapaya.cardmaxxing.core.model.OwnTransfer
import dev.thecodepapaya.cardmaxxing.core.model.Paise
import dev.thecodepapaya.cardmaxxing.core.model.PaymentReceived
import dev.thecodepapaya.cardmaxxing.core.model.Refund
import dev.thecodepapaya.cardmaxxing.core.model.Spend
import dev.thecodepapaya.cardmaxxing.core.ports.BalanceTracker
import java.time.LocalDate

/**
 * D46, D47, phone-data-model 8.2. The anchor is the latest reading of a kind on the instrument, by [BalanceOrder];
 * the estimate is the anchor plus the deltas of later events on that instrument. A reading that disagrees with the
 * running total simply becomes the new anchor: nothing is reported, by design. No floor at zero.
 *
 * Money that runs out (a wallet's promotional credit with [PaymentReceived.expiresOn], P95) is spent before other money, the
 * credit that ends soonest first, and what is left of a credit goes when its last day is over. A reading says how much there
 * is, not of which credit: when it is less than what is left of them, the soonest are taken as spent.
 *
 * Credit cards normally carry AVAILABLE_CREDIT_LIMIT and OUTSTANDING readings, bank accounts and debit cards
 * AVAILABLE_BALANCE; the tracker follows whatever readings the SMS gave.
 *
 * Callers pass deduplicated events plus DedupResult.readingsFromRemoved.
 */
class DefaultBalanceTracker : BalanceTracker {

    /** What is left of one credit that ends on [lastDay]. */
    private class Ending(val lastDay: LocalDate, var left: Long)

    override fun estimate(instrumentId: InstrumentId, kind: BalanceKind, events: List<Event>, today: LocalDate?): BalanceEstimate? {
        val onInstrument = BalanceOrder.of(events.filter { it.instrumentId == instrumentId }, kind)
        val anchorIndex = onInstrument.indexOfLast { it.reading?.kind == kind }
        if (anchorIndex < 0) return null
        val anchorEvent = onInstrument[anchorIndex]
        val reading = anchorEvent.reading!!
        val anchor = BalanceAnchor(
            instrumentId = instrumentId,
            kind = kind,
            amount = reading.amount,
            observedAt = anchorEvent.occurredAt,
            sourceEventId = anchorEvent.id,
        )
        var amount = reading.amount.value
        var applied = 0
        val ending = ArrayList<Ending>()
        fun spend(sum: Long) {
            var open = maxOf(sum, 0L)
            for (credit in ending.sortedBy { it.lastDay }) {
                val taken = minOf(open, credit.left)
                credit.left -= taken
                open -= taken
            }
            ending.removeAll { it.left == 0L }
        }
        /** Credits whose last day is before [day] are gone; before the anchor its reading has told already. */
        fun runOut(day: LocalDate, afterAnchor: Boolean) {
            val (over, open) = ending.partition { it.lastDay < day }
            if (over.isEmpty()) return
            ending.retainAll(open)
            if (afterAnchor) {
                amount -= over.sumOf { it.left }
                applied += over.size
            }
        }
        for ((i, e) in onInstrument.withIndex()) {
            if (i <= anchorIndex && kind != BalanceKind.AVAILABLE_BALANCE) continue
            runOut(e.date, afterAnchor = i > anchorIndex)
            val d = delta(e, kind)
            if (kind == BalanceKind.AVAILABLE_BALANCE) {
                val lastDay = (e as? PaymentReceived)?.expiresOn
                // A last day before the credit itself was misread.
                if (d != null && d > 0 && lastDay != null && lastDay >= e.date) ending += Ending(lastDay, d)
                if (d != null && d < 0) spend(-d)
                e.reading?.takeIf { it.kind == kind }?.let { told -> spend(ending.sumOf { it.left } - told.amount.value) }
            }
            if (i > anchorIndex && d != null) {
                amount += d
                applied++
            }
        }
        if (today != null) runOut(today, afterAnchor = true)
        return BalanceEstimate(
            anchor = anchor,
            amount = Paise(amount),
            basis = if (applied == 0) BalanceBasis.OBSERVED else BalanceBasis.ESTIMATED,
            eventsApplied = applied,
        )
    }

    override fun estimateAll(instruments: List<Instrument>, events: List<Event>, today: LocalDate?): List<BalanceEstimate> {
        val byInstrument = events.groupBy { it.instrumentId }
        val out = ArrayList<BalanceEstimate>()
        for (instrument in instruments) {
            val own = byInstrument[instrument.id] ?: continue
            for (kind in BalanceKind.entries) estimate(instrument.id, kind, own, today)?.let(out::add)
        }
        return out
    }

    internal companion object {
        /** Signed effect of an event on a balance of [kind] (phone-data-model 8.2 table), or null when it has none. */
        internal fun delta(e: Event, kind: BalanceKind): Long? {
            val outflow: Long = when (e) {
                is Spend -> e.amount.value
                is OwnTransfer -> e.amount.value
                is FeeCharged -> e.amount.value
                is Refund -> -e.amount.value
                is PaymentReceived -> -e.amount.value
                else -> return null
            }
            return when (kind) {
                BalanceKind.AVAILABLE_BALANCE, BalanceKind.AVAILABLE_CREDIT_LIMIT -> -outflow
                BalanceKind.OUTSTANDING -> outflow
            }
        }
    }
}
