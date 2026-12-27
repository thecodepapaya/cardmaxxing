package dev.thecodepapaya.cardmaxxing.core.domain

import dev.thecodepapaya.cardmaxxing.core.model.Event
import dev.thecodepapaya.cardmaxxing.core.model.EventId
import dev.thecodepapaya.cardmaxxing.core.model.Instrument
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentKind
import dev.thecodepapaya.cardmaxxing.core.model.OwnTransfer
import dev.thecodepapaya.cardmaxxing.core.model.PaymentReceived
import dev.thecodepapaya.cardmaxxing.core.model.Rail
import dev.thecodepapaya.cardmaxxing.core.model.Spend
import dev.thecodepapaya.cardmaxxing.core.ports.EventOrigin
import java.time.Duration
import java.time.Instant

/**
 * Finds money the user moved to a card or account of their own (P94, phone-data-model.md 8.2) and turns the debit from a
 * [Spend] into an [OwnTransfer]. The last step of [CountedEvents].
 *
 * The debit is on a bank account, the credit is a [PaymentReceived] on another account or on a credit card, both shown and
 * both in rupees, of the same amount. They are one movement when
 *
 * - both messages print the same reference; or, for a card only,
 * - the card's message arrived from [EARLY] before to [WINDOW] after the debit's, no two references disagree, and the debit
 *   is neither a cash withdrawal nor a purchase from a shop with a known category.
 *
 * And each is the other's only match, else neither is joined. Time and amount alone never join two accounts: friends send
 * each other equal amounts, and nothing in the messages tells that from a transfer of one's own. On a card only a message
 * that speaks of a payment counts ([PaymentReceived.step]), because shops' refunds and cashback are told as credits too.
 *
 * Pure; the result does not depend on the order of the input, which it preserves.
 */
object OwnTransfers {
    private class Side<E : Event>(val event: E, val reference: String?, val arrived: Instant)

    fun mark(events: List<Event>, instruments: List<Instrument>, originOf: (EventId) -> EventOrigin?): List<Event> {
        val kinds = instruments.filterNot { it.archived }.associate { it.id to it.kind }
        fun <E : Event> side(event: E, reference: String?): Side<E>? =
            originOf(event.id)?.let { Side(event, reference?.trim()?.uppercase()?.ifEmpty { null }, it.receivedAt) }

        val debits = events.filterIsInstance<Spend>()
            .filter { it.foreign == null && kinds[it.instrumentId] == InstrumentKind.BANK_ACCOUNT }
            .mapNotNull { side(it, it.reference) }
        val credits = events.filterIsInstance<PaymentReceived>()
            .filter { it.foreign == null && (kinds[it.instrumentId] == InstrumentKind.BANK_ACCOUNT || kinds[it.instrumentId] == InstrumentKind.CREDIT_CARD && it.step != null) }
            .mapNotNull { side(it, it.reference) }
            .groupBy { it.event.amount }

        val transfers = HashMap<EventId, OwnTransfer>()
        val joined = HashSet<EventId>()
        fun join(fits: (Side<Spend>, Side<PaymentReceived>) -> Boolean) {
            val pairs = debits.filter { it.event.id !in transfers }.flatMap { d ->
                credits[d.event.amount].orEmpty()
                    .filter { it.event.id !in joined && it.event.instrumentId != d.event.instrumentId && fits(d, it) }
                    .map { d.event to it.event }
            }
            val ofDebit = pairs.groupingBy { it.first.id }.eachCount()
            val ofCredit = pairs.groupingBy { it.second.id }.eachCount()
            for ((debit, credit) in pairs) if (ofDebit[debit.id] == 1 && ofCredit[credit.id] == 1) {
                transfers[debit.id] = OwnTransfer(
                    debit.id, debit.instrumentId, debit.occurredAt, debit.source, debit.amount, debit.rail, debit.balanceAfter, to = credit.instrumentId,
                )
                joined += credit.id
            }
        }
        join { debit, credit -> debit.reference != null && debit.reference == credit.reference }
        join { debit, credit ->
            kinds[credit.event.instrumentId] == InstrumentKind.CREDIT_CARD &&
                (debit.reference == null || credit.reference == null) &&
                debit.event.rail != Rail.ATM && debit.event.category == null &&
                Duration.between(debit.arrived, credit.arrived) in EARLY.negated()..WINDOW
        }
        return if (transfers.isEmpty()) events else events.map { transfers[it.id] ?: it }
    }

    /** How long after the debit the card's bank may say that it has the money; exactly this long still counts. */
    val WINDOW: Duration = Duration.ofDays(1)

    /** Money is not received before it is sent, but the two banks' messages can cross. */
    val EARLY: Duration = Duration.ofMinutes(10)
}
