package dev.thecodepapaya.cardmaxxing.core.domain

import dev.thecodepapaya.cardmaxxing.core.model.BalanceReading
import dev.thecodepapaya.cardmaxxing.core.model.BalanceUpdate
import dev.thecodepapaya.cardmaxxing.core.model.DateWindow
import dev.thecodepapaya.cardmaxxing.core.model.Event
import dev.thecodepapaya.cardmaxxing.core.model.EventSource
import dev.thecodepapaya.cardmaxxing.core.model.OwnTransfer
import dev.thecodepapaya.cardmaxxing.core.model.Paise
import dev.thecodepapaya.cardmaxxing.core.model.PaymentReceived
import dev.thecodepapaya.cardmaxxing.core.model.Refund
import dev.thecodepapaya.cardmaxxing.core.model.Spend
import dev.thecodepapaya.cardmaxxing.core.model.serialization.indiaDate
import java.time.LocalDate
import java.time.YearMonth
import java.time.temporal.ChronoUnit
import kotlin.math.min

/**
 * Ledger order everywhere: when it happened, then when its message arrived, then the id (phone-data-model 8.2). The id is a
 * hash and says nothing about time; it only makes the order total.
 */
val EVENT_ORDER: Comparator<Event> = compareBy({ it.occurredAt }, { (it.source as? EventSource.Sms)?.receivedAt }, { it.id.value })

/** India date of an event. */
internal val Event.date: LocalDate get() = occurredAt.indiaDate()

/** The balance figure an event carries, of any kind, if any (phone-data-model 8.2, Readings). */
internal val Event.reading: BalanceReading?
    get() = when (this) {
        is BalanceUpdate -> reading
        is Spend -> balanceAfter
        is Refund -> balanceAfter
        is PaymentReceived -> balanceAfter
        is OwnTransfer -> balanceAfter
        else -> null
    }

internal fun sumPaise(values: Iterable<Paise>): Paise = Paise(values.sumOf { it.value })

internal fun maxZero(p: Paise): Paise = if (p.value < 0) Paise.ZERO else p

internal fun daysBetween(from: LocalDate, to: LocalDate): Long = ChronoUnit.DAYS.between(from, to)

/** Date arithmetic for statement days and anniversaries, with month-end clamping. */
object DomainDates {
    /** `day` in the given month, or the month's last day when the month is shorter (catalog-schema 4.3 clamp). */
    fun clamp(month: YearMonth, day: Int): LocalDate {
        require(day in 1..31) { "day must be 1..31" }
        return month.atDay(min(day, month.lengthOfMonth()))
    }

    fun clamp(year: Int, month: Int, day: Int): LocalDate = clamp(YearMonth.of(year, month), day)

    /**
     * The statement cycle containing [date] for statement day [statementDay] (catalog-schema 4.3): a cycle ends on its
     * statement date, inclusive, and starts the day after the previous statement date.
     */
    fun statementCycle(date: LocalDate, statementDay: Int): DateWindow {
        val ym = YearMonth.from(date)
        val s = clamp(ym, statementDay)
        return if (!date.isAfter(s)) {
            DateWindow(clamp(ym.minusMonths(1), statementDay).plusDays(1), s)
        } else {
            DateWindow(s.plusDays(1), clamp(ym.plusMonths(1), statementDay))
        }
    }

    /** The statement date on or after [date]. */
    fun nextStatementDate(date: LocalDate, statementDay: Int): LocalDate = statementCycle(date, statementDay).end

    /** The latest statement date on or before [date]. */
    fun lastStatementDateOnOrBefore(date: LocalDate, statementDay: Int): LocalDate {
        val thisMonth = clamp(YearMonth.from(date), statementDay)
        return if (!thisMonth.isAfter(date)) thisMonth else clamp(YearMonth.from(date).minusMonths(1), statementDay)
    }

    /** The anniversary of [since] in [year], clamped (29 Feb becomes 28 Feb in a common year). */
    fun anniversaryIn(year: Int, since: LocalDate): LocalDate = clamp(year, since.monthValue, since.dayOfMonth)

    /** The first anniversary of [since] on or after [date]. */
    fun nextAnniversary(date: LocalDate, since: LocalDate): LocalDate {
        val a = anniversaryIn(date.year, since)
        return if (!a.isBefore(date)) a else anniversaryIn(date.year + 1, since)
    }

    /** The card year containing [date] (catalog-schema 4.3, card_anniversary_year). */
    fun cardYear(date: LocalDate, since: LocalDate): DateWindow {
        val a = anniversaryIn(date.year, since)
        val start = if (!date.isBefore(a)) a else anniversaryIn(date.year - 1, since)
        val end = anniversaryIn(start.year + 1, since).minusDays(1)
        return DateWindow(start, end)
    }
}
