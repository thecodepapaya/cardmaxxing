package dev.thecodepapaya.cardmaxxing.core.domain

import dev.thecodepapaya.cardmaxxing.core.model.BalanceUpdate
import dev.thecodepapaya.cardmaxxing.core.model.Event
import dev.thecodepapaya.cardmaxxing.core.model.EventId
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentId
import dev.thecodepapaya.cardmaxxing.core.model.PaymentReceived
import dev.thecodepapaya.cardmaxxing.core.model.Refund
import dev.thecodepapaya.cardmaxxing.core.model.Spend
import dev.thecodepapaya.cardmaxxing.core.model.awaitsPosting
import dev.thecodepapaya.cardmaxxing.core.model.isEstimated
import dev.thecodepapaya.cardmaxxing.core.model.isUnconverted
import dev.thecodepapaya.cardmaxxing.core.ports.CrossSenderDeduplicator
import dev.thecodepapaya.cardmaxxing.core.ports.DedupResult
import dev.thecodepapaya.cardmaxxing.core.ports.EventOrigin
import java.time.Duration
import java.time.Instant

/**
 * P34, phone-data-model 8 (CrossSenderDeduplicator). Once any business sender can be admitted, a shop or payment app
 * may report a payment the bank also reports. Runs after [DefaultUpiDeduplicator], on what it kept.
 *
 * Spend, Refund and PaymentReceived events that have an origin and share (instrument, event type, amount) are taken
 * in (receivedAt, id) order. Each joins the first group it fits, else starts one. It fits a group when it arrived
 * within [WINDOW] of the group's latest message (the chain), no member has its sender key, it would not be the
 * group's second listed sender, and it does not disagree with a member on a UPI reference both carry. So a group
 * always has distinct senders and at most one listed one: two listed senders are never grouped, and neither are two
 * messages from one sender (two equal purchases minutes apart stay two). Kept per group: the listed sender's event,
 * else the earliest. Balance readings on removed events are re-emitted as BalanceUpdate events with id
 * "<removed id>#balance", as the UPI deduplicator does.
 *
 * An amount in another currency (8.8) is compared first: copies with the same foreign figure are one payment when the bank
 * has not said the rupees of either. Then rupee amounts are, and a payment with none, or with the phone's own estimate, takes no part.
 *
 * The result does not depend on the order of the input, except that `kept` preserves it.
 */
class DefaultCrossSenderDeduplicator : CrossSenderDeduplicator {

    private data class Key(val instrumentId: InstrumentId, val type: String, val amount: Any)

    private class Sourced(val event: Event, val origin: EventOrigin, val upiRef: String?)

    private class Group(first: Sourced, private val foreign: Boolean) {
        val members = mutableListOf(first)
        var latest: Instant = first.origin.receivedAt

        fun fits(s: Sourced): Boolean =
            Duration.between(latest, s.origin.receivedAt) <= WINDOW &&
                members.none { m ->
                    (foreign && !m.event.awaitsPosting && !s.event.awaitsPosting) ||
                    m.origin.senderKey == s.origin.senderKey ||
                        (m.origin.listed && s.origin.listed) ||
                        (m.upiRef != null && s.upiRef != null && m.upiRef != s.upiRef)
                }

        fun add(s: Sourced) {
            members += s
            latest = s.origin.receivedAt
        }
    }

    override fun dedupe(events: List<Event>, originOf: (EventId) -> EventOrigin?): DedupResult {
        if (events.none { it.awaitsPosting }) return pass(events, originOf, foreign = false)
        val first = pass(events, originOf, foreign = true)
        val second = pass(first.kept, originOf, foreign = false)
        return DedupResult(
            kept = second.kept,
            duplicateOf = first.duplicateOf.mapValues { (_, kept) -> second.duplicateOf[kept] ?: kept } + second.duplicateOf,
            readingsFromRemoved = first.readingsFromRemoved + second.readingsFromRemoved,
        )
    }

    private fun pass(events: List<Event>, originOf: (EventId) -> EventOrigin?, foreign: Boolean): DedupResult {
        val buckets = HashMap<Key, MutableList<Sourced>>()
        for (e in events) {
            val (type, amount, ref) = when (e) {
                is Spend -> Triple("spend", e.amount, e.upiRef)
                is Refund -> Triple("refund", e.amount, e.upiRef)
                is PaymentReceived -> Triple("payment", e.amount, null)
                else -> continue
            }
            val money: Any = if (foreign) e.foreign?.figure ?: continue else amount.takeIf { !e.isUnconverted && !e.isEstimated } ?: continue
            val origin = originOf(e.id) ?: continue
            val upiRef = ref?.trim()?.takeIf { it.isNotEmpty() }
            buckets.getOrPut(Key(e.instrumentId, type, money)) { mutableListOf() } += Sourced(e, origin, upiRef)
        }

        val duplicateOf = HashMap<EventId, EventId>()
        for (bucket in buckets.values) {
            if (bucket.size < 2) continue
            val groups = ArrayList<Group>()
            // Sorted, so each group's members are in (receivedAt, id) order and `latest` only moves forward.
            for (s in bucket.sortedWith(ARRIVAL_ORDER)) {
                val group = groups.firstOrNull { it.fits(s) }
                if (group != null) group.add(s) else groups += Group(s, foreign)
            }
            for (g in groups) {
                if (g.members.size < 2) continue
                val keep = g.members.firstOrNull { it.origin.listed } ?: g.members.first()
                for (m in g.members) if (m !== keep) duplicateOf[m.event.id] = keep.event.id
            }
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

    companion object {
        /** Two messages about one payment arrive at most this far apart; exactly this far still counts. */
        val WINDOW: Duration = Duration.ofMinutes(10)

        private val ARRIVAL_ORDER: Comparator<Sourced> = compareBy<Sourced>({ it.origin.receivedAt }, { it.event.id.value })
    }
}
