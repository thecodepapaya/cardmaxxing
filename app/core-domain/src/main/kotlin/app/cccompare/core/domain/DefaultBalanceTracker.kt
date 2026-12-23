package app.cccompare.core.domain

import app.cccompare.core.model.BalanceAnchor
import app.cccompare.core.model.BalanceBasis
import app.cccompare.core.model.BalanceEstimate
import app.cccompare.core.model.BalanceKind
import app.cccompare.core.model.Event
import app.cccompare.core.model.FeeCharged
import app.cccompare.core.model.Instrument
import app.cccompare.core.model.InstrumentId
import app.cccompare.core.model.Paise
import app.cccompare.core.model.PaymentReceived
import app.cccompare.core.model.Refund
import app.cccompare.core.model.Spend
import app.cccompare.core.ports.BalanceTracker

/**
 * D46, D47, phone-data-model 8.2. The anchor is the latest reading of a kind on the instrument, by (occurredAt, id);
 * the estimate is the anchor plus the deltas of later events on that instrument. A reading that disagrees with the
 * running total simply becomes the new anchor: nothing is reported, by design. No floor at zero.
 *
 * Credit cards normally carry AVAILABLE_CREDIT_LIMIT and OUTSTANDING readings, bank accounts and debit cards
 * AVAILABLE_BALANCE; the tracker follows whatever readings the SMS gave.
 *
 * Callers pass deduplicated events plus DedupResult.readingsFromRemoved.
 */
class DefaultBalanceTracker : BalanceTracker {

    override fun estimate(instrumentId: InstrumentId, kind: BalanceKind, events: List<Event>): BalanceEstimate? {
        val onInstrument = events.filter { it.instrumentId == instrumentId }.sortedWith(EVENT_ORDER)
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
        for (i in anchorIndex + 1 until onInstrument.size) {
            val d = delta(onInstrument[i], kind) ?: continue
            amount += d
            applied++
        }
        return BalanceEstimate(
            anchor = anchor,
            amount = Paise(amount),
            basis = if (applied == 0) BalanceBasis.OBSERVED else BalanceBasis.ESTIMATED,
            eventsApplied = applied,
        )
    }

    override fun estimateAll(instruments: List<Instrument>, events: List<Event>): List<BalanceEstimate> {
        val byInstrument = events.groupBy { it.instrumentId }
        val out = ArrayList<BalanceEstimate>()
        for (instrument in instruments) {
            val own = byInstrument[instrument.id] ?: continue
            for (kind in BalanceKind.entries) estimate(instrument.id, kind, own)?.let(out::add)
        }
        return out
    }

    /** Signed effect of an event on a balance of [kind] (phone-data-model 8.2 table), or null when it has none. */
    private fun delta(e: Event, kind: BalanceKind): Long? {
        val outflow: Long = when (e) {
            is Spend -> e.amount.value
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
