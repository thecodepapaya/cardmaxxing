package dev.thecodepapaya.cardmaxxing.core.domain

import dev.thecodepapaya.cardmaxxing.core.model.Event
import dev.thecodepapaya.cardmaxxing.core.model.EventId
import dev.thecodepapaya.cardmaxxing.core.model.FeeCharged
import dev.thecodepapaya.cardmaxxing.core.model.FeeKind
import dev.thecodepapaya.cardmaxxing.core.model.Instrument
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentId
import java.time.LocalDate

enum class AnniversaryMethod {
    /** Instrument.cardSince, set by the user (or stored earlier). */
    CARD_SINCE,

    /** Inferred from annual-fee SMS: the fee is charged on the card's anniversary. */
    ANNUAL_FEE,
    NONE,
}

data class AnniversaryEstimate(
    val instrumentId: InstrumentId,
    /** Suitable for Instrument.cardSince: anchors the card year (catalog-schema 4.3). Null when unknown. */
    val cardSince: LocalDate?,
    val method: AnniversaryMethod,
    /** The first anniversary on or after today. */
    val nextAnniversary: LocalDate?,
    /** The card year containing today. */
    val currentCardYearStart: LocalDate?,
    /** Annual-fee events behind an inferred date. */
    val annualFeeEvents: List<EventId>,
)

/** Pure. Card anniversary from Instrument.cardSince, else from the annual-fee SMS. */
object AnniversaryEstimator {

    fun estimate(instrument: Instrument, events: List<Event>, today: LocalDate): AnniversaryEstimate {
        val fees = events.asSequence()
            .filter { it.instrumentId == instrument.id && !it.date.isAfter(today) }
            .filterIsInstance<FeeCharged>()
            .filter { it.feeKind == FeeKind.ANNUAL }
            .sortedWith(EVENT_ORDER)
            .toList()
        val feeIds = fees.map { it.id }

        instrument.cardSince?.let { return of(instrument.id, it, AnniversaryMethod.CARD_SINCE, today, feeIds) }
        if (!instrument.isCard || fees.isEmpty()) {
            return AnniversaryEstimate(instrument.id, null, AnniversaryMethod.NONE, null, null, feeIds)
        }

        // The latest fee gives the anniversary day (it reflects any change of the billing date); the earliest gives
        // the year: the card is at least one year older than its first annual fee.
        val latest = fees.last().date
        val earliest = fees.first().date
        // A 29 February anniversary needs a leap year to be kept; step back to the nearest one (the card is at least
        // that old), otherwise it would collapse to 28 February in every later year.
        var year = earliest.year - 1
        if (latest.monthValue == 2 && latest.dayOfMonth == 29) while (!java.time.Year.isLeap(year.toLong())) year--
        val since = DomainDates.clamp(year, latest.monthValue, latest.dayOfMonth)
        return of(instrument.id, since, AnniversaryMethod.ANNUAL_FEE, today, feeIds)
    }

    private fun of(id: InstrumentId, since: LocalDate, method: AnniversaryMethod, today: LocalDate, fees: List<EventId>) =
        AnniversaryEstimate(
            instrumentId = id,
            cardSince = since,
            method = method,
            nextAnniversary = DomainDates.nextAnniversary(today, since),
            currentCardYearStart = if (today.isBefore(since)) null else DomainDates.cardYear(today, since).start,
            annualFeeEvents = fees,
        )
}
