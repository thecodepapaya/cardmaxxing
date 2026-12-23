package dev.thecodepapaya.cardmaxxing.core.parsing.template

import java.time.DateTimeException
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit

/**
 * Date and time formats of template-format.md 7.2 and 7.3: tokenising, the T08 format rules, strict parsing,
 * year inference, and rendering (used by the rehydration check of 9.3).
 */
object DateTimeFormats {

    /** India Standard Time, fixed offset, as section 7.2 requires for year inference. */
    val IST: ZoneOffset = ZoneOffset.ofHoursMinutes(5, 30)

    private val MONTH_NAMES = listOf(
        "January", "February", "March", "April", "May", "June",
        "July", "August", "September", "October", "November", "December",
    )

    // -------------------------------------------------------------------------------------------- date

    internal enum class DateToken(val text: String) {
        MONTH_UPPER("MONTH"), MONTH_FULL("MMMM"), YEAR4("yyyy"), MON_TITLE("MMM"), MON_UPPER("MON"), MON_LOWER("mon"),
        DAY2("dd"), MONTH2("MM"), YEAR2("yy"), DAY1("d"), MONTH1("M");

        val isDay get() = this == DAY1 || this == DAY2
        val isMonth get() = this == MONTH_UPPER || this == MONTH_FULL || this == MON_TITLE || this == MON_UPPER ||
            this == MON_LOWER || this == MONTH2 || this == MONTH1
        val isYear get() = this == YEAR4 || this == YEAR2
        val isNumeric get() = this == DAY1 || this == DAY2 || this == MONTH1 || this == MONTH2 || this == YEAR2 || this == YEAR4
    }

    /** Either a token or a literal character. */
    internal sealed interface Part<T> {
        data class Tok<T>(val token: T) : Part<T>
        data class Literal<T>(val ch: Char) : Part<T>
    }

    private const val DATE_LITERALS = " -/.,'"
    private const val TIME_LITERALS = ":. "

    internal fun tokeniseDate(format: String): List<Part<DateToken>>? {
        val out = mutableListOf<Part<DateToken>>()
        var i = 0
        outer@ while (i < format.length) {
            for (t in DateToken.entries) {
                if (format.startsWith(t.text, i)) {
                    out += Part.Tok(t)
                    i += t.text.length
                    continue@outer
                }
            }
            val c = format[i]
            if (DATE_LITERALS.indexOf(c) < 0) return null
            out += Part.Literal(c)
            i++
        }
        return out
    }

    /** Rule T08 for a date format. Null when valid, else the reason. */
    fun dateFormatError(format: String): String? {
        if (format.isEmpty()) return "empty date format"
        val parts = tokeniseDate(format) ?: return "unknown character in date format '$format'"
        val tokens = parts.filterIsInstance<Part.Tok<DateToken>>().map { it.token }
        if (tokens.count { it.isDay } != 1) return "date format needs exactly one day token"
        if (tokens.count { it.isMonth } != 1) return "date format needs exactly one month token"
        if (tokens.count { it.isYear } > 1) return "date format has more than one year token"
        for (k in 0 until parts.size - 1) {
            val a = parts[k]
            val b = parts[k + 1]
            if (a is Part.Tok && (a.token == DateToken.DAY1 || a.token == DateToken.MONTH1) && b is Part.Tok && b.token.isNumeric) {
                return "'${a.token.text}' followed directly by a numeric token"
            }
        }
        return null
    }

    /**
     * Parses [raw] with a (valid) date format. Without a year token the year is inferred from [receivedAt]
     * (nearest of R.year-1, R.year, R.year+1 to R, the India date; ties to the earlier). Null on failure.
     */
    fun parseDate(raw: String, format: String, receivedAt: Instant): LocalDate? {
        if (dateFormatError(format) != null) return null
        val parts = tokeniseDate(format) ?: return null
        var i = 0
        var day = -1
        var month = -1
        var year = -1
        for (p in parts) {
            when (p) {
                is Part.Literal -> {
                    if (i >= raw.length || raw[i] != p.ch) return null
                    i++
                }
                is Part.Tok -> when (p.token) {
                    DateToken.DAY2 -> {
                        val v = fixedDigits(raw, i, 2) ?: return null
                        if (v !in 1..31) return null
                        day = v; i += 2
                    }
                    DateToken.DAY1 -> {
                        val (v, len) = flexDigits(raw, i) ?: return null
                        if (v !in 1..31) return null
                        day = v; i += len
                    }
                    DateToken.MONTH2 -> {
                        val v = fixedDigits(raw, i, 2) ?: return null
                        if (v !in 1..12) return null
                        month = v; i += 2
                    }
                    DateToken.MONTH1 -> {
                        val (v, len) = flexDigits(raw, i) ?: return null
                        if (v !in 1..12) return null
                        month = v; i += len
                    }
                    DateToken.YEAR2 -> {
                        val v = fixedDigits(raw, i, 2) ?: return null
                        year = 2000 + v; i += 2
                    }
                    DateToken.YEAR4 -> {
                        val v = fixedDigits(raw, i, 4) ?: return null
                        year = v; i += 4
                    }
                    DateToken.MON_TITLE, DateToken.MON_UPPER, DateToken.MON_LOWER -> {
                        if (i + 3 > raw.length) return null
                        val s = raw.substring(i, i + 3)
                        if (!s.all { it in 'a'..'z' || it in 'A'..'Z' }) return null
                        val idx = MONTH_NAMES.indexOfFirst { it.substring(0, 3).equals(s, ignoreCase = true) }
                        if (idx < 0) return null
                        month = idx + 1; i += 3
                    }
                    DateToken.MONTH_FULL, DateToken.MONTH_UPPER -> {
                        val idx = MONTH_NAMES.indexOfFirst { raw.regionMatches(i, it, 0, it.length, ignoreCase = true) }
                        if (idx < 0) return null
                        month = idx + 1; i += MONTH_NAMES[idx].length
                    }
                }
            }
        }
        if (i != raw.length || day < 0 || month < 0) return null
        if (year >= 0) return dateOrNull(year, month, day)
        val r = receivedAt.atOffset(IST).toLocalDate()
        return listOf(r.year - 1, r.year, r.year + 1)
            .mapNotNull { dateOrNull(it, month, day) }
            .minWithOrNull(compareBy<LocalDate> { Math.abs(ChronoUnit.DAYS.between(r, it)) }.thenBy { it })
    }

    /** Renders [date] with a (valid) date format, per the last column of the 7.2 table. */
    fun renderDate(date: LocalDate, format: String): String {
        val parts = requireNotNull(tokeniseDate(format)) { "bad date format '$format'" }
        val name = MONTH_NAMES[date.monthValue - 1]
        val sb = StringBuilder()
        for (p in parts) {
            when (p) {
                is Part.Literal -> sb.append(p.ch)
                is Part.Tok -> sb.append(
                    when (p.token) {
                        DateToken.DAY2 -> pad(date.dayOfMonth, 2)
                        DateToken.DAY1 -> date.dayOfMonth.toString()
                        DateToken.MONTH2 -> pad(date.monthValue, 2)
                        DateToken.MONTH1 -> date.monthValue.toString()
                        DateToken.YEAR2 -> pad(date.year % 100, 2)
                        DateToken.YEAR4 -> pad(date.year, 4)
                        DateToken.MON_TITLE -> name.substring(0, 3)
                        DateToken.MON_UPPER -> name.substring(0, 3).uppercase()
                        DateToken.MON_LOWER -> name.substring(0, 3).lowercase()
                        DateToken.MONTH_FULL -> name
                        DateToken.MONTH_UPPER -> name.uppercase()
                    },
                )
            }
        }
        return sb.toString()
    }

    // -------------------------------------------------------------------------------------------- time

    internal enum class TimeToken(val text: String) {
        HH("HH"), HH12("hh"), MM("mm"), SS("ss"), H("H"), H12("h"), A("a");

        val isHour get() = this == HH || this == HH12 || this == H || this == H12
        val isNumeric get() = this != A
    }

    internal fun tokeniseTime(format: String): List<Part<TimeToken>>? {
        val out = mutableListOf<Part<TimeToken>>()
        var i = 0
        outer@ while (i < format.length) {
            for (t in TimeToken.entries) {
                if (format.startsWith(t.text, i)) {
                    out += Part.Tok(t)
                    i += t.text.length
                    continue@outer
                }
            }
            val c = format[i]
            if (TIME_LITERALS.indexOf(c) < 0) return null
            out += Part.Literal(c)
            i++
        }
        return out
    }

    /** Rule T08 for a time format. Null when valid, else the reason. */
    fun timeFormatError(format: String): String? {
        if (format.isEmpty()) return "empty time format"
        val parts = tokeniseTime(format) ?: return "unknown character in time format '$format'"
        val tokens = parts.filterIsInstance<Part.Tok<TimeToken>>().map { it.token }
        val hours = tokens.filter { it.isHour }
        if (hours.size != 1) return "time format needs exactly one hour token"
        if (tokens.count { it == TimeToken.MM } != 1) return "time format needs exactly one 'mm'"
        if (tokens.count { it == TimeToken.SS } > 1) return "time format has more than one 'ss'"
        val twelve = hours[0] == TimeToken.H12 || hours[0] == TimeToken.HH12
        val aCount = tokens.count { it == TimeToken.A }
        if (twelve && aCount != 1) return "12-hour format needs exactly one 'a'"
        if (!twelve && aCount != 0) return "'a' only with a 12-hour token"
        for (k in 0 until parts.size - 1) {
            val a = parts[k]
            val b = parts[k + 1]
            if (a is Part.Tok && (a.token == TimeToken.H || a.token == TimeToken.H12) && b is Part.Tok && b.token.isNumeric) {
                return "'${a.token.text}' followed directly by a numeric token"
            }
        }
        return null
    }

    /** Parses [raw] with a (valid) time format. Null on failure. */
    fun parseTime(raw: String, format: String): LocalTime? {
        if (timeFormatError(format) != null) return null
        val parts = tokeniseTime(format) ?: return null
        var i = 0
        var hour = -1
        var twelve = false
        var pm: Boolean? = null
        var minute = -1
        var second = 0
        for (p in parts) {
            when (p) {
                is Part.Literal -> {
                    if (i >= raw.length || raw[i] != p.ch) return null
                    i++
                }
                is Part.Tok -> when (p.token) {
                    TimeToken.HH -> {
                        val v = fixedDigits(raw, i, 2) ?: return null
                        if (v !in 0..23) return null
                        hour = v; i += 2
                    }
                    TimeToken.H -> {
                        val (v, len) = flexDigits(raw, i) ?: return null
                        if (v !in 0..23) return null
                        hour = v; i += len
                    }
                    TimeToken.HH12 -> {
                        val v = fixedDigits(raw, i, 2) ?: return null
                        if (v !in 1..12) return null
                        hour = v; twelve = true; i += 2
                    }
                    TimeToken.H12 -> {
                        val (v, len) = flexDigits(raw, i) ?: return null
                        if (v !in 1..12) return null
                        hour = v; twelve = true; i += len
                    }
                    TimeToken.MM -> {
                        val v = fixedDigits(raw, i, 2) ?: return null
                        if (v !in 0..59) return null
                        minute = v; i += 2
                    }
                    TimeToken.SS -> {
                        val v = fixedDigits(raw, i, 2) ?: return null
                        if (v !in 0..59) return null
                        second = v; i += 2
                    }
                    TimeToken.A -> {
                        if (i + 2 > raw.length) return null
                        val s = raw.substring(i, i + 2)
                        pm = when {
                            s.equals("AM", ignoreCase = true) -> false
                            s.equals("PM", ignoreCase = true) -> true
                            else -> return null
                        }
                        i += 2
                    }
                }
            }
        }
        if (i != raw.length || hour < 0 || minute < 0) return null
        if (twelve) {
            val isPm = pm ?: return null
            hour = (hour % 12) + if (isPm) 12 else 0
        }
        return LocalTime.of(hour, minute, second)
    }

    /** Renders [time] with a (valid) time format: HH hh mm ss zero-padded, H h unpadded, a as AM or PM. */
    fun renderTime(time: LocalTime, format: String): String {
        val parts = requireNotNull(tokeniseTime(format)) { "bad time format '$format'" }
        val h12 = if (time.hour % 12 == 0) 12 else time.hour % 12
        val sb = StringBuilder()
        for (p in parts) {
            when (p) {
                is Part.Literal -> sb.append(p.ch)
                is Part.Tok -> sb.append(
                    when (p.token) {
                        TimeToken.HH -> pad(time.hour, 2)
                        TimeToken.H -> time.hour.toString()
                        TimeToken.HH12 -> pad(h12, 2)
                        TimeToken.H12 -> h12.toString()
                        TimeToken.MM -> pad(time.minute, 2)
                        TimeToken.SS -> pad(time.second, 2)
                        TimeToken.A -> if (time.hour < 12) "AM" else "PM"
                    },
                )
            }
        }
        return sb.toString()
    }

    /** "HH:MM:SS", always with seconds. */
    fun formatTime(time: LocalTime): String = "${pad(time.hour, 2)}:${pad(time.minute, 2)}:${pad(time.second, 2)}"

    // -------------------------------------------------------------------------------------------- helpers

    private fun isDigit(c: Char) = c in '0'..'9'

    /** Zero-padded ASCII decimal, independent of the default locale. */
    private fun pad(v: Int, width: Int): String = v.toString().padStart(width, '0')

    private fun fixedDigits(s: String, at: Int, n: Int): Int? {
        if (at + n > s.length) return null
        var v = 0
        for (k in at until at + n) {
            if (!isDigit(s[k])) return null
            v = v * 10 + (s[k] - '0')
        }
        return v
    }

    /** One or two digits: two when two digits follow, otherwise one. */
    private fun flexDigits(s: String, at: Int): Pair<Int, Int>? {
        if (at >= s.length || !isDigit(s[at])) return null
        return if (at + 1 < s.length && isDigit(s[at + 1])) {
            ((s[at] - '0') * 10 + (s[at + 1] - '0')) to 2
        } else {
            (s[at] - '0') to 1
        }
    }

    private fun dateOrNull(y: Int, m: Int, d: Int): LocalDate? =
        try {
            LocalDate.of(y, m, d)
        } catch (_: DateTimeException) {
            null
        }
}
