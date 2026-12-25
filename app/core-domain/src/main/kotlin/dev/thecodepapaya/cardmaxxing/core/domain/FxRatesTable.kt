package dev.thecodepapaya.cardmaxxing.core.domain

import dev.thecodepapaya.cardmaxxing.core.model.serialization.StrictJson
import dev.thecodepapaya.cardmaxxing.core.model.serialization.StrictJson.requireAscending
import dev.thecodepapaya.cardmaxxing.core.ports.FxRate
import dev.thecodepapaya.cardmaxxing.core.ports.FxRates
import java.time.LocalDate
import java.time.format.DateTimeParseException
import java.util.TreeMap
import kotlinx.serialization.Serializable

/**
 * The data-pack part `fx_rates` (data-pack.md section 15): one reference rate a day and currency, to the rupee. The whole
 * public table is on the phone, so nobody is asked about a payment.
 *
 * There is no rate for a weekend or a bank holiday: [latest] takes the newest earlier one, at most [MAX_AGE_DAYS] days old.
 */
class FxRatesTable private constructor(private val byCurrency: Map<String, TreeMap<LocalDate, Long>>) : FxRates {
    override fun latest(currency: String, onOrBefore: LocalDate): FxRate? =
        byCurrency[currency]?.floorEntry(onOrBefore)
            ?.takeIf { (day, _) -> !day.isBefore(onOrBefore.minusDays(MAX_AGE_DAYS)) }
            ?.let { (day, micros) -> FxRate(micros, day) }

    @Serializable
    private data class Part(val currencies: List<String>, val days: List<Day>, val format: Int, val source: String)

    @Serializable
    private data class Day(val date: String, val rates: List<Long?>)

    companion object {
        /** The source is silent for five days at most (Easter); two more for a table that is a day or two behind. */
        const val MAX_AGE_DAYS = 7L
        private const val FORMAT = 1

        /** The European Central Bank, which the app names beside every estimate. */
        private const val SOURCE = "ecb"

        /** Above any currency's worth, so an estimate always fits: a million rupees for one unit. */
        private const val MAX_MICROS = 1_000_000_000_000L
        private val CODE = Regex("[A-Z]{3}")
        private val DAY = Regex("(?!0000)[0-9]{4}-[0-9]{2}-[0-9]{2}")

        /** Throws [IllegalArgumentException] for a part that breaks any rule of data-pack.md section 15. */
        fun parse(bytes: ByteArray): FxRatesTable {
            val part = StrictJson.decode(Part.serializer(), bytes)
            require(part.format == FORMAT && part.source == SOURCE) { "fx_rates: unknown format or source" }
            require(part.currencies.isNotEmpty() && part.days.isNotEmpty()) { "fx_rates: empty" }
            require(part.currencies.all { CODE.matches(it) && it != "INR" }) { "fx_rates: a currency" }
            requireAscending(part.currencies, "fx_rates: currencies")
            requireAscending(part.days.map { it.date }, "fx_rates: days")
            val byCurrency = part.currencies.associateWith { TreeMap<LocalDate, Long>() }
            for (row in part.days) {
                require(DAY.matches(row.date) && row.rates.size == part.currencies.size) { "fx_rates: a day" }
                val day = try {
                    LocalDate.parse(row.date)
                } catch (e: DateTimeParseException) {
                    throw IllegalArgumentException("fx_rates: a day", e)
                }
                part.currencies.forEachIndexed { i, currency ->
                    val rate = row.rates[i] ?: return@forEachIndexed
                    require(rate in 1..MAX_MICROS) { "fx_rates: a rate" }
                    byCurrency.getValue(currency)[day] = rate
                }
            }
            return FxRatesTable(byCurrency)
        }
    }
}
