package dev.thecodepapaya.cardmaxxing.core.domain

import dev.thecodepapaya.cardmaxxing.core.model.DateWindow
import dev.thecodepapaya.cardmaxxing.core.model.Event
import dev.thecodepapaya.cardmaxxing.core.model.Instrument
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentId
import dev.thecodepapaya.cardmaxxing.core.model.Paise
import dev.thecodepapaya.cardmaxxing.core.model.Rail
import dev.thecodepapaya.cardmaxxing.core.model.catalog.PeriodType
import dev.thecodepapaya.cardmaxxing.core.ports.SpendAggregator
import dev.thecodepapaya.cardmaxxing.core.ports.SpendSummary
import dev.thecodepapaya.cardmaxxing.core.ports.UpiDeduplicator
import java.time.LocalDate
import java.time.YearMonth

/** Spend across instruments for one window. */
data class SpendReport(
    val window: DateWindow?,
    /** One per instrument with any spend or refund in its window, in instrument order. */
    val perInstrument: List<SpendSummary>,
    /** Sum of the per-instrument rail figures. */
    val byRail: Map<Rail, Paise>,
    val net: Paise,
)

/**
 * Pure. Spend per instrument, per rail, per period. Deduplicates UPI SMS first, so a UPI payment from a RuPay credit card
 * reported by both the card issuer and the UPI app counts once, on the card.
 */
class SpendReporter(
    private val aggregator: SpendAggregator = DefaultSpendAggregator(),
    private val deduplicator: UpiDeduplicator = DefaultUpiDeduplicator(),
) {

    /** Every instrument over the same window. */
    fun report(events: List<Event>, instruments: List<Instrument>, window: DateWindow, asOf: LocalDate): SpendReport {
        val kept = deduplicator.dedupe(events, instruments).kept
        val summaries = instruments.map { aggregator.summarize(kept, it.id, window, asOf) }.filter { it.spendCount > 0 || it.refunds.value > 0 }
        return assemble(window, summaries)
    }

    /**
     * Each instrument over its own current period of [period] containing [asOf]. Statement-cycle periods use
     * [statementDays]; card-year periods use Instrument.cardSince. Instruments whose period cannot be built are left out.
     */
    fun reportForPeriod(
        events: List<Event>,
        instruments: List<Instrument>,
        period: PeriodType,
        asOf: LocalDate,
        statementDays: Map<InstrumentId, Int> = emptyMap(),
    ): SpendReport {
        val kept = deduplicator.dedupe(events, instruments).kept
        val summaries = instruments.mapNotNull { instrument ->
            val window = Periods.current(period, asOf, statementDays[instrument.id], instrument.cardSince) ?: return@mapNotNull null
            aggregator.summarize(kept, instrument.id, window, asOf)
        }.filter { it.spendCount > 0 || it.refunds.value > 0 }
        val windows = summaries.map { it.window }.distinct()
        return assemble(windows.singleOrNull(), summaries)
    }

    private fun assemble(window: DateWindow?, summaries: List<SpendSummary>): SpendReport {
        val rails = LinkedHashMap<Rail, Long>()
        for (s in summaries) for ((rail, p) in s.byRail) rails.merge(rail, p.value, Long::plus)
        return SpendReport(
            window = window,
            perInstrument = summaries,
            byRail = Rail.entries.filter { it in rails }.associateWith { Paise(rails.getValue(it)) },
            net = sumPaise(summaries.map { it.net }),
        )
    }
}

/** Periods of catalog-schema 4.3, for spend views. */
object Periods {

    /** The period of [type] containing [date]; null for a statement cycle without a day or a card year without a start. */
    fun current(type: PeriodType, date: LocalDate, statementDay: Int? = null, cardSince: LocalDate? = null): DateWindow? = when (type) {
        PeriodType.CALENDAR_MONTH -> YearMonth.from(date).let { DateWindow(it.atDay(1), it.atEndOfMonth()) }
        PeriodType.CALENDAR_QUARTER -> {
            val firstMonth = (date.monthValue - 1) / 3 * 3 + 1
            val start = LocalDate.of(date.year, firstMonth, 1)
            DateWindow(start, YearMonth.from(start.plusMonths(2)).atEndOfMonth())
        }
        PeriodType.CALENDAR_YEAR -> DateWindow(LocalDate.of(date.year, 1, 1), LocalDate.of(date.year, 12, 31))
        PeriodType.STATEMENT_CYCLE -> statementDay?.let { DomainDates.statementCycle(date, it) }
        PeriodType.CARD_ANNIVERSARY_YEAR -> cardSince?.let { DomainDates.cardYear(date, it) }
    }

    /** The period before the one containing [date]: the one containing the day before it starts. */
    fun previous(type: PeriodType, date: LocalDate, statementDay: Int? = null, cardSince: LocalDate? = null): DateWindow? =
        current(type, date, statementDay, cardSince)?.let { current(type, it.start.minusDays(1), statementDay, cardSince) }
}
