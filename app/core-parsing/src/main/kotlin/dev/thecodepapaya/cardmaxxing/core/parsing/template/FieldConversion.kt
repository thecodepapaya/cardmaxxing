package dev.thecodepapaya.cardmaxxing.core.parsing.template

import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime

/** A converted field value (template-format.md 7.1). */
sealed interface FieldValue {
    /** Hundredths of the currency unit (paise for INR). */
    data class Amount(val minor: Long) : FieldValue

    data class Integer(val value: Long) : FieldValue

    /** last4, account_suffix, ref, vpa, text and currency values. */
    data class Text(val value: String) : FieldValue

    data class Date(val value: LocalDate) : FieldValue

    data class Time(val value: LocalTime) : FieldValue

    /**
     * The section 8.3 JSON value, as a Kotlin value: Long for amounts and integers,
     * String otherwise ("YYYY-MM-DD", "HH:MM:SS").
     */
    fun jsonValue(): Any = when (this) {
        is Amount -> minor
        is Integer -> value
        is Text -> value
        is Date -> value.toString()
        is Time -> DateTimeFormats.formatTime(value)
    }

    /** The value as the on-device LLM states it (template-format.md 8.4): the JSON value as a string. */
    fun asClaimString(): String = jsonValue().toString()
}

/** Outcome of converting one raw capture. */
sealed interface Conversion {
    data class Value(val value: FieldValue) : Conversion

    /** Text that is empty after trimming: the field has no value. */
    data object Absent : Conversion

    data class Failed(val reason: String) : Conversion
}

/**
 * Typed conversion of template-format.md 7.1, digit isolation, and the literal-presence check of 8.4.
 * Shared by the template engine and the on-device LLM guard, so both apply the same bar (D20).
 */
object FieldConversion {

    private val AMOUNT = Regex("^(?:[0-9]+|[0-9]{1,3}(?:,[0-9]{2,3})+)(?:\\.[0-9]{1,2})?$")
    private val CENTS = Regex("^\\.[0-9]{2}$")
    private val INTEGER = Regex("^(?:[0-9]+|[0-9]{1,3}(?:,[0-9]{2,3})+)$")
    private val LAST4 = Regex("^[0-9]{4,8}$")
    private val ACCOUNT_SUFFIX = Regex("^[0-9]{3,18}$")
    private val REF = Regex("^[A-Za-z0-9]{4,40}$")
    private val VPA = Regex("^[A-Za-z0-9][A-Za-z0-9._-]{0,255}@[A-Za-z][A-Za-z0-9.]{1,63}$")
    private val CURRENCY = Regex("^[A-Za-z]{3}$")
    private const val MAX_TEXT = 120

    private fun isAsciiDigit(c: Char) = c in '0'..'9'

    /** Types whose captured span must be digit-isolated. */
    fun needsIsolation(type: FieldType): Boolean =
        type == FieldType.AMOUNT || type == FieldType.INTEGER || type == FieldType.LAST4 || type == FieldType.ACCOUNT_SUFFIX

    /**
     * Digit isolation of 7.1 for the span [start, end) of [text]: the character before is not a digit, nor a '.' or ','
     * preceded by a digit; the character after is not a digit, nor a '.' or ',' followed by a digit.
     */
    fun isDigitIsolated(text: String, start: Int, end: Int): Boolean {
        if (start > 0) {
            val b = text[start - 1]
            if (isAsciiDigit(b)) return false
            if ((b == '.' || b == ',') && start >= 2 && isAsciiDigit(text[start - 2])) return false
        }
        if (end < text.length) {
            val a = text[end]
            if (isAsciiDigit(a)) return false
            if ((a == '.' || a == ',') && end + 1 < text.length && isAsciiDigit(text[end + 1])) return false
        }
        return true
    }

    /**
     * Converts [raw] (a non-empty substring of the canonical text) as a value of [type].
     * [format] is required for DATE and TIME; [receivedAt] drives year inference for year-less dates.
     * Digit isolation is the caller's job: it depends on the position of the span.
     */
    fun convert(type: FieldType, raw: String, format: String?, receivedAt: Instant): Conversion = when (type) {
        FieldType.AMOUNT -> amount(raw)?.let { Conversion.Value(FieldValue.Amount(it)) } ?: Conversion.Failed("bad amount")
        FieldType.INTEGER -> integer(raw)?.let { Conversion.Value(FieldValue.Integer(it)) } ?: Conversion.Failed("bad integer")
        FieldType.LAST4 -> last4(raw)?.let { Conversion.Value(FieldValue.Text(it)) } ?: Conversion.Failed("bad last4")
        FieldType.ACCOUNT_SUFFIX ->
            accountSuffix(raw)?.let { Conversion.Value(FieldValue.Text(it)) } ?: Conversion.Failed("bad account suffix")
        FieldType.REF -> if (REF.matches(raw)) Conversion.Value(FieldValue.Text(raw)) else Conversion.Failed("bad reference")
        FieldType.VPA -> if (VPA.matches(raw)) Conversion.Value(FieldValue.Text(asciiLower(raw))) else Conversion.Failed("bad vpa")
        FieldType.TEXT -> text(raw)
        FieldType.CURRENCY -> currency(raw)?.let { Conversion.Value(FieldValue.Text(it)) } ?: Conversion.Failed("bad currency")
        FieldType.DATE -> {
            val f = format ?: return Conversion.Failed("date without format")
            DateTimeFormats.parseDate(raw, f, receivedAt)?.let { Conversion.Value(FieldValue.Date(it)) }
                ?: Conversion.Failed("bad date")
        }
        FieldType.TIME -> {
            val f = format ?: return Conversion.Failed("time without format")
            DateTimeFormats.parseTime(raw, f)?.let { Conversion.Value(FieldValue.Time(it)) } ?: Conversion.Failed("bad time")
        }
    }

    /** Amount in hundredths: integer part x 100 plus the fraction, one fraction digit meaning tens. */
    fun amount(raw: String): Long? {
        if (!AMOUNT.matches(raw)) return null
        val dot = raw.indexOf('.')
        val intPart = (if (dot < 0) raw else raw.substring(0, dot)).replace(",", "")
        if (intPart.length > 13) return null
        val frac = if (dot < 0) "" else raw.substring(dot + 1)
        val fracValue = when (frac.length) {
            0 -> 0L
            1 -> (frac[0] - '0') * 10L
            else -> frac.toLong()
        }
        return intPart.toLong() * 100 + fracValue
    }

    /**
     * An amount as the structural extractor and the model claim it (8.4): [amount], or cents with no digit before the point
     * (`.99`, 99 hundredths). A template's capture has no such form, which is why 7.1 does not either.
     */
    fun claimedAmount(raw: String): Long? = amount(raw) ?: if (CENTS.matches(raw)) raw.substring(1).toLong() else null

    /** The digits at [start] are the cents of a figure that begins at the point (" .99"), so they alone are no amount. In "Rs.99" they are. */
    private fun isAfterBarePoint(text: String, start: Int) =
        start >= 2 && text[start - 1] == '.' && text[start - 2] in " ₹$€£¥"

    /**
     * The card ending of a printed run of 4 to 8 digits: its last 4 ("91234" -> "1234"). Null for anything else.
     * [raw] must be the whole printed run; digit isolation of that run is the caller's job.
     */
    fun last4(raw: String): String? = if (LAST4.matches(raw)) raw.substring(raw.length - 4) else null

    /**
     * The account ending of a printed run of 3 to 18 digits: the run itself when it has 3 to 6 digits, else its
     * last 4 ("00012345" -> "2345"). Null for anything else. [raw] must be the whole printed run.
     */
    fun accountSuffix(raw: String): String? = when {
        !ACCOUNT_SUFFIX.matches(raw) -> null
        raw.length <= 6 -> raw
        else -> raw.substring(raw.length - 4)
    }

    fun integer(raw: String): Long? {
        if (!INTEGER.matches(raw)) return null
        val digits = raw.replace(",", "")
        if (digits.length > 15) return null
        return digits.toLong()
    }

    fun currency(raw: String): String? {
        val lower = asciiLower(raw)
        if (lower == "rs" || lower == "rs." || lower == "inr" || lower == "\u20B9") return "INR"
        return if (CURRENCY.matches(raw)) asciiUpper(raw) else null
    }

    private fun text(raw: String): Conversion {
        val trimmed = raw.trim(' ')
        if (trimmed.isEmpty()) return Conversion.Absent
        if (trimmed.codePointCount(0, trimmed.length) > MAX_TEXT) return Conversion.Failed("text longer than $MAX_TEXT")
        return Conversion.Value(FieldValue.Text(trimmed))
    }

    private fun asciiLower(s: String) = buildString(s.length) { for (c in s) append(if (c in 'A'..'Z') c + 32 else c) }
    private fun asciiUpper(s: String) = buildString(s.length) { for (c in s) append(if (c in 'a'..'z') c - 32 else c) }

    /**
     * Converts the capture at [start, end) of [canonicalText] for [field] with the full 7.1 rules,
     * digit isolation included. An empty span is [Conversion.Absent].
     */
    fun convertSpan(
        field: String,
        canonicalText: String,
        start: Int,
        end: Int,
        format: String?,
        receivedAt: Instant,
    ): Conversion {
        val type = FieldTypes.typeOf(field) ?: return Conversion.Failed("unknown field '$field'")
        if (start < 0 || end <= start) return Conversion.Absent
        if (needsIsolation(type) && !isDigitIsolated(canonicalText, start, end)) return Conversion.Failed("not digit-isolated")
        return convert(type, canonicalText.substring(start, end), format, receivedAt)
    }

    /**
     * The literal-presence rule of template-format.md 8.4 for one value claimed by the on-device LLM:
     * [raw] is non-empty and occurs in [canonicalText] (exact, case-sensitive); for numeric types at least one
     * occurrence is digit-isolated; and converting [raw] gives exactly [claimed] (compared as [FieldValue.asClaimString]).
     * For `card_last4` and `account_suffix`, [raw] is the whole printed run and [claimed] its conversion ("91234" and
     * "1234"); a [raw] that is only part of a longer digit run has no digit-isolated occurrence and is refused.
     * Returns the converted value when accepted, else null.
     */
    fun checkLiteral(
        field: String,
        raw: String,
        claimed: String,
        canonicalText: String,
        receivedAt: Instant,
        format: String? = null,
    ): FieldValue? {
        val type = FieldTypes.typeOf(field) ?: return null
        if (raw.isEmpty()) return null
        var idx = canonicalText.indexOf(raw)
        if (idx < 0) return null
        if (needsIsolation(type)) {
            var isolated = false
            while (idx >= 0) {
                if (isDigitIsolated(canonicalText, idx, idx + raw.length) && !(type == FieldType.AMOUNT && isAfterBarePoint(canonicalText, idx))) {
                    isolated = true
                    break
                }
                idx = canonicalText.indexOf(raw, idx + 1)
            }
            if (!isolated) return null
        }
        if (type == FieldType.AMOUNT) return claimedAmount(raw)?.let { FieldValue.Amount(it) }?.takeIf { it.asClaimString() == claimed }
        val formats: List<String?> = when {
            format != null -> listOf(format)
            type == FieldType.DATE -> COMMON_DATE_FORMATS
            type == FieldType.TIME -> COMMON_TIME_FORMATS
            else -> listOf(null)
        }
        for (f in formats) {
            val c = convert(type, raw, f, receivedAt)
            if (c is Conversion.Value && c.value.asClaimString() == claimed) return c.value
        }
        return null
    }

    /**
     * Formats tried, in order, for an LLM-claimed date or time when the caller has none. A value is accepted only if
     * one of them converts the raw substring to exactly the claimed value, so a wider list never weakens the rule.
     */
    val COMMON_DATE_FORMATS: List<String> = listOf(
        "yyyy-MM-dd", "dd-MM-yyyy", "dd-MM-yy", "dd/MM/yyyy", "dd/MM/yy", "dd.MM.yyyy", "dd.MM.yy",
        "dd-MMM-yyyy", "dd-MMM-yy", "dd MMM yyyy", "dd MMM yy", "ddMMMyyyy", "ddMMMyy", "dd MMM", "dd-MMM", "d MMM yyyy", "d MMM",
        "dd MMMM yyyy", "MMM dd, yyyy", "dd-MON-yy", "dd-MON-yyyy", "dd/MM", "dd-MM",
    )
    val COMMON_TIME_FORMATS: List<String> = listOf("HH:mm:ss", "HH:mm", "hh:mm a", "hh:mm:ss a", "HH.mm.ss", "h:mm a", "hh:mma", "h:mma")
}
