package dev.thecodepapaya.cardmaxxing.ui.common

import dev.thecodepapaya.cardmaxxing.core.domain.ForeignSum
import dev.thecodepapaya.cardmaxxing.core.model.Abroad
import dev.thecodepapaya.cardmaxxing.core.model.Event
import dev.thecodepapaya.cardmaxxing.core.model.Instrument
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentId
import dev.thecodepapaya.cardmaxxing.core.model.MoneyEvent
import dev.thecodepapaya.cardmaxxing.core.model.Refund
import dev.thecodepapaya.cardmaxxing.core.model.Spend
import dev.thecodepapaya.cardmaxxing.core.model.serialization.indiaDate
import dev.thecodepapaya.cardmaxxing.ui.format.Format
import java.time.LocalDate
import java.time.YearMonth

/**
 * The money of a card or account of another country as its own pages show it (ui-design.md "Other countries"): in its own currency,
 * whatever it is worth in rupees and whether or not it is counted in.
 */
object MoneyAbroad {
    /** After this long with nothing heard, its row says since when instead of how fresh the balance is. */
    private const val QUIET_MONTHS = 6L

    /** An amount as the bank wrote it: its own currency, or rupees where the message said rupees. */
    fun figure(e: MoneyEvent): String = e.foreign?.let(Format::money) ?: Format.money(e.amount)

    /** Spends less refunds this month in [abroad]'s currency, never below zero, and beside it what was paid in any other ("+ USD 25.00"). */
    fun spentThisMonth(abroad: Abroad, id: InstrumentId, events: List<Event>, today: LocalDate): Pair<String, String?> {
        val sums = LinkedHashMap<String, Long>()
        for (e in events) {
            if (e !is MoneyEvent || (e !is Spend && e !is Refund) || !Ledger.inWindow(e, id, Ledger.month(today), today)) continue
            val amount = e.foreign?.hundredths ?: e.amount.value
            sums.merge(e.foreign?.currency ?: RUPEES, if (e is Refund) -amount else amount, Long::plus)
        }
        val others = sums.filter { (currency, sum) -> currency != abroad.currency && sum > 0 }.toSortedMap()
            .map { (currency, sum) -> "+\u00A0" + money(currency, sum) }
        return money(abroad.currency, maxOf(0L, sums[abroad.currency] ?: 0L)) to others.joinToString(" ").ifEmpty { null }
    }

    /** "No activity since March 2021"; null while something happened in the last [QUIET_MONTHS] months. */
    fun quietSince(i: Instrument, events: List<Event>, today: LocalDate): String? {
        val last = listOfNotNull(
            events.filter { it.instrumentId == i.id }.maxOfOrNull { it.occurredAt.indiaDate() },
            i.away?.balance?.observedAt?.indiaDate(),
        ).maxOrNull() ?: return null
        return if (last.isAfter(today.minusMonths(QUIET_MONTHS))) null else "No activity since " + Format.monthAndYear(YearMonth.from(last))
    }

    private fun money(currency: String, hundredths: Long): String =
        if (currency == RUPEES) Format.money(dev.thecodepapaya.cardmaxxing.core.model.Paise(hundredths)) else Format.money(ForeignSum(currency, hundredths))

    private const val RUPEES = "INR"
}
