package dev.thecodepapaya.cardmaxxing.core.domain

import dev.thecodepapaya.cardmaxxing.core.model.BalanceUpdate
import dev.thecodepapaya.cardmaxxing.core.model.DueReminder
import dev.thecodepapaya.cardmaxxing.core.model.Event
import dev.thecodepapaya.cardmaxxing.core.model.EventId
import dev.thecodepapaya.cardmaxxing.core.model.EventSource
import dev.thecodepapaya.cardmaxxing.core.model.FeeCharged
import dev.thecodepapaya.cardmaxxing.core.model.ForeignAmount
import dev.thecodepapaya.cardmaxxing.core.model.Instrument
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentKind
import dev.thecodepapaya.cardmaxxing.core.model.MoneyEvent
import dev.thecodepapaya.cardmaxxing.core.model.Paise
import dev.thecodepapaya.cardmaxxing.core.model.PaymentReceived
import dev.thecodepapaya.cardmaxxing.core.model.Rail
import dev.thecodepapaya.cardmaxxing.core.model.Refund
import dev.thecodepapaya.cardmaxxing.core.model.Spend
import dev.thecodepapaya.cardmaxxing.core.model.StatementGenerated
import dev.thecodepapaya.cardmaxxing.core.ports.DedupResult
import dev.thecodepapaya.cardmaxxing.core.ports.EventOrigin
import java.time.Duration
import java.time.Instant

/**
 * Joins what one sender said twice (P96, phone-data-model.md 8.2). A step of [CountedEvents].
 *
 * - **One message delivered twice.** Operators sometimes deliver a message again within seconds, also under another prefix
 *   (`JD-NWBKIN`, `VD-NWBKIN`). Two events of one sender are one when their messages arrived at most [DELIVERY] apart, have the
 *   same text and everything read from them is the same: card, type, amount, shop, reference, balance and time. The first one is
 *   kept. The text counts because not all of it is read: two transfers within seconds may differ only in a balance in dollars.
 * - **A transfer confirmed.** A [Spend] whose message says that the user's transfer reached somebody
 *   ([Spend.confirmsDebit]) is the debit the same sender told of before, on the same account, of the same amount, at most
 *   [CONFIRMED_WITHIN] earlier (or [CROSSED] later). Their references may differ: banks print their own number in one and the
 *   network's in the other. Both are transfers: no cash withdrawal, no card or UPI payment, and the debit has no shop of a known category. Each joins at
 *   most one other, the earliest first, so two equal transfers stay two, and a confirmation with no debit before it is itself the payment.
 * - **An order confirmed.** The same on a wallet: a [Spend] that a confirmed order tells of ([Spend.confirmsDebit]) is the payment
 *   of the same amount from the same wallet, at most [CROSSED] before or after it, whichever of the wallet's headers sent the two.
 *
 * Pure; the result does not depend on the order of the input, except that `kept` preserves it.
 */
object RepeatedReports {
    private class Told<E : Event>(val event: E, val sender: String, val arrived: Instant)

    fun join(events: List<Event>, instruments: List<Instrument>, originOf: (EventId) -> EventOrigin?): DedupResult {
        val told = events.mapNotNull { e -> originOf(e.id)?.let { Told(e, it.senderKey, it.receivedAt) } }
            .sortedWith(compareBy({ it.arrived }, { it.event.id.value }))
        val duplicateOf = LinkedHashMap<EventId, EventId>()
        for (same in told.groupBy { Triple(it.sender, (it.event.source as? EventSource.Sms)?.textHash, said(it.event)) }.values) {
            val kept = ArrayList<Told<Event>>()
            for (t in same) {
                val first = kept.firstOrNull { Duration.between(it.arrived, t.arrived) <= DELIVERY && sameMoment(it, t) }
                if (first == null) kept += t else duplicateOf[t.event.id] = first.event.id
            }
        }
        val accounts = instruments.filter { it.kind == InstrumentKind.BANK_ACCOUNT }.mapTo(HashSet()) { it.id }
        val wallets = instruments.filter { it.isWallet }.mapTo(HashSet()) { it.id }
        val spends = told.mapNotNull { t ->
            (t.event as? Spend)?.takeIf { it.id !in duplicateOf && (it.instrumentId in accounts || it.instrumentId in wallets) }
                ?.let { Told(it, if (it.instrumentId in wallets) "" else t.sender, t.arrived) }
        }
        for (same in spends.groupBy { Triple(it.sender, it.event.instrumentId, it.event.foreign?.figure ?: it.event.amount) }.values) {
            val (confirmations, others) = same.partition { it.event.confirmsDebit }
            val onWallet = same.first().event.instrumentId in wallets
            val within = if (onWallet) CROSSED else CONFIRMED_WITHIN
            val open = others.filterTo(ArrayList()) { it.event.rail in TRANSFER_RAILS && (onWallet || it.event.category == null) }
            // One that prints the debit's own reference takes it before the others choose.
            for (byReference in listOf(true, false)) for (c in confirmations) {
                if (c.event.id in duplicateOf || c.event.rail !in TRANSFER_RAILS) continue
                val debit = open.firstOrNull {
                    Duration.between(it.arrived, c.arrived) in CROSSED.negated()..within &&
                        (!byReference || (it.event.reference != null && it.event.reference.equals(c.event.reference, ignoreCase = true)))
                } ?: continue
                open -= debit
                duplicateOf[c.event.id] = debit.event.id
            }
        }
        if (duplicateOf.isEmpty()) return DedupResult(events, emptyMap(), emptyList())
        val (removed, kept) = events.partition { it.id in duplicateOf }
        val readings = removed.mapNotNull { e ->
            e.reading?.let { BalanceUpdate(EventId("${e.id.value}#balance"), e.instrumentId, e.occurredAt, e.source, it) }
        }
        return DedupResult(kept, duplicateOf, readings)
    }

    /**
     * Everything [e] says but its time, which is the arrival when the message prints none. The rupees of a foreign amount are left
     * out, because the user may have typed them for one of the two.
     */
    private fun said(e: Event): Event = when (e) {
        is Spend -> e.copy(id = NONE, occurredAt = Instant.EPOCH, source = EventSource.Manual, amount = told(e), foreign = figure(e))
        is Refund -> e.copy(id = NONE, occurredAt = Instant.EPOCH, source = EventSource.Manual, amount = told(e), foreign = figure(e), originalEventId = null)
        is PaymentReceived -> e.copy(id = NONE, occurredAt = Instant.EPOCH, source = EventSource.Manual, amount = told(e), foreign = figure(e))
        is FeeCharged -> e.copy(id = NONE, occurredAt = Instant.EPOCH, source = EventSource.Manual, amount = told(e), foreign = figure(e))
        is StatementGenerated -> e.copy(id = NONE, occurredAt = Instant.EPOCH, source = EventSource.Manual)
        is DueReminder -> e.copy(id = NONE, occurredAt = Instant.EPOCH, source = EventSource.Manual)
        // Saying these twice changes nothing.
        else -> e
    }

    private fun told(e: MoneyEvent): Paise = if (e.foreign == null) e.amount else Paise(0)

    private fun figure(e: MoneyEvent): ForeignAmount? = e.foreign?.copy(rupees = null, estimate = null)

    /** The same printed time, or none printed: then each stands at its own arrival. */
    private fun sameMoment(a: Told<Event>, b: Told<Event>): Boolean =
        a.event.occurredAt == b.event.occurredAt || (a.event.occurredAt == a.arrived && b.event.occurredAt == b.arrived)

    private val NONE = EventId("")
    private val TRANSFER_RAILS = setOf(Rail.BANK_TRANSFER, Rail.OTHER)

    /** Two deliveries of one message; exactly this long still counts. Nobody pays twice by hand as fast. */
    val DELIVERY: Duration = Duration.ofSeconds(10)

    /** A NEFT sent in the evening reaches the other bank the next morning; exactly this long still counts. */
    val CONFIRMED_WITHIN: Duration = Duration.ofDays(1)

    /** The two messages can cross. */
    val CROSSED: Duration = Duration.ofMinutes(10)
}
