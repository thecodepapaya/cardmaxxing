package dev.thecodepapaya.cardmaxxing.core.domain

import dev.thecodepapaya.cardmaxxing.core.model.Event
import dev.thecodepapaya.cardmaxxing.core.model.Instrument
import dev.thecodepapaya.cardmaxxing.core.model.MoneyEvent
import dev.thecodepapaya.cardmaxxing.core.model.RupeeEstimate
import dev.thecodepapaya.cardmaxxing.core.model.estimated
import dev.thecodepapaya.cardmaxxing.core.model.isUnconverted
import dev.thecodepapaya.cardmaxxing.core.ports.FxRates

/**
 * Gives a payment in another currency its estimated rupee value (phone-data-model.md 8.8, D113): the amount times the
 * reference rate of its day, plus the card's foreign currency fee: the catalog's, or [RupeeEstimate.DEFAULT_MARKUP_BP]
 * when it states none, and the GST on it. The caller keeps what comes out, so an estimate is made once and never follows a later rate.
 *
 * [rates] is asked on every call, so a newer table counts at once. [markups] are the catalog's `forex_markup_bp` by
 * product id; it is asked only when there is something to estimate.
 */
class ForeignEstimator(private val rates: () -> FxRates, private val markups: suspend () -> Map<String, Int>) {
    /** Those of [events] with no rupee value whose currency has a rate, each with its estimate. None on a card or account of another country (P104). */
    suspend fun estimate(events: List<Event>, instruments: List<Instrument>): List<MoneyEvent> {
        val away = instruments.filter { it.isAbroad }.mapTo(HashSet()) { it.id }
        val open = events.filterIsInstance<MoneyEvent>().filter { it.isUnconverted && it.instrumentId !in away && it.foreign!!.hundredths <= MAX_HUNDREDTHS }
        if (open.isEmpty()) return emptyList()
        val table = rates()
        val priced = open.mapNotNull { e -> table.latest(e.foreign!!.currency, e.date)?.let { e to it } }
        if (priced.isEmpty()) return emptyList()
        val stated = markups()
        val productOf = instruments.associate { it.id to it.productId }
        return priced.map { (e, rate) ->
            val fee = productOf[e.instrumentId]?.let(stated::get)
            e.estimated(RupeeEstimate(rate.micros, rate.on, fee ?: RupeeEstimate.DEFAULT_MARKUP_BP, markupAssumed = fee == null))
        }
    }

    private companion object {
        /** Ten billion units: a longer figure is no payment, and its rupees would not fit. */
        const val MAX_HUNDREDTHS = 1_000_000_000_000L
    }
}
