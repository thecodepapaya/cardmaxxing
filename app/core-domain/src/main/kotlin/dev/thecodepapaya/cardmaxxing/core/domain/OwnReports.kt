package dev.thecodepapaya.cardmaxxing.core.domain

import dev.thecodepapaya.cardmaxxing.core.model.BalanceKind
import dev.thecodepapaya.cardmaxxing.core.model.BalanceUpdate
import dev.thecodepapaya.cardmaxxing.core.model.Event
import dev.thecodepapaya.cardmaxxing.core.model.EventId
import dev.thecodepapaya.cardmaxxing.core.model.FeeCharged
import dev.thecodepapaya.cardmaxxing.core.model.Instrument
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentId
import dev.thecodepapaya.cardmaxxing.core.model.PaymentReceived
import dev.thecodepapaya.cardmaxxing.core.model.Refund
import dev.thecodepapaya.cardmaxxing.core.model.Spend
import dev.thecodepapaya.cardmaxxing.core.ports.CrossSenderDeduplicator
import dev.thecodepapaya.cardmaxxing.core.ports.DedupResult
import dev.thecodepapaya.cardmaxxing.core.ports.EventOrigin
import dev.thecodepapaya.cardmaxxing.core.ports.UpiDeduplicator
import java.time.Instant

/**
 * Whose word counts for the money on a card (phone-data-model.md 8.7, "Own reports", P41). Any business can send a
 * message that names the user's card: a shop, a telecom, an insurer, a bill-payment app. Only the card's bank knows
 * what moved on it, and its messages show that: per instrument, spends, refunds, payments received, fees and balances
 * count only from
 *
 * 1. a sender the installed catalog lists, or one that has *proven itself on that card*: a message of its own about it
 *    stated the available balance or the available credit limit, which nobody but the bank knows;
 * 2. where there is neither, the one sender with the most such events on the card (then the earliest message, then
 *    the key), so a bank that never states a balance is still read, and a second sender never adds to it.
 *
 * Bills, due reminders and everything else that moves no money stay, and so do events entered by hand and events whose
 * message is unknown. Nothing is deleted: the events of a sender that proves itself later count from then on, the
 * earlier ones included. Pure; the result does not depend on the order of [events].
 */
object OwnReports {
    private class Sender(val key: String) {
        var trusted = false
        var events = 0
        var first: Instant = Instant.MAX
    }

    /** The ids of the events in [events] that do not count. */
    fun notCounted(events: List<Event>, originOf: (EventId) -> EventOrigin?): Set<EventId> {
        class From(val event: Event, val sender: Sender)

        val senders = HashMap<InstrumentId, HashMap<String, Sender>>()
        val money = ArrayList<From>()
        for (e in events) {
            if (!movesMoney(e)) continue
            val origin = originOf(e.id) ?: continue
            val sender = senders.getOrPut(e.instrumentId) { HashMap() }.getOrPut(origin.senderKey) { Sender(origin.senderKey) }
            sender.trusted = sender.trusted || origin.listed || provesTheCard(e)
            sender.events++
            sender.first = minOf(sender.first, origin.receivedAt)
            money += From(e, sender)
        }
        val counted = HashSet<Sender>()
        for (all in senders.values) {
            val trusted = all.values.filter { it.trusted }
            counted += trusted.ifEmpty { listOf(all.values.minWith(compareBy<Sender>({ -it.events }, { it.first }, { it.key }))) }
        }
        return money.filter { it.sender !in counted }.mapTo(HashSet()) { it.event.id }
    }

    private fun movesMoney(e: Event): Boolean =
        e is Spend || e is Refund || e is PaymentReceived || e is FeeCharged || e is BalanceUpdate

    private fun provesTheCard(e: Event): Boolean =
        e.reading?.kind.let { it == BalanceKind.AVAILABLE_BALANCE || it == BalanceKind.AVAILABLE_CREDIT_LIMIT }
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
        val notCounted = OwnReports.notCounted(events, originOf)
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
