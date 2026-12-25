package dev.thecodepapaya.cardmaxxing.ui.format

import dev.thecodepapaya.cardmaxxing.core.model.Paise
import kotlin.math.abs

/**
 * A formatted amount split for typography: `≈ -₹1,02,000.50` becomes prefix `≈ `, sign `-`, symbol `₹`,
 * whole `1,02,000`, fraction `.50`. The design system draws the symbol and fraction smaller than the whole part.
 * For another currency the symbol is its code and the space after it (`USD `). Pure Kotlin so it is unit-testable.
 */
data class MoneyParts(val prefix: String, val sign: String, val symbol: String, val whole: String, val fraction: String) {
    val text: String get() = prefix + sign + symbol + whole + fraction

    companion object {
        private val pattern = Regex("""^(≈\s?)?([+\-−]?)(₹|[A-Z]{3} )(\d[\d,]*)(\.\d{1,2})?$""")

        /** Splits [text] as produced by [Format.money] (optionally with `≈ ` or `+`), or null if it is not an amount. */
        fun parse(text: String): MoneyParts? {
            val m = pattern.matchEntire(text.trim()) ?: return null
            val (prefix, sign, symbol, whole, fraction) = m.destructured
            return MoneyParts(prefix, sign, symbol, whole, fraction)
        }
    }
}

/** Compact Indian amounts for tight places (axis labels, chips): `₹950`, `₹12.5K`, `₹1.02L`, `₹3.4Cr`. */
fun Format.moneyCompact(p: Paise): String {
    val rupees = abs(p.value) / 100.0
    val sign = if (p.value < 0) "-" else ""
    fun trim(v: Double, digits: Int): String {
        val s = "%.${digits}f".format(java.util.Locale.ENGLISH, v)
        return if (s.contains('.')) s.trimEnd('0').trimEnd('.') else s
    }
    val body = when {
        rupees >= 1_00_00_000 -> trim(rupees / 1_00_00_000, 2) + "Cr"
        rupees >= 1_00_000 -> trim(rupees / 1_00_000, 2) + "L"
        rupees >= 10_000 -> trim(rupees / 1_000, 1) + "K"
        else -> Format.indianGrouping(rupees.toLong())
    }
    return "$sign₹$body"
}
