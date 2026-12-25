package dev.thecodepapaya.cardmaxxing.core.domain

import dev.thecodepapaya.cardmaxxing.core.model.BalanceReading
import dev.thecodepapaya.cardmaxxing.core.model.BalanceUpdate
import dev.thecodepapaya.cardmaxxing.core.model.Event
import dev.thecodepapaya.cardmaxxing.core.model.EventId
import dev.thecodepapaya.cardmaxxing.core.model.ForeignAmount
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentId
import dev.thecodepapaya.cardmaxxing.core.model.MoneyEvent
import dev.thecodepapaya.cardmaxxing.core.model.PaymentReceived
import dev.thecodepapaya.cardmaxxing.core.model.Rail
import dev.thecodepapaya.cardmaxxing.core.model.Refund
import dev.thecodepapaya.cardmaxxing.core.model.RupeeSource
import dev.thecodepapaya.cardmaxxing.core.model.Spend
import dev.thecodepapaya.cardmaxxing.core.model.serialization.INDIA
import dev.thecodepapaya.cardmaxxing.core.ports.DedupResult
import dev.thecodepapaya.cardmaxxing.core.ports.EventOrigin
import java.time.Duration
import java.time.Instant
import java.time.LocalDate

/**
 * Joins a payment told in another currency only with the bank's later message that posts it in rupees
 * (phone-data-model.md 8.8), so it is counted once and in rupees. The last step of [CountedEvents].
 *
 * An alert is a spend, refund or payment received whose rupee value is unknown or was typed by the user. Its posting is
 * on the same instrument, of the same type, arrived after it and within [WINDOW], and
 *
 * - states the same foreign figure in rupees and does not name another merchant (a match on the date is preferred, then
 *   the earliest); or
 * - is in rupees only, is called international by its message, names the same merchant on the same India date by the same
 *   rail, and is the only such event, the alert the only such alert. A rupee payment that is not called so may be another
 *   purchase at that shop: it is left alone, and the alert stays "not in rupees yet".
 *
 * The posting is kept, with the alert's foreign figure, time and balance reading: the payment happened when the alert
 * says, so a balance the bank gave in between already includes it. The posting's own reading is re-emitted at its own
 * time as "<posting id>#balance". No rate is known or checked. Pure; the result does not depend on the order of the input.
 */
class ForeignSettlement {
    private class Told(val event: MoneyEvent, val arrived: Instant) {
        val foreign: ForeignAmount? = event.foreign
        val merchant: String? = event.merchantKey
        val date: LocalDate = event.occurredAt.atZone(INDIA).toLocalDate()
        val international = (event as? Spend)?.international ?: (event as? Refund)?.international ?: false
        val isAlert = foreign != null && (foreign.rupees == null || foreign.rupees == RupeeSource.USER)
    }

    private data class Place(val instrument: InstrumentId, val type: String, val merchant: String, val date: LocalDate, val rail: Rail?)

    fun settle(events: List<Event>, originOf: (EventId) -> EventOrigin?): DedupResult {
        if (events.none { (it as? MoneyEvent)?.foreign != null }) return DedupResult(events, emptyMap(), emptyList())
        val told = events.filter { it is Spend || it is Refund || it is PaymentReceived }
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
        val rupees = told.filter { it.foreign == null && it.international }.groupBy(::placeOf)
        for ((place, at) in alerts) {
            val alert = at.singleOrNull()?.takeIf { place != null } ?: continue
            val posting = rupees[place]?.singleOrNull() ?: continue
            if (follows(posting, alert)) link(alert, posting)
        }
        if (postingOf.isEmpty()) return DedupResult(events, emptyMap(), emptyList())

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
        return DedupResult(kept, postingOf.mapValues { (_, posting) -> posting.event.id }, readings)
    }

    private fun follows(posting: Told, alert: Told): Boolean =
        posting.event.instrumentId == alert.event.instrumentId && posting.event::class == alert.event::class &&
            posting.arrived > alert.arrived && Duration.between(alert.arrived, posting.arrived) <= WINDOW

    private fun sameFigure(a: Told, b: Told) = a.foreign?.currency == b.foreign?.currency && a.foreign?.hundredths == b.foreign?.hundredths

    private fun otherMerchant(a: Told, b: Told) = a.merchant != null && b.merchant != null && a.merchant != b.merchant

    private fun placeOf(t: Told): Place? =
        t.merchant?.let { Place(t.event.instrumentId, t.event::class.java.name, it, t.date, (t.event as? Spend)?.rail ?: (t.event as? Refund)?.rail) }

    /** [posting] as the one event of the payment that [alert] told first. */
    private fun posted(posting: MoneyEvent, alert: MoneyEvent): Event {
        val foreign = alert.foreign!!.copy(rupees = RupeeSource.POSTED)
        val reading: BalanceReading? = alert.reading
        return when (posting) {
            is Spend -> posting.copy(
                occurredAt = alert.occurredAt, foreign = foreign, international = true, balanceAfter = reading,
                merchantRaw = posting.merchantRaw ?: (alert as? Spend)?.merchantRaw,
                merchantKey = posting.merchantKey ?: (alert as? Spend)?.merchantKey,
                category = posting.category ?: (alert as? Spend)?.category,
            )
            is Refund -> posting.copy(
                occurredAt = alert.occurredAt, foreign = foreign, international = true, balanceAfter = reading,
                merchantRaw = posting.merchantRaw ?: (alert as? Refund)?.merchantRaw,
                merchantKey = posting.merchantKey ?: (alert as? Refund)?.merchantKey,
                category = posting.category ?: (alert as? Refund)?.category,
            )
            is PaymentReceived -> posting.copy(occurredAt = alert.occurredAt, foreign = foreign, balanceAfter = reading)
            else -> posting
        }
    }

    companion object {
        /** A bank posts a card payment within days; exactly this long still counts. */
        val WINDOW: Duration = Duration.ofDays(10)
    }
}

private val MoneyEvent.merchantKey: String?
    get() = when (this) {
        is Spend -> merchantKey
        is Refund -> merchantKey
        else -> null
    }
