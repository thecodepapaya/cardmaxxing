package dev.thecodepapaya.cardmaxxing.core.domain

import dev.thecodepapaya.cardmaxxing.core.model.BalanceKind
import dev.thecodepapaya.cardmaxxing.core.model.BalanceReading
import dev.thecodepapaya.cardmaxxing.core.model.BalanceUpdate
import dev.thecodepapaya.cardmaxxing.core.model.DueReminder
import dev.thecodepapaya.cardmaxxing.core.model.EmiConversion
import dev.thecodepapaya.cardmaxxing.core.model.EventId
import dev.thecodepapaya.cardmaxxing.core.model.EventSource
import dev.thecodepapaya.cardmaxxing.core.model.FeeCharged
import dev.thecodepapaya.cardmaxxing.core.model.FeeKind
import dev.thecodepapaya.cardmaxxing.core.model.ForeignAmount
import dev.thecodepapaya.cardmaxxing.core.model.Instrument
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentId
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentKind
import dev.thecodepapaya.cardmaxxing.core.model.Paise
import dev.thecodepapaya.cardmaxxing.core.model.PaymentReceived
import dev.thecodepapaya.cardmaxxing.core.model.Rail
import dev.thecodepapaya.cardmaxxing.core.model.Refund
import dev.thecodepapaya.cardmaxxing.core.model.Spend
import dev.thecodepapaya.cardmaxxing.core.model.StatementGenerated
import dev.thecodepapaya.cardmaxxing.core.model.catalog.Issuer
import dev.thecodepapaya.cardmaxxing.core.model.serialization.INDIA
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime

/**
 * Synthetic, anonymised test data only. Instruments, amounts and merchants are invented.
 *
 * Events built without an explicit id get "<prefix>-<n>" from a counter that [ResetTestIds] sets back to zero before
 * each test instance is constructed, so generated ids (and the (occurredAt, id) tie-break order they imply) do not
 * depend on which tests ran earlier. Tests that assert on tie-breaking still pass explicit ids.
 */
object TestData {
    val CARD = InstrumentId("card-cc-1")
    val CARD2 = InstrumentId("card-cc-2")
    val BANK = InstrumentId("acct-1")
    val DEBIT = InstrumentId("card-dc-1")

    private var seq = 0

    internal fun resetIds() {
        seq = 0
    }

    private fun nextId(prefix: String) = EventId("%s-%05d".format(prefix, seq++))

    fun rupees(r: Long) = Paise(r * 100)

    fun at(date: String, time: String = "12:00"): Instant =
        LocalDate.parse(date).atTime(LocalTime.parse(time)).atZone(INDIA).toInstant()

    fun instrument(
        id: InstrumentId,
        kind: InstrumentKind = InstrumentKind.CREDIT_CARD,
        last4: String = "1234",
        override: Int? = null,
        cardSince: LocalDate? = null,
        archived: Boolean = false,
    ) = Instrument(
        id = id,
        kind = kind,
        issuerId = "issuer-test",
        last4 = last4,
        productId = null,
        nickname = null,
        discoveredAt = at("2024-01-01"),
        discoveredFrom = null,
        cardSince = cardSince,
        statementDayOverride = override,
        archived = archived,
    )

    fun issuer(grace: Int?) = Issuer(
        id = "issuer-test",
        name = "Testbank Limited",
        shortName = "Testbank",
        typicalGraceDays = grace,
        citations = emptyList(),
    )

    fun spend(
        on: InstrumentId,
        date: String,
        amount: Paise,
        rail: Rail = Rail.CARD,
        time: String = "12:00",
        id: String? = null,
        upiRef: String? = null,
        category: String? = null,
        merchantKey: String? = "fake mart",
        balanceAfter: BalanceReading? = null,
        foreign: ForeignAmount? = null,
    ) = Spend(
        id = id?.let(::EventId) ?: nextId("spend"),
        instrumentId = on,
        occurredAt = at(date, time),
        source = EventSource.Manual,
        amount = amount,
        rail = rail,
        merchantRaw = merchantKey?.uppercase(),
        merchantKey = merchantKey,
        category = category,
        upiRef = upiRef,
        balanceAfter = balanceAfter,
        foreign = foreign,
        international = foreign != null,
    )

    fun refund(
        on: InstrumentId,
        date: String,
        amount: Paise,
        rail: Rail = Rail.CARD,
        time: String = "12:00",
        id: String? = null,
        upiRef: String? = null,
        category: String? = null,
        reversal: Boolean = false,
        original: String? = null,
        balanceAfter: BalanceReading? = null,
        foreign: ForeignAmount? = null,
    ) = Refund(
        id = id?.let(::EventId) ?: nextId("refund"),
        instrumentId = on,
        occurredAt = at(date, time),
        source = EventSource.Manual,
        amount = amount,
        rail = rail,
        merchantRaw = null,
        merchantKey = "fake mart",
        category = category,
        upiRef = upiRef,
        originalEventId = original?.let(::EventId),
        isReversal = reversal,
        balanceAfter = balanceAfter,
        foreign = foreign,
        international = foreign != null,
    )

    fun payment(on: InstrumentId, date: String, amount: Paise, time: String = "12:00", id: String? = null, balanceAfter: BalanceReading? = null) =
        PaymentReceived(
            id = id?.let(::EventId) ?: nextId("pay"),
            instrumentId = on,
            occurredAt = at(date, time),
            source = EventSource.Manual,
            amount = amount,
            rail = Rail.OTHER,
            balanceAfter = balanceAfter,
        )

    fun fee(on: InstrumentId, date: String, amount: Paise, kind: FeeKind = FeeKind.ANNUAL, id: String? = null) = FeeCharged(
        id = id?.let(::EventId) ?: nextId("fee"),
        instrumentId = on,
        occurredAt = at(date),
        source = EventSource.Manual,
        amount = amount,
        feeKind = kind,
    )

    fun balance(on: InstrumentId, date: String, kind: BalanceKind, amount: Paise, time: String = "12:00", id: String? = null) = BalanceUpdate(
        id = id?.let(::EventId) ?: nextId("bal"),
        instrumentId = on,
        occurredAt = at(date, time),
        source = EventSource.Manual,
        reading = BalanceReading(kind, amount),
    )

    fun statement(
        on: InstrumentId,
        arrived: String,
        statementDate: String? = null,
        due: String? = null,
        total: Paise? = null,
        minimum: Paise? = null,
        time: String = "09:00",
        id: String? = null,
    ) = StatementGenerated(
        id = id?.let(::EventId) ?: nextId("stmt"),
        instrumentId = on,
        occurredAt = at(arrived, time),
        source = EventSource.Manual,
        statementDate = statementDate?.let(LocalDate::parse),
        totalDue = total,
        minimumDue = minimum,
        dueDate = due?.let(LocalDate::parse),
    )

    fun reminder(on: InstrumentId, arrived: String, due: String?, total: Paise? = null, minimum: Paise? = null, id: String? = null) = DueReminder(
        id = id?.let(::EventId) ?: nextId("rem"),
        instrumentId = on,
        occurredAt = at(arrived, "10:00"),
        source = EventSource.Manual,
        dueDate = due?.let(LocalDate::parse),
        totalDue = total,
        minimumDue = minimum,
    )

    fun emi(on: InstrumentId, date: String, amount: Paise, tenure: Int?, original: String?, id: String? = null) = EmiConversion(
        id = id?.let(::EventId) ?: nextId("emi"),
        instrumentId = on,
        occurredAt = at(date),
        source = EventSource.Manual,
        amount = amount,
        tenureMonths = tenure,
        originalEventId = original?.let(::EventId),
    )

    fun d(s: String): LocalDate = LocalDate.parse(s)
}
