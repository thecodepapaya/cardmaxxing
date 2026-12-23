package dev.thecodepapaya.cardmaxxing.core.domain

import dev.thecodepapaya.cardmaxxing.core.model.BillingCycleEstimate
import dev.thecodepapaya.cardmaxxing.core.model.BillingCycleMethod
import dev.thecodepapaya.cardmaxxing.core.model.Instrument
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentId
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentKind
import java.time.LocalDate

/** How long a purchase made today on a card stays interest free. */
data class InterestFreeWindow(
    val instrumentId: InstrumentId,
    /** The statement a purchase made today lands on (catalog-schema 4.3: the statement day itself is in the cycle). */
    val statementDate: LocalDate,
    val dueDate: LocalDate,
    /** Days from today to the due date. */
    val days: Long,
)

/** Pure. Which card gives the longest interest-free period for a purchase made today. */
object InterestFreeAdvisor {

    /**
     * Every active credit card whose cycle is known (statement day and grace days), longest period first; ties go to
     * the smaller instrument id. Cards without an estimate are left out.
     */
    fun rank(instruments: List<Instrument>, estimates: Map<InstrumentId, BillingCycleEstimate>, today: LocalDate): List<InterestFreeWindow> =
        instruments.asSequence()
            .filter { it.kind == InstrumentKind.CREDIT_CARD && !it.archived }
            .mapNotNull { instrument ->
                val e = estimates[instrument.id] ?: return@mapNotNull null
                if (e.method == BillingCycleMethod.NONE) return@mapNotNull null
                val day = e.statementDay ?: return@mapNotNull null
                val grace = e.graceDays ?: return@mapNotNull null
                val statement = DomainDates.nextStatementDate(today, day)
                val due = statement.plusDays(grace.toLong())
                InterestFreeWindow(instrument.id, statement, due, daysBetween(today, due))
            }
            .sortedWith(compareByDescending<InterestFreeWindow> { it.days }.thenBy { it.instrumentId.value })
            .toList()

    fun best(instruments: List<Instrument>, estimates: Map<InstrumentId, BillingCycleEstimate>, today: LocalDate): InterestFreeWindow? =
        rank(instruments, estimates, today).firstOrNull()
}
