package dev.thecodepapaya.cardmaxxing.core.domain

import dev.thecodepapaya.cardmaxxing.core.model.Event
import dev.thecodepapaya.cardmaxxing.core.model.EventId
import dev.thecodepapaya.cardmaxxing.core.model.Instrument
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentId
import dev.thecodepapaya.cardmaxxing.core.model.IssuerKeys
import dev.thecodepapaya.cardmaxxing.core.ports.CrossSenderDeduplicator
import dev.thecodepapaya.cardmaxxing.core.ports.DedupResult
import dev.thecodepapaya.cardmaxxing.core.ports.EventOrigin
import dev.thecodepapaya.cardmaxxing.core.ports.UpiDeduplicator
import java.time.Instant

/** One sender whose messages gave a card events. [counts] is false when none of them is in any total, balance or bill. */
data class CardReporter(val senderKey: String, val listed: Boolean, val counts: Boolean, val messages: Int)

/**
 * Whose word counts for a card (phone-data-model.md 8.7, "Own reports", P41). Any business can send a message that names
 * the user's card: a shop, a telecom, an insurer, a bill-payment app. Only the card's bank knows what moved on it. So per
 * instrument the events of these senders count, and nobody else's:
 *
 * 1. when a sender the catalog lists has reported on it: the listed senders, only they, whatever the others say;
 * 2. else the senders the card names ([Instrument.countedSenders], what the user chose on Card detail); with none named,
 *    the sender the card was found from (its `sender:<KEY>` issuer key);
 * 3. else, on a card added by hand, the sender of the earliest message about it.
 *
 * How many messages a sender sent, what they state and what arrives later change nothing, except that a listed sender's
 * first message decides for good. Every kind of event follows this, bills included. Events entered by hand and events
 * whose message is unknown always count. Nothing is deleted. Pure; the result does not depend on the order of the events.
 */
object OwnReports {
    private class Sender(val key: String) {
        var listed = false
        val arrivals = HashSet<Instant>()
        val first: Instant get() = arrivals.min()
    }

    /** Every sender with an event on each instrument: those that count first, then by first message. */
    fun reporters(
        events: List<Event>,
        instruments: List<Instrument>,
        originOf: (EventId) -> EventOrigin?,
    ): Map<InstrumentId, List<CardReporter>> {
        val senders = HashMap<InstrumentId, HashMap<String, Sender>>()
        for (e in events) {
            val origin = originOf(e.id) ?: continue
            val sender = senders.getOrPut(e.instrumentId) { HashMap() }.getOrPut(origin.senderKey) { Sender(origin.senderKey) }
            sender.listed = sender.listed || origin.listed
            sender.arrivals += origin.receivedAt
        }
        val cards = instruments.associateBy { it.id }
        return senders.mapValues { (id, all) ->
            val inOrder = all.values.sortedWith(compareBy({ it.first }, { it.key }))
            val counted = counted(cards[id], inOrder)
            inOrder.map { CardReporter(it.key, it.listed, it.key in counted, it.arrivals.size) }.sortedByDescending { it.counts }
        }
    }

    private fun counted(card: Instrument?, inOrder: List<Sender>): Set<String> {
        val listed = inOrder.filter { it.listed }.mapTo(HashSet()) { it.key }
        if (listed.isNotEmpty()) return listed
        val own = card?.countedSenders.orEmpty().ifEmpty { listOfNotNull(card?.issuerId?.let(IssuerKeys::senderOf)) }
        return inOrder.map { it.key }.filterTo(HashSet()) { it in own }.ifEmpty { setOf(inOrder.first().key) }
    }

    /** The ids of the events in [events] that do not count. */
    fun notCounted(events: List<Event>, instruments: List<Instrument>, originOf: (EventId) -> EventOrigin?): Set<EventId> {
        val left = reporters(events, instruments, originOf).mapValues { (_, all) -> all.filterNot { it.counts }.mapTo(HashSet()) { it.senderKey } }
        return events.filter { e -> originOf(e.id)?.senderKey.let { it != null && it in left.getValue(e.instrumentId) } }.mapTo(HashSet()) { it.id }
    }

    /** True when [senderKey] has reported on cards and counts on none of them: a third party, as far as the phone can tell. */
    fun countsNowhere(senderKey: String, events: List<Event>, instruments: List<Instrument>, originOf: (EventId) -> EventOrigin?): Boolean {
        val own = reporters(events, instruments, originOf).values.flatten().filter { it.senderKey == senderKey }
        return own.isNotEmpty() && own.none { it.counts }
    }
}

/**
 * The events that count, from all of them, in one place for what is stored (DerivedViewsRefresher) and what is shown
 * (RepositoryUiSource): [OwnReports] first, so a message that is nobody's report can never stand in for the bank's own;
 * then one UPI payment reported twice (D35); then one payment reported by two senders (P34).
 */
class CountedEvents(private val upi: UpiDeduplicator, private val crossSender: CrossSenderDeduplicator? = null) {
    /**
     * [DedupResult.duplicateOf] names, for an event removed as a duplicate, the event that is still counted. An event
     * [OwnReports] leaves out is in neither [DedupResult.kept] nor there.
     */
    fun of(events: List<Event>, instruments: List<Instrument>, originOf: (EventId) -> EventOrigin?): DedupResult {
        val notCounted = OwnReports.notCounted(events, instruments, originOf)
        val own = if (notCounted.isEmpty()) events else events.filter { it.id !in notCounted }
        val once = upi.dedupe(own, instruments)
        val cross = crossSender?.dedupe(once.kept, originOf) ?: return once
        return DedupResult(
            kept = cross.kept,
            // A removed event points at the event that is still counted, also when that one was kept by the first step only.
            duplicateOf = once.duplicateOf.mapValues { (_, kept) -> cross.duplicateOf[kept] ?: kept } + cross.duplicateOf,
            readingsFromRemoved = once.readingsFromRemoved + cross.readingsFromRemoved,
        )
    }
}
