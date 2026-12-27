package dev.thecodepapaya.cardmaxxing.core.domain

import dev.thecodepapaya.cardmaxxing.core.model.BalanceUpdate
import dev.thecodepapaya.cardmaxxing.core.model.Event
import dev.thecodepapaya.cardmaxxing.core.model.EventId
import dev.thecodepapaya.cardmaxxing.core.model.Instrument
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentKind
import dev.thecodepapaya.cardmaxxing.core.model.PaymentReceived
import dev.thecodepapaya.cardmaxxing.core.model.PaymentStep
import dev.thecodepapaya.cardmaxxing.core.ports.DedupResult
import dev.thecodepapaya.cardmaxxing.core.ports.EventOrigin
import java.time.Duration
import java.time.Instant

/**
 * Joins the two messages some banks send about one card payment: "received", then "credited to your card" a day or two later
 * (P92, phone-data-model 8.2). A step of [CountedEvents].
 *
 * A [PaymentStep.CREDITED] payment is a [PaymentStep.RECEIVED] one on the same credit card, of the same rupee amount, whose
 * message arrived before it and at most [WINDOW] earlier. Each joins at most one other, so two equal payments told twice each
 * stay two, and two with the same word are never one. The received one is kept: the money moved then.
 *
 * Pure; the result does not depend on the order of the input, except that `kept` preserves it.
 */
object CreditedPayments {
    private class Told(val payment: PaymentReceived, val arrived: Instant)

    fun join(events: List<Event>, instruments: List<Instrument>, originOf: (EventId) -> EventOrigin?): DedupResult {
        val cards = instruments.filter { it.kind == InstrumentKind.CREDIT_CARD }.mapTo(HashSet()) { it.id }
        val told = events.filterIsInstance<PaymentReceived>()
            .filter { it.step != null && it.foreign == null && it.instrumentId in cards }
            .mapNotNull { e -> originOf(e.id)?.let { Told(e, it.receivedAt) } }
            .sortedWith(compareBy({ it.arrived }, { it.payment.id.value }))
        val duplicateOf = LinkedHashMap<EventId, EventId>()
        for (same in told.groupBy { it.payment.instrumentId to it.payment.amount }.values) {
            val (received, credited) = same.partition { it.payment.step == PaymentStep.RECEIVED }
            val open = received.toMutableList()
            for (c in credited) {
                val first = open.firstOrNull { it.arrived < c.arrived && Duration.between(it.arrived, c.arrived) <= WINDOW } ?: continue
                open -= first
                duplicateOf[c.payment.id] = first.payment.id
            }
        }
        val (removed, kept) = events.partition { it.id in duplicateOf }
        val readings = removed.mapNotNull { e ->
            e.reading?.let { BalanceUpdate(EventId("${e.id.value}#balance"), e.instrumentId, e.occurredAt, e.source, it) }
        }
        return DedupResult(kept, duplicateOf, readings)
    }

    /** Over a weekend and a bank holiday; exactly this long still counts. */
    val WINDOW: Duration = Duration.ofDays(4)
}
