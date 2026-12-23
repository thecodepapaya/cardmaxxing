@file:UseSerializers(InstantIso::class, LocalDateIso::class)

package dev.thecodepapaya.cardmaxxing.core.model

import dev.thecodepapaya.cardmaxxing.core.model.serialization.InstantIso
import dev.thecodepapaya.cardmaxxing.core.model.serialization.LocalDateIso
import java.time.LocalDate
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.UseSerializers

/** Money in paise (1 rupee = 100 paise). Never a floating-point type. Serialised as a JSON integer. */
@Serializable
@JvmInline
value class Paise(val value: Long) : Comparable<Paise> {
    operator fun plus(other: Paise): Paise = Paise(value + other.value)
    operator fun minus(other: Paise): Paise = Paise(value - other.value)
    operator fun unaryMinus(): Paise = Paise(-value)
    override fun compareTo(other: Paise): Int = value.compareTo(other.value)

    companion object {
        val ZERO = Paise(0)
    }
}

@Serializable
@JvmInline
value class InstrumentId(val value: String)

/** "sms:<rawSmsId>:<index>" for events derived from an SMS, "manual:<uuid>" for manual entries. */
@Serializable
@JvmInline
value class EventId(val value: String)

/** Lower-case hex SHA-256 of "<senderKey>\n<receivedAt epoch millis>\n<body>". Stable across re-imports. */
@Serializable
@JvmInline
value class RawSmsId(val value: String)

/** Which parser produced a result, so history can be re-parsed when either part moves on (D21). */
@Serializable
data class ParserVersion(
    /** Version of the app's parsing code. Bumped when ParsePipeline or TemplateEngine behaviour changes. */
    val pipeline: Int,
    /** Template dataset version the phone held when it parsed (D52). */
    @SerialName("template_set") val templateSet: Long,
)

/** An inclusive range of India dates. */
@Serializable
data class DateWindow(val start: LocalDate, val end: LocalDate) {
    init {
        require(!end.isBefore(start)) { "end before start" }
    }

    operator fun contains(date: LocalDate): Boolean = !date.isBefore(start) && !date.isAfter(end)
}

/** Shared by catalog rules, events and entitlements. Declaration order is the order of totals. */
@Serializable
enum class BenefitType {
    @SerialName("domestic_airport_lounge") DOMESTIC_AIRPORT_LOUNGE,
    @SerialName("international_airport_lounge") INTERNATIONAL_AIRPORT_LOUNGE,
    @SerialName("railway_lounge") RAILWAY_LOUNGE,
    @SerialName("milestone_reward") MILESTONE_REWARD,
    @SerialName("fee_waiver") FEE_WAIVER,
    @SerialName("reward_rate") REWARD_RATE,
    @SerialName("cashback") CASHBACK,
    @SerialName("fuel_surcharge_waiver") FUEL_SURCHARGE_WAIVER,
    @SerialName("welcome_benefit") WELCOME_BENEFIT,
    @SerialName("other") OTHER,
}
