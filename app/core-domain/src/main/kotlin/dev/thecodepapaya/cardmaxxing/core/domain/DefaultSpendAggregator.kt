package dev.thecodepapaya.cardmaxxing.core.domain

import dev.thecodepapaya.cardmaxxing.core.model.DateWindow
import dev.thecodepapaya.cardmaxxing.core.model.Event
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentId
import dev.thecodepapaya.cardmaxxing.core.model.Paise
import dev.thecodepapaya.cardmaxxing.core.model.Rail
import dev.thecodepapaya.cardmaxxing.core.model.Refund
import dev.thecodepapaya.cardmaxxing.core.model.Spend
import dev.thecodepapaya.cardmaxxing.core.ports.SpendAggregator
import dev.thecodepapaya.cardmaxxing.core.ports.SpendFilter
import dev.thecodepapaya.cardmaxxing.core.ports.SpendSummary
import java.time.LocalDate

/**
 * Spend per instrument and window, refunds and reversals netted (catalog-schema 4.4).
 *
 * - Only [Spend] and [Refund] events count. Payments, fees, EMI conversions and everything else are never spend, so a
 *   purchase later converted to EMI is counted once, through its original [Spend], and the
 *   [dev.thecodepapaya.cardmaxxing.core.model.EmiConversion] adds nothing.
 * - An event counts for the instrument it is on, whatever its rail: UPI from a RuPay credit card is a [Spend] with
 *   rail UPI on the CREDIT_CARD instrument, so it is that card's spend. Duplicate SMS for one UPI payment must be
 *   removed first with [DefaultUpiDeduplicator]; [SpendReporter] does that.
 * - Events dated after asOf are ignored.
 */
class DefaultSpendAggregator : SpendAggregator {

    override fun netEligibleSpend(
        events: List<Event>,
        instrumentId: InstrumentId,
        window: DateWindow,
        filter: SpendFilter,
        asOf: LocalDate,
    ): Paise {
        var total = 0L
        for (e in events) {
            if (e.instrumentId != instrumentId) continue
            val d = e.date
            if (d !in window || d.isAfter(asOf)) continue
            when (e) {
                is Spend -> if (eligible(filter, e.rail, e.category, e.merchantKey)) total += e.amount.value
                is Refund -> if (eligible(filter, e.rail, e.category, e.merchantKey)) total -= e.amount.value
                else -> Unit
            }
        }
        return Paise(maxOf(0L, total))
    }

    override fun summarize(events: List<Event>, instrumentId: InstrumentId, window: DateWindow, asOf: LocalDate): SpendSummary {
        var gross = 0L
        var refunds = 0L
        var count = 0
        val byRail = LinkedHashMap<Rail, Long>()
        val byCategory = LinkedHashMap<String?, Long>()
        for (e in events.sortedWith(EVENT_ORDER)) {
            if (e.instrumentId != instrumentId) continue
            val d = e.date
            if (d !in window || d.isAfter(asOf)) continue
            when (e) {
                is Spend -> {
                    gross += e.amount.value
                    count++
                    byRail.merge(e.rail, e.amount.value, Long::plus)
                    byCategory.merge(e.category, e.amount.value, Long::plus)
                }
                is Refund -> {
                    refunds += e.amount.value
                    byRail.merge(e.rail, -e.amount.value, Long::plus)
                    byCategory.merge(e.category, -e.amount.value, Long::plus)
                }
                else -> Unit
            }
        }
        return SpendSummary(
            instrumentId = instrumentId,
            window = window,
            gross = Paise(gross),
            refunds = Paise(refunds),
            net = Paise(maxOf(0L, gross - refunds)),
            spendCount = count,
            // Each bucket is netted and floored at zero on its own; rail order is the enum order.
            byRail = Rail.entries.filter { it in byRail }.associateWith { Paise(maxOf(0L, byRail.getValue(it))) },
            byCategory = byCategory.mapValues { Paise(maxOf(0L, it.value)) },
        )
    }

    private fun eligible(filter: SpendFilter, rail: Rail, category: String?, merchantKey: String?): Boolean {
        if (!filter.upiSpendCounts && rail == Rail.UPI) return false
        if (category != null && category in filter.excludedCategories) return false
        if (filter.eligibleCategories.isNotEmpty() || filter.eligibleMerchants.isNotEmpty()) {
            val byCategory = category != null && category in filter.eligibleCategories
            val byMerchant = merchantKey != null && merchantKey in filter.eligibleMerchants
            if (!byCategory && !byMerchant) return false
        }
        return true
    }
}
