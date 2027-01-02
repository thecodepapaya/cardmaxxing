package dev.thecodepapaya.cardmaxxing.core.domain

import dev.thecodepapaya.cardmaxxing.core.model.BalanceReading
import dev.thecodepapaya.cardmaxxing.core.model.BalanceUpdate
import dev.thecodepapaya.cardmaxxing.core.model.Event
import dev.thecodepapaya.cardmaxxing.core.model.EventId
import dev.thecodepapaya.cardmaxxing.core.model.EventSource
import dev.thecodepapaya.cardmaxxing.core.model.FeeCharged
import dev.thecodepapaya.cardmaxxing.core.model.FeeKind
import dev.thecodepapaya.cardmaxxing.core.model.ForeignAmount
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentId
import dev.thecodepapaya.cardmaxxing.core.model.MoneyEvent
import dev.thecodepapaya.cardmaxxing.core.model.PaymentReceived
import dev.thecodepapaya.cardmaxxing.core.model.Rail
import dev.thecodepapaya.cardmaxxing.core.model.Refund
import dev.thecodepapaya.cardmaxxing.core.model.RupeeEstimate
import dev.thecodepapaya.cardmaxxing.core.model.RupeeSource
import dev.thecodepapaya.cardmaxxing.core.model.Spend
import dev.thecodepapaya.cardmaxxing.core.model.awaitsPosting
import dev.thecodepapaya.cardmaxxing.core.model.estimated
import dev.thecodepapaya.cardmaxxing.core.model.isEstimated
import dev.thecodepapaya.cardmaxxing.core.model.serialization.INDIA
import dev.thecodepapaya.cardmaxxing.core.ports.DedupResult
import dev.thecodepapaya.cardmaxxing.core.ports.EventOrigin
import java.math.BigDecimal
import java.time.Duration
import java.time.Instant
import java.time.LocalDate

/**
 * Joins a payment told in another currency only with the bank's later message that posts it in rupees
 * (phone-data-model.md 8.8), so it is counted once and in rupees. A step of [CountedEvents].
 *
 * An alert is a spend, refund or payment received whose rupees the bank has not said: the phone estimated them, the user
 * typed them, or there are none. Its posting is on the same instrument, of the same type, arrived after it and within
 * [WINDOW], and
 *
 * - states the same foreign figure in rupees and does not name another merchant (a match on the date is preferred, then
 *   the earliest); or
 * - is in rupees only, names the same merchant by the same rail, and two of three things speak for it: its message calls it
 *   international, it is of the same India date, its rupees fit the alert's (from [LEAST] to [MOST] percent of them). Rupees
 *   that do not fit rule it out. And the two are each other's only match, or the alerts are of one foreign figure and at
 *   least as many as the postings, so that it does not matter which is whose ([pair]): a rupee payment that could be
 *   another purchase at that shop is left alone.
 *
 * What is still open is looked at once more up to [LATE_WINDOW], more strictly: a posting must name the same merchant and
 * either state the same foreign figure or, in rupees only, fit the value the alert has.
 *
 * The posting is kept, with the alert's foreign figure, time and balance reading: the payment happened when the alert
 * says, so a balance the bank gave in between already includes it. The posting's own reading is re-emitted at its own
 * time as "<posting id>#balance". An alert with no posting keeps the value it has.
 *
 * A foreign currency fee the bank reports in a message of its own is then taken out of the estimate it belongs to,
 * with its GST ([feesApart]), so it is not counted twice.
 *
 * Pure; the result does not depend on the order of the input.
 */
class ForeignSettlement {
    private class Told(val event: MoneyEvent, val arrived: Instant) {
        val foreign: ForeignAmount? = event.foreign
        val merchant: String? = event.merchantKey
        val date: LocalDate = event.occurredAt.atZone(INDIA).toLocalDate()
        val international = (event as? Spend)?.international ?: (event as? Refund)?.international ?: false
        val isAlert = event.awaitsPosting
    }

    private data class Place(val instrument: InstrumentId, val type: String, val merchant: String, val rail: Rail?)

    /** [away]: the cards and accounts of other countries (P104). What they paid in rupees is a payment of its own, never a posting. */
    fun settle(events: List<Event>, away: Set<InstrumentId>, originOf: (EventId) -> EventOrigin?): DedupResult {
        if (events.none { (it as? MoneyEvent)?.foreign != null }) return DedupResult(events, emptyMap(), emptyList())
        val told = events.filter { (it is Spend || it is Refund || it is PaymentReceived) && it.instrumentId !in away }
            .mapNotNull { e -> originOf(e.id)?.let { Told(e as MoneyEvent, it.receivedAt) } }
            .sortedWith(compareBy({ it.arrived }, { it.event.id.value }))
        val postingOf = LinkedHashMap<EventId, Told>()
        val alertOf = HashMap<EventId, Told>()
        fun link(alert: Told, posting: Told) {
            postingOf[alert.event.id] = posting
            alertOf[posting.event.id] = alert
        }

        val stated = told.filter { it.foreign?.rupees == RupeeSource.STATED }
        // Those of the same date first, for all alerts: an earlier alert must not take a later one's posting.
        for (sameDate in listOf(true, false)) for (alert in told.filter { it.isAlert && it.event.id !in postingOf }) {
            stated.firstOrNull {
                it.event.id !in alertOf && (!sameDate || it.date == alert.date) &&
                    follows(it, alert) && sameFigure(it, alert) && !otherMerchant(it, alert)
            }?.let { link(alert, it) }
        }

        val alerts = told.filter { it.isAlert && it.event.id !in postingOf }.groupBy(::placeOf)
        val rupees = told.filter { it.foreign == null }.groupBy(::placeOf)
        /** Links the open ones of [open] and [postings] where [fits] leaves no doubt about how many payments there are. */
        fun pair(open: List<Told>, postings: List<Told>, fits: (Told, Told) -> Boolean) {
            fun free() = open.filter { it.event.id !in postingOf }
            fun candidates(alert: Told) = postings.filter { it.event.id !in alertOf && fits(it, alert) }
            for (alert in open) {
                if (alert.event.id in postingOf) continue
                val own = candidates(alert)
                if (own.isEmpty()) continue
                val rivals = free().filter { a -> own.any { fits(it, a) } }
                if (own.size > rivals.size || rivals.any { !sameFigure(it, alert) || candidates(it) != own }) continue
                for (sameDate in listOf(true, false)) for (posting in own.filter { it.event.id !in alertOf }) {
                    rivals.firstOrNull { it.event.id !in postingOf && (!sameDate || it.date == posting.date) }?.let { link(it, posting) }
                }
            }
        }
        for ((place, at) in alerts) if (place != null) {
            val here = rupees[place].orEmpty()
            pair(at, here) { posting, alert -> fits(posting, alert, WINDOW) }
            pair(at, stated.filter { placeOf(it) == place }) { posting, alert -> follows(posting, alert, LATE_WINDOW) && sameFigure(posting, alert) }
            pair(at, here) { posting, alert -> alert.foreign?.rupees != null && fits(posting, alert, LATE_WINDOW) }
        }

        val readings = ArrayList<Event>()
        val kept = events.mapNotNull { e ->
            when (e.id) {
                in postingOf -> null
                in alertOf -> {
                    e.reading?.let { readings += BalanceUpdate(EventId("${e.id.value}#balance"), e.instrumentId, e.occurredAt, e.source, it) }
                    posted(e as MoneyEvent, alertOf.getValue(e.id).event)
                }
                else -> e
            }
        }
        return DedupResult(feesApart(kept, originOf), postingOf.mapValues { (_, posting) -> posting.event.id }, readings)
    }

    /**
     * [events] with the fee and its GST left out of an estimate whose fee the bank charged in a message of its own: a [FeeKind.FOREX_MARKUP]
     * in rupees on the same instrument, arrived within [WINDOW] after the payment, that is what such a fee comes to, with or
     * without GST (which may come as a line of its own, a [FeeKind.TAX]). Only when the fee and the payment are each other's only match among all payments in other currencies.
     */
    private fun feesApart(events: List<Event>, originOf: (EventId) -> EventOrigin?): List<Event> {
        fun arrived(e: Event) = originOf(e.id)?.receivedAt
        val abroad = events.filter { it is Spend && it.foreign?.rupees != null }
        if (abroad.none { it.isEstimated }) return events
        val fees = events.filter { it is FeeCharged && it.feeKind == FeeKind.FOREX_MARKUP && it.foreign == null }
        fun belongs(fee: Event, payment: Event): Boolean {
            val (from, to) = (arrived(payment) ?: return false) to (arrived(fee) ?: return false)
            if (fee.instrumentId != payment.instrumentId || to < from || Duration.between(from, to) > WINDOW) return false
            val estimate = (payment as Spend).foreign!!.estimate?.takeIf { payment.isEstimated }
            val rupees = estimate?.copy(feeApart = true)?.rupeesFor(payment.foreign!!.hundredths) ?: payment.amount
            val known = estimate?.takeIf { !it.markupAssumed }?.markupBp
            // In hundredths of a basis point: 5% less than the lowest fee, 5% more than the highest with its 18% tax.
            val span = (known ?: LOWEST_FEE_BP) * 95L..(known ?: RupeeEstimate.DEFAULT_MARKUP_BP) * 124L
            return BigDecimal((fee as FeeCharged).amount.value) * BigDecimal(1_000_000) in
                BigDecimal(rupees.value) * BigDecimal(span.first)..BigDecimal(rupees.value) * BigDecimal(span.last)
        }
        val without = fees.mapNotNull { fee ->
            val payment = abroad.singleOrNull { belongs(fee, it) }?.takeIf { it.isEstimated } ?: return@mapNotNull null
            if (fees.count { belongs(it, payment) } == 1) payment.id else null
        }.toSet()
        if (without.isEmpty()) return events
        return events.map { e -> if (e.id in without) (e as Spend).let { it.estimated(it.foreign!!.estimate!!.copy(feeApart = true)) } else e }
    }

    private fun follows(posting: Told, alert: Told, window: Duration = WINDOW): Boolean =
        posting.event.instrumentId == alert.event.instrumentId && posting.event::class == alert.event::class &&
            posting.arrived > alert.arrived && Duration.between(alert.arrived, posting.arrived) <= window

    private fun sameFigure(a: Told, b: Told) = a.foreign?.figure == b.foreign?.figure

    /** Whether [posting], in rupees only and at the same place, can be [alert]'s: two of the three signs, and none against. */
    private fun fits(posting: Told, alert: Told, window: Duration): Boolean {
        if (!follows(posting, alert, window)) return false
        val value = alert.event.amount.value
        val known = alert.foreign?.rupees != null
        if (known && posting.event.amount.value * 100 !in value * LEAST..value * MOST) return false
        return listOf(known, posting.international, posting.date == alert.date).count { it } >= 2
    }

    private fun otherMerchant(a: Told, b: Told) = a.merchant != null && b.merchant != null && a.merchant != b.merchant

    private fun placeOf(t: Told): Place? =
        t.merchant?.let { Place(t.event.instrumentId, t.event::class.java.name, it, (t.event as? Spend)?.rail ?: (t.event as? Refund)?.rail) }

    /** [posting] as the one event of the payment that [alert] told first. */
    private fun posted(posting: MoneyEvent, alert: MoneyEvent): Event {
        val foreign = alert.foreign!!.copy(rupees = RupeeSource.POSTED, estimate = null)
        val reading: BalanceReading? = alert.reading
        // It takes the alert's place in the order of events, among others of the same time too.
        val source = (posting.source as? EventSource.Sms)?.copy(receivedAt = (alert.source as? EventSource.Sms)?.receivedAt) ?: posting.source
        return when (posting) {
            is Spend -> posting.copy(
                occurredAt = alert.occurredAt, source = source, foreign = foreign, international = true, balanceAfter = reading,
                merchantRaw = posting.merchantRaw ?: (alert as? Spend)?.merchantRaw,
                merchantKey = posting.merchantKey ?: (alert as? Spend)?.merchantKey,
                category = posting.category ?: (alert as? Spend)?.category,
            )
            is Refund -> posting.copy(
                occurredAt = alert.occurredAt, source = source, foreign = foreign, international = true, balanceAfter = reading,
                merchantRaw = posting.merchantRaw ?: (alert as? Refund)?.merchantRaw,
                merchantKey = posting.merchantKey ?: (alert as? Refund)?.merchantKey,
                category = posting.category ?: (alert as? Refund)?.category,
            )
            is PaymentReceived -> posting.copy(occurredAt = alert.occurredAt, source = source, foreign = foreign, balanceAfter = reading)
            else -> posting
        }
    }

    companion object {
        /** A bank posts a card payment within days; exactly this long still counts. */
        val WINDOW: Duration = Duration.ofDays(10)

        /** A late one still posts its own alert when more speaks for it. Shorter than a month, so that no monthly payment is taken for the last one's posting. */
        val LATE_WINDOW: Duration = Duration.ofDays(25)

        /** The lowest foreign currency fee a card with one adds; it is asked only when the card's own is not known. */
        private const val LOWEST_FEE_BP = 100

        /** What a posting may be of the value the alert has, in percent: the network's rate differs a little, and a card
         * whose fee is not known may add none of the 3.5% and GST the estimate took: its posting is then 96% at equal rates. */
        private const val LEAST = 94L
        private const val MOST = 105L
    }
}

private val MoneyEvent.merchantKey: String?
    get() = when (this) {
        is Spend -> merchantKey
        is Refund -> merchantKey
        else -> null
    }
