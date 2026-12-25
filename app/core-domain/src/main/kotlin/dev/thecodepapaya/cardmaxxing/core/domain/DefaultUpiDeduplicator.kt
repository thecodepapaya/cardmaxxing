package dev.thecodepapaya.cardmaxxing.core.domain

import dev.thecodepapaya.cardmaxxing.core.model.BalanceUpdate
import dev.thecodepapaya.cardmaxxing.core.model.Event
import dev.thecodepapaya.cardmaxxing.core.model.EventId
import dev.thecodepapaya.cardmaxxing.core.model.ForeignAmount
import dev.thecodepapaya.cardmaxxing.core.model.Instrument
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentKind
import dev.thecodepapaya.cardmaxxing.core.model.MoneyEvent
import dev.thecodepapaya.cardmaxxing.core.model.Paise
import dev.thecodepapaya.cardmaxxing.core.model.Refund
import dev.thecodepapaya.cardmaxxing.core.model.Spend
import dev.thecodepapaya.cardmaxxing.core.ports.DedupResult
import dev.thecodepapaya.cardmaxxing.core.ports.UpiDeduplicator

/**
 * D35, phone-data-model 8 (UpiDeduplicator). One UPI payment can produce several SMS (the bank, the card issuer, the
 * UPI app). Spend, Refund and PaymentReceived events sharing (upiRef, event type, amount) are one payment. The kept
 * event is the one on a CREDIT_CARD instrument if any (UPI on a RuPay credit card is card spend), else the earliest
 * by (occurredAt, id); a copy on an archived instrument is kept only when no other instrument has one. Balance readings on removed events are re-emitted as BalanceUpdate events with id
 * "<removed id>#balance" so the balance tracker still sees them.
 */
class DefaultUpiDeduplicator : UpiDeduplicator {

    /** [foreign] is set only while the payment has no rupee value: then that is its amount. */
    private data class Key(val upiRef: String, val type: String, val amount: Paise, val foreign: ForeignAmount?)

    override fun dedupe(events: List<Event>, instruments: List<Instrument>): DedupResult {
        val kindById = instruments.associate { it.id to it.kind }
        val hidden = instruments.filter { it.archived }.mapTo(HashSet()) { it.id }
        val groups = LinkedHashMap<Key, MutableList<Event>>()
        for (e in events) {
            val key = keyOf(e) ?: continue
            groups.getOrPut(key) { mutableListOf() }.add(e)
        }

        val duplicateOf = LinkedHashMap<EventId, EventId>()
        for (group in groups.values) {
            if (group.size < 2) continue
            val ordered = group.sortedWith(EVENT_ORDER)
            // A hidden instrument is left out of every total, so a copy the user can see is always kept over it.
            val candidates = ordered.filterNot { it.instrumentId in hidden }.ifEmpty { ordered }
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
        return Key(normalised, type, amount, (e as MoneyEvent).foreign?.takeIf { it.rupees == null })
    }
}
