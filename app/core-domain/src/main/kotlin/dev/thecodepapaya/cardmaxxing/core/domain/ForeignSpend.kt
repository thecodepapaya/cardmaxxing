package dev.thecodepapaya.cardmaxxing.core.domain

import dev.thecodepapaya.cardmaxxing.core.model.Event
import dev.thecodepapaya.cardmaxxing.core.model.ForeignAmount
import dev.thecodepapaya.cardmaxxing.core.model.Paise
import dev.thecodepapaya.cardmaxxing.core.model.Refund
import dev.thecodepapaya.cardmaxxing.core.model.Spend
import dev.thecodepapaya.cardmaxxing.core.model.isEstimated
import dev.thecodepapaya.cardmaxxing.core.model.isUnconverted

/** What was spent in one other currency and is in no rupee total (phone-data-model.md 8.8). Below zero when more came back. */
data class ForeignSum(val currency: String, val hundredths: Long)

/** The part of a rupee total that the phone estimated (8.8): estimated spends less estimated refunds. Null when there is none. */
fun estimatedNet(events: Iterable<Event>): Paise? {
    val own = events.filter { it.isEstimated && (it is Spend || it is Refund) }
    return if (own.isEmpty()) null else Paise(own.sumOf { if (it is Spend) it.amount.value else -(it as Refund).amount.value })
}

/**
 * The spends less the refunds in [events] that have no rupee value, per currency, never added across currencies and
 * never converted. Currencies that come to nothing are left out; the largest count of payments first, then by code.
 */
fun notInRupees(events: Iterable<Event>): List<ForeignSum> {
    val open = events.filter { it.isUnconverted }.mapNotNull { e ->
        when (e) {
            is Spend -> e.foreign?.let { it to it.hundredths }
            is Refund -> e.foreign?.let { it to -it.hundredths }
            else -> null
        }
    }
    return open.groupBy({ (f: ForeignAmount, _) -> f.currency }, { it.second })
        .map { (currency, sums) -> Triple(currency, sums.sum(), sums.size) }
        .filter { it.second != 0L }
        .sortedWith(compareBy({ -it.third }, { it.first }))
        .map { ForeignSum(it.first, it.second) }
}
