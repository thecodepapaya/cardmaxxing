package dev.thecodepapaya.cardmaxxing.core.domain

import dev.thecodepapaya.cardmaxxing.core.model.BalanceUpdate
import dev.thecodepapaya.cardmaxxing.core.model.Event
import dev.thecodepapaya.cardmaxxing.core.model.EventId
import dev.thecodepapaya.cardmaxxing.core.model.Instrument
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentKind
import dev.thecodepapaya.cardmaxxing.core.model.MoneyEvent
import dev.thecodepapaya.cardmaxxing.core.model.Refund
import dev.thecodepapaya.cardmaxxing.core.model.Spend
import dev.thecodepapaya.cardmaxxing.core.model.awaitsPosting
import dev.thecodepapaya.cardmaxxing.core.ports.DedupResult
import dev.thecodepapaya.cardmaxxing.core.ports.UpiDeduplicator

/**
 * D35, phone-data-model 8 (UpiDeduplicator). One UPI payment can produce several SMS (the bank, the card issuer, the
 * UPI app). Spend, Refund and PaymentReceived events sharing (upiRef, event type, amount) are one payment. The kept
 * event is the one on a CREDIT_CARD instrument if any (UPI on a RuPay credit card is card spend), else the earliest
 * by [EVENT_ORDER]; a copy on an instrument that is in no rupee total ([Instrument.leftOut]) is kept only when no other instrument has one. Balance readings on removed events are re-emitted as BalanceUpdate events with id
 * "<removed id>#balance" so the balance tracker still sees them.
 */
class DefaultUpiDeduplicator : UpiDeduplicator {

    /** [money] is the rupee amount, or the foreign figure while the bank has not said the rupees. */
    private data class Key(val upiRef: String, val type: String, val money: Any)

    override fun dedupe(events: List<Event>, instruments: List<Instrument>): DedupResult {
        val kindById = instruments.associate { it.id to it.kind }
        val leftOut = instruments.filter { it.leftOut }.mapTo(HashSet()) { it.id }
        val groups = LinkedHashMap<Key, MutableList<Event>>()
        for (e in events) {
            val key = keyOf(e) ?: continue
            groups.getOrPut(key) { mutableListOf() }.add(e)
        }

        val duplicateOf = LinkedHashMap<EventId, EventId>()
        for (group in groups.values) {
            if (group.size < 2) continue
            val ordered = group.sortedWith(EVENT_ORDER)
            // A copy that is in the totals is always kept over one on an instrument that is left out of them.
            val candidates = ordered.filterNot { it.instrumentId in leftOut }.ifEmpty { ordered }
            val keep = candidates.firstOrNull { kindById[it.instrumentId] == InstrumentKind.CREDIT_CARD } ?: candidates.first()
            for (e in ordered) if (e !== keep) duplicateOf[e.id] = keep.id
        }

        val kept = ArrayList<Event>(events.size)
        val readings = ArrayList<Event>()
        for (e in events) {
            if (e.id !in duplicateOf) {
                kept += e
                continue
            }
            e.reading?.let { r ->
                readings += BalanceUpdate(
                    id = EventId("${e.id.value}#balance"),
                    instrumentId = e.instrumentId,
                    occurredAt = e.occurredAt,
                    source = e.source,
                    reading = r,
                )
            }
        }
        return DedupResult(kept = kept, duplicateOf = duplicateOf, readingsFromRemoved = readings)
    }

    /**
     * PaymentReceived has no upiRef property in the model (phone-data-model section 4), so only Spend and Refund can be
     * grouped even though the port's KDoc names PaymentReceived too.
     */
    private fun keyOf(e: Event): Key? {
        val (ref, type, amount) = when (e) {
            is Spend -> Triple(e.upiRef, "spend", e.amount)
            is Refund -> Triple(e.upiRef, "refund", e.amount)
            else -> return null
        }
        val normalised = ref?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return Key(normalised, type, if (e.awaitsPosting) (e as MoneyEvent).foreign!!.figure else amount)
    }
}
