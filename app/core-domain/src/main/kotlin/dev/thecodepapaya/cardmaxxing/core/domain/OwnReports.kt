package dev.thecodepapaya.cardmaxxing.core.domain

import dev.thecodepapaya.cardmaxxing.core.model.Event
import dev.thecodepapaya.cardmaxxing.core.model.EventId
import dev.thecodepapaya.cardmaxxing.core.model.Instrument
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentId
import dev.thecodepapaya.cardmaxxing.core.model.IssuerKeys
import dev.thecodepapaya.cardmaxxing.core.model.MoneyEvent
import dev.thecodepapaya.cardmaxxing.core.model.estimated
import dev.thecodepapaya.cardmaxxing.core.model.isEstimated
import dev.thecodepapaya.cardmaxxing.core.model.withRupees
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
 * 1. when a sender the catalog lists has reported on it: the listed senders, and a bank's older header without its suffix
 *    (`NWBK`, which wrote before the listed `NWBKIN` did), only they, whatever the others say;
 * 2. else the senders the card names ([Instrument.countedSenders], what the user chose on Card detail); with none named,
 *    the sender the card was found from (its `sender:<KEY>` issuer key);
 * 3. else, on a card added by hand, the sender of the earliest message about it.
 *
 * On a wallet every sender counts: only headers the wallet list gives its provider ever report on one (P95).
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
        // Only its provider's headers, which the wallet list names, ever reach a wallet: each is its own report (P95).
        if (card?.isWallet == true) return inOrder.mapTo(HashSet()) { it.key }
        val listed = inOrder.filter { it.listed }.mapTo(HashSet()) { it.key }
        if (listed.isNotEmpty()) return inOrder.filter { it.listed || isOlderHeader(it, inOrder) }.mapTo(HashSet()) { it.key }
        val own = card?.countedSenders.orEmpty().ifEmpty { listOfNotNull(card?.issuerId?.let(IssuerKeys::senderOf)) }
        return inOrder.map { it.key }.filterTo(HashSet()) { it in own }.ifEmpty { setOf(inOrder.first().key) }
    }

    /**
     * True when [sender] is how a listed one of [all], the senders that report on the same card, begins, and wrote about the card
     * before that one did: many banks wrote as `NWBK` before they wrote as `NWBKIN`. One that begins like a bank and turns up
     * beside it later is somebody else: in the operators' header list such short headers belong to brokers, lenders and shops.
     * Three letters begin too many names to prove anything.
     */
    private fun isOlderHeader(sender: Sender, all: List<Sender>): Boolean =
        sender.key.length >= SHORTEST_HEADER && all.any { it.listed && it.key.startsWith(sender.key) && sender.first < it.first }

    private const val SHORTEST_HEADER = 4

    /** True when [key] is how one of [listed], a bank's headers, begins: it may be the one that bank wrote under before. */
    fun isShorterHeader(key: String, listed: Collection<String>): Boolean =
        key.length >= SHORTEST_HEADER && listed.any { it.length > key.length && it.startsWith(key) }

    /** The ids of the events in [events] that do not count. */
    fun notCounted(events: List<Event>, instruments: List<Instrument>, originOf: (EventId) -> EventOrigin?): Set<EventId> {
        val left = reporters(events, instruments, originOf).mapValues { (_, all) -> all.filterNot { it.counts }.mapTo(HashSet()) { it.senderKey } }
        return events.filter { e -> originOf(e.id)?.senderKey.let { it != null && it in left.getValue(e.instrumentId) } }.mapTo(HashSet()) { it.id }
    }

    /**
     * True when [senderKey] counts on no card: a third party, as far as the phone can tell. A sender with no event counts
     * on none, unless a card is known by it: found from it, or counting it because the user said so. A wallet is no card: a
     * bank whose header also sends for one has shown nothing by it (P95).
     */
    fun countsNowhere(senderKey: String, events: List<Event>, instruments: List<Instrument>, originOf: (EventId) -> EventOrigin?): Boolean {
        val wallets = instruments.filter { it.isWallet }.mapTo(HashSet()) { it.id }
        val own = reporters(events, instruments, originOf).filterKeys { it !in wallets }.values.flatten().filter { it.senderKey == senderKey }
        if (own.isEmpty()) return instruments.none { IssuerKeys.senderOf(it.issuerId) == senderKey || senderKey in it.countedSenders }
        return own.none { it.counts }
    }

    /**
     * The senders the user refused by hiding a card (8.5, "Refused senders"): those that count on no visible card, and
     * whose events are all on hidden cards or one of whose hidden cards was found from it. Derived from what is hidden now,
     * so showing the card again takes the sender back. Hiding a wallet refuses nobody: the wallet list names its senders (P95).
     */
    fun refused(events: List<Event>, instruments: List<Instrument>, originOf: (EventId) -> EventOrigin?): Set<String> {
        val hidden = instruments.filter { it.archived && !it.isWallet }
        if (hidden.isEmpty()) return emptySet()
        val hiddenIds = hidden.mapTo(HashSet()) { it.id }
        val foundFrom = hidden.mapNotNullTo(HashSet()) { card -> card.issuerId?.let(IssuerKeys::senderOf) }
        val onHidden = HashSet<String>()
        val onVisible = HashSet<String>()
        val countsOnVisible = HashSet<String>()
        for ((id, all) in reporters(events, instruments, originOf)) for (r in all) {
            if (id in hiddenIds) onHidden += r.senderKey else onVisible += r.senderKey
            if (id !in hiddenIds && r.counts) countsOnVisible += r.senderKey
        }
        return (onHidden + foundFrom).filterTo(HashSet()) { it !in countsOnVisible && (it !in onVisible || it in foundFrom) }
    }
}

/**
 * The events that count, from all of them, in one place for what is stored (DerivedViewsRefresher) and what is shown
 * (RepositoryUiSource): [OwnReports] first, so a message that is nobody's report can never stand in for the bank's own;
 * then one message delivered twice and a transfer the bank confirms after its debit (P96, [RepeatedReports]); then one UPI payment
 * reported twice (D35); then one payment reported by two senders (P34); then one card payment told
 * as received and again as credited (P92, [CreditedPayments]); then one payment told in another currency first and posted in
 * rupees later (P62, [ForeignSettlement]). What is left is each payment once, so the user's money between their own cards and
 * accounts can be told by one debit and one credit (P94, [OwnTransfers]): the debit stays, as an OwnTransfer, which is no spend.
 * Money put in the user's own wallet is told the same way; from a card it stays that card's spend, marked with the wallet (P95).
 */
class CountedEvents(private val upi: UpiDeduplicator, private val crossSender: CrossSenderDeduplicator? = null) {
    private val foreign = ForeignSettlement()

    /**
     * [DedupResult.duplicateOf] names, for an event removed as a duplicate, the event that is still counted. An event
     * [OwnReports] leaves out is in neither [DedupResult.kept] nor there.
     *
     * [saidSpends] are the payments the user said are spends and no transfers of their own ([OwnTransfers], P98). An answer given
     * on an event that has since become a duplicate holds for the one that is counted.
     */
    fun of(events: List<Event>, instruments: List<Instrument>, saidSpends: Set<EventId> = emptySet(), originOf: (EventId) -> EventOrigin?): DedupResult {
        val notCounted = OwnReports.notCounted(events, instruments, originOf)
        val own = noFeeAtHome(if (notCounted.isEmpty()) events else events.filter { it.id !in notCounted }, instruments)
        val told = RepeatedReports.join(own, instruments, originOf)
        val once = then(told, upi.dedupe(told.kept, instruments))
        // Listed senders are never copies of one another, because they are one bank's. Not so on a card the user moved to
        // another bank (P76): two banks' senders can count there, and a payment both report is one payment.
        val moved = instruments.filter { it.movedFrom.isNotEmpty() }.mapTo(HashSet()) { it.id }
        val onMoved = if (moved.isEmpty()) emptySet() else once.kept.filter { it.instrumentId in moved }.mapTo(HashSet()) { it.id }
        val copies: (EventId) -> EventOrigin? = if (onMoved.isEmpty()) originOf else { id -> originOf(id)?.let { if (id in onMoved) it.copy(listed = false) else it } }
        val cross = crossSender?.dedupe(once.kept, copies)?.let { then(once, it) } ?: once
        val credited = then(cross, CreditedPayments.join(cross.kept, instruments, originOf))
        val settled = then(credited, foreign.settle(credited.kept, originOf))
        val said = saidSpends.mapTo(HashSet()) { settled.duplicateOf[it] ?: it }
        return settled.copy(kept = OwnTransfers.mark(settled.kept, instruments, said, originOf))
    }

    /**
     * What a card or account of another country pays in its own currency is no payment in a foreign one, so its estimate has no
     * fee (8.8, P104). Worked out here each time and not stored: which country it is of can change with its next message.
     */
    private fun noFeeAtHome(events: List<Event>, instruments: List<Instrument>): List<Event> {
        val home = instruments.mapNotNull { i -> i.away?.let { i.id to it.currency } }.toMap()
        if (home.isEmpty()) return events
        return events.map { e ->
            val foreign = (e as? MoneyEvent)?.foreign
            val estimate = foreign?.estimate
            if (estimate == null || foreign.currency != home[e.instrumentId]) return@map e
            val without = e.estimated(estimate.copy(markupBp = 0, markupAssumed = false))
            // Rupees the bank or the user said stay.
            if (e.isEstimated) without else foreign.rupees?.let { without.withRupees(e.amount, it) } ?: e
        }
    }

    private fun then(before: DedupResult, after: DedupResult) = DedupResult(
        kept = after.kept,
        // A removed event points at the event that is still counted, also when that one was kept by the earlier step only.
        duplicateOf = before.duplicateOf.mapValues { (_, kept) -> after.duplicateOf[kept] ?: kept } + after.duplicateOf,
        readingsFromRemoved = before.readingsFromRemoved + after.readingsFromRemoved,
    )
}
