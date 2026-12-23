package dev.thecodepapaya.cardmaxxing.core.domain

import dev.thecodepapaya.cardmaxxing.core.model.BillingCycleEstimate
import dev.thecodepapaya.cardmaxxing.core.model.DueReminder
import dev.thecodepapaya.cardmaxxing.core.model.Event
import dev.thecodepapaya.cardmaxxing.core.model.EventId
import dev.thecodepapaya.cardmaxxing.core.model.Instrument
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentId
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentKind
import dev.thecodepapaya.cardmaxxing.core.model.Paise
import dev.thecodepapaya.cardmaxxing.core.model.PaymentReceived
import java.time.LocalDate

enum class DueStatus {
    /** The next bill, forecast from the cycle estimate; no statement SMS yet. */
    PREDICTED,

    /** Due date not yet passed, no payment seen. */
    UPCOMING,

    /** Statement total is zero or a credit. */
    NOTHING_DUE,

    /** Payments since the statement cover the total due. */
    PAID,

    /** At least the minimum due paid (by the due date, once it has passed). */
    MINIMUM_PAID,

    /** Something paid, less than the minimum, due date not passed. */
    PARTIALLY_PAID,

    /** A payment was seen but the SMS never stated the amount due. */
    PAYMENT_SEEN,

    /** Due date passed without the minimum (or, with no minimum stated, the total) being paid. */
    OVERDUE,
}

data class DueEntry(
    val instrumentId: InstrumentId,
    /** Null for a due known only from a reminder. */
    val statementDate: LocalDate?,
    val dueDate: LocalDate,
    /** True when the due date was stated in an SMS; false when it is statement date plus grace days. */
    val dueDateStated: Boolean,
    val totalDue: Paise?,
    val minimumDue: Paise?,
    /** Payments received on the card that belong to this bill. */
    val paid: Paise,
    /** The part of [paid] received on or before the due date. */
    val paidByDueDate: Paise,
    val status: DueStatus,
    /** Statement and reminder events behind this entry; empty for a predicted one. */
    val sourceEventIds: List<EventId>,
)

/**
 * Pure. A dues calendar for credit cards: one entry per statement (merged with its reminders), entries for reminders
 * whose statement was never seen, and the predicted next bill. Payments are detected from PaymentReceived events on the
 * card: a payment belongs to the latest bill it follows. Feed it deduplicated events.
 */
object DuesCalendar {

    /** Lower bound used for a reminder-only due when the grace period is unknown. */
    const val DEFAULT_GRACE_DAYS = 20L

    /** A reminder with a due date this many days or fewer after a statement whose due date was not stated belongs to it. */
    const val REMINDER_LINK_DAYS = 31L

    /** All active credit cards, ordered by due date, then instrument id. */
    fun build(
        instruments: List<Instrument>,
        events: List<Event>,
        estimates: Map<InstrumentId, BillingCycleEstimate>,
        today: LocalDate,
    ): List<DueEntry> = instruments
        .filter { it.kind == InstrumentKind.CREDIT_CARD && !it.archived }
        .flatMap { forInstrument(it, events, estimates[it.id], today) }
        .sortedWith(compareBy<DueEntry>({ it.dueDate }, { it.instrumentId.value }))

    private class Draft(
        val statement: ObservedStatement?,
        /** Reminder-only bills: payments on or after this date belong here. */
        val lowerBound: LocalDate?,
        var dueDate: LocalDate?,
        var dueStated: Boolean,
        var totalDue: Paise?,
        var minimumDue: Paise?,
        val ids: MutableList<EventId>,
    ) {
        fun accepts(p: PaymentReceived): Boolean = statement?.precedes(p) ?: !p.date.isBefore(lowerBound!!)
    }

    fun forInstrument(instrument: Instrument, events: List<Event>, estimate: BillingCycleEstimate?, today: LocalDate): List<DueEntry> {
        if (instrument.kind != InstrumentKind.CREDIT_CARD) return emptyList()
        val id = instrument.id
        val own = events.filter { it.instrumentId == id && !it.date.isAfter(today) }.sortedWith(EVENT_ORDER)
        val grace = estimate?.graceDays?.toLong()

        val drafts = StatementHistory.statements(id, own, today, estimate?.statementDay).map { s ->
            Draft(s, null, s.dueDate ?: grace?.let { s.statementDate.plusDays(it) }, s.dueDate != null, s.totalDue, s.minimumDue, s.eventIds.toMutableList())
        }.toMutableList()

        for (r in own.filterIsInstance<DueReminder>()) {
            val rDue = r.dueDate
            val target: Draft? = if (rDue != null) {
                drafts.firstOrNull { it.dueDate == rDue }
                    ?: drafts.lastOrNull { d ->
                        val s = d.statement ?: return@lastOrNull false
                        !d.dueStated && !rDue.isBefore(s.statementDate) && daysBetween(s.statementDate, rDue) <= REMINDER_LINK_DAYS
                    }
            } else {
                drafts.lastOrNull { it.statement != null && !it.statement.statementDate.isAfter(r.date) }
            }
            when {
                target != null -> {
                    if (rDue != null && !target.dueStated) {
                        target.dueDate = rDue
                        target.dueStated = true
                    }
                    target.totalDue = target.totalDue ?: r.totalDue
                    target.minimumDue = target.minimumDue ?: r.minimumDue
                    target.ids += r.id
                }
                rDue != null -> drafts += Draft(
                    statement = null,
                    lowerBound = rDue.minusDays(grace ?: DEFAULT_GRACE_DAYS),
                    dueDate = rDue,
                    dueStated = true,
                    totalDue = r.totalDue,
                    minimumDue = r.minimumDue,
                    ids = mutableListOf(r.id),
                )
                else -> Unit // A reminder with no due date and no statement to attach to cannot be placed.
            }
        }

        val placed = drafts.filter { it.dueDate != null }.sortedBy { it.dueDate }
        val paidBy = placed.associateWith { mutableListOf<PaymentReceived>() }
        for (p in own.filterIsInstance<PaymentReceived>()) {
            placed.lastOrNull { it.accepts(p) }?.let { paidBy.getValue(it) += p }
        }

        val entries = placed.map { d ->
            val due = d.dueDate!!
            val payments = paidBy.getValue(d)
            val paid = sumPaise(payments.map { it.amount })
            val paidByDue = sumPaise(payments.filter { !it.date.isAfter(due) }.map { it.amount })
            DueEntry(
                instrumentId = id,
                statementDate = d.statement?.statementDate,
                dueDate = due,
                dueDateStated = d.dueStated,
                totalDue = d.totalDue,
                minimumDue = d.minimumDue,
                paid = paid,
                paidByDueDate = paidByDue,
                status = status(d.totalDue, d.minimumDue, paid, paidByDue, due, today),
                sourceEventIds = d.ids.toList(),
            )
        }.toMutableList()

        predicted(instrument, events, estimate, today, entries)?.let(entries::add)
        return entries.sortedBy { it.dueDate }
    }

    private fun predicted(
        instrument: Instrument,
        events: List<Event>,
        estimate: BillingCycleEstimate?,
        today: LocalDate,
        observed: List<DueEntry>,
    ): DueEntry? {
        if (estimate == null) return null
        val f = StatementForecaster.forecast(instrument, events, estimate, today) ?: return null
        val due = f.dueDate ?: return null
        val tolerance = DefaultBillingCycleEstimator.TOLERANCE_DAYS.toLong()
        val alreadySeen = observed.any { e ->
            e.dueDate == due || (e.statementDate != null && kotlin.math.abs(daysBetween(e.statementDate, f.statementDate)) <= tolerance)
        }
        if (alreadySeen) return null
        return DueEntry(
            instrumentId = instrument.id,
            statementDate = f.statementDate,
            dueDate = due,
            dueDateStated = false,
            totalDue = f.predictedAmount,
            minimumDue = null,
            paid = Paise.ZERO,
            paidByDueDate = Paise.ZERO,
            status = DueStatus.PREDICTED,
            sourceEventIds = emptyList(),
        )
    }

    internal fun status(total: Paise?, minimum: Paise?, paid: Paise, paidByDue: Paise, due: LocalDate, today: LocalDate): DueStatus {
        if (total != null && total.value <= 0) return DueStatus.NOTHING_DUE
        if (total != null && paid >= total) return DueStatus.PAID
        return if (!today.isAfter(due)) {
            when {
                paid.value <= 0 -> DueStatus.UPCOMING
                minimum != null && paid >= minimum -> DueStatus.MINIMUM_PAID
                total == null -> DueStatus.PAYMENT_SEEN
                else -> DueStatus.PARTIALLY_PAID
            }
        } else {
            when {
                minimum != null && paidByDue.value > 0 && paidByDue >= minimum -> DueStatus.MINIMUM_PAID
                total == null && minimum == null && paid.value > 0 -> DueStatus.PAYMENT_SEEN
                else -> DueStatus.OVERDUE
            }
        }
    }
}
