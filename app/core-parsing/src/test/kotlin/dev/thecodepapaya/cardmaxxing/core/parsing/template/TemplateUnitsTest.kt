package dev.thecodepapaya.cardmaxxing.core.parsing.template

import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource

/** Normalisation, regex dialect, typed conversion and formats (template-format.md sections 5 to 8). */
class TemplateUnitsTest {

    private val received: Instant = Instant.parse("2026-12-21T09:00:00Z")

    // ------------------------------------------------------------------------------------------ 5.1, 5.2

    @ParameterizedTest
    @CsvSource(
        "AD-HDFCBK-S, HDFCBK",
        "VM-ICICIT, ICICIT",
        "jd-axisbk-t, AXISBK",
        "' AX-SBIINB-G ', SBIINB",
        "HDFCBK, HDFCBK",
        "VK-AUBANK-P, AUBANK",
    )
    fun `sender ids normalise`(raw: String, expected: String) {
        assertEquals(expected, Normalization.senderId(raw))
    }

    @ParameterizedTest
    @ValueSource(strings = ["+919000000001", "A", "AD-S", "HDFC BANK", "AD-HDFCBANKLONGSENDERNAME1-S"])
    fun `invalid senders`(raw: String) {
        assertNull(Normalization.senderId(raw))
    }

    @Test
    fun `canonical text collapses every W run and trims once`() {
        assertEquals("a b c d", Normalization.canonicalText("\r\n a\u00A0\u00A0b\tc\u2028\u3000d \u202F"))
        assertEquals("", Normalization.canonicalText(" \n\t "))
        assertEquals("Rs.5", Normalization.canonicalText("Rs.5"))
        // Characters outside W are untouched (zero-width space is not in W).
        assertEquals("a\u200Bb", Normalization.canonicalText("a\u200Bb"))
    }

    // ------------------------------------------------------------------------------------------ 6

    @ParameterizedTest
    @ValueSource(
        strings = [
            "^Spent Rs\\.(?<amt>[0-9,]+(?:\\.[0-9]{1,2})?) at (?<m>.+?) on",
            "(?:XX|xx|\\*\\*)(?<card>[0-9]{4})",
            "^a(?:,[0-9]{2,3})*b$",
            "[A-Za-z0-9._\\-]+@[A-Za-z0-9.]+",
            "\u20B9 ?(?<amt>[0-9]+)",
            "x\\{y\\}",
            "a{0}b{1,}c{2,100}",
            "(?:(?:a{10}){10}){10}",
            // A fixed repeat count does not make a group "repeated" (6.2 rule 2, as the Go validator).
            "(?:[0-9]+){3}", "(?:a*b){100}",
        ],
    )
    fun `patterns inside the dialect`(p: String) {
        val a = RegexDialect.analyse(p)
        assertTrue(a.conforms, "$p: ${a.error}")
        assertNull(RegexDialect.compileError(p))
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "(?=a)b", "(a)", "\\d+", "a\\s", "(?i)abc", "a*+", "a++", "(?>a)", "\\1", "(?<a>x)\\k<a>",
            "(?:[0-9,]+)+", "[a-z&&[^x]]", "x{", "a{,3}", "a{101}", "a{01}", "a^", "\$a","(?:a$)", "(?P<n>a)",
            "(?<_x>a)", "(?<a>x)(?<a>y)", "a\tb", "[]", "[z-a]", "[a-]", "\\p{L}", "a**", "(?:(?:a{11}){10}){10}",
            "(?:a{2,})+", "[\\d]", "a\u00A0b", "",
            "(?:[0-9]+){1,3}", "(?:[0-9]+){3,3}", "(?:[0-9]+){2,}",
        ],
    )
    fun `patterns outside the dialect`(p: String) {
        assertFalse(RegexDialect.analyse(p).conforms, p)
    }

    @Test
    fun `named groups and empty matches`() {
        val a = RegexDialect.analyse("^(?<amt>[0-9]+) (?<card>[0-9]{4})?")
        assertEquals(listOf("amt", "card"), a.groupNames)
        assertFalse(a.matchesEmpty)
        assertTrue(RegexDialect.analyse("(?<a>x)?").matchesEmpty)
        assertTrue(RegexDialect.analyse("^(?:a|)$").matchesEmpty)
        assertFalse(RegexDialect.analyse("^(?:a|b+)").matchesEmpty)
    }

    // ------------------------------------------------------------------------------------------ 7.1

    @ParameterizedTest
    @CsvSource(
        "'1,23,456.78', 12345678",
        "'123,456.78', 12345678",
        "500.5, 50050",
        "500, 50000",
        "0.05, 5",
        "'7,00,000.00', 70000000",
        "9999999999999.99, 999999999999999",
    )
    fun `amounts`(raw: String, minor: Long) {
        assertEquals(minor, FieldConversion.amount(raw))
    }

    @ParameterizedTest
    @ValueSource(strings = ["1,2", "1.234", ",100", "100,", "1,,000", "10000000000000", "1.", ".5", "1 000", "١٢"])
    fun `bad amounts`(raw: String) {
        assertNull(FieldConversion.amount(raw))
    }

    @Test
    fun `digit isolation`() {
        val t = "Rs.5000 and 1,500.75 and Rs.500."
        assertTrue(FieldConversion.isDigitIsolated(t, 3, 7))
        assertFalse(FieldConversion.isDigitIsolated(t, 3, 6)) // 500 of 5000
        assertFalse(FieldConversion.isDigitIsolated(t, 14, 17)) // 500 of 1,500.75
        assertFalse(FieldConversion.isDigitIsolated(t, 12, 13)) // 1 of 1,500
        assertTrue(FieldConversion.isDigitIsolated(t, 28, 31)) // trailing full stop is fine
    }

    @Test
    fun `other conversions`() {
        fun conv(type: FieldType, raw: String, f: String? = null) = FieldConversion.convert(type, raw, f, received)
        assertEquals(Conversion.Value(FieldValue.Text("INR")), conv(FieldType.CURRENCY, "Rs."))
        assertEquals(Conversion.Value(FieldValue.Text("INR")), conv(FieldType.CURRENCY, "\u20B9"))
        assertEquals(Conversion.Value(FieldValue.Text("USD")), conv(FieldType.CURRENCY, "usd"))
        assertTrue(conv(FieldType.CURRENCY, "US$") is Conversion.Failed)
        assertEquals(Conversion.Value(FieldValue.Text("shop.x-1@okaxis")), conv(FieldType.VPA, "Shop.X-1@OKAXIS"))
        assertTrue(conv(FieldType.VPA, "@okaxis") is Conversion.Failed)
        assertEquals(Conversion.Absent, conv(FieldType.TEXT, "  "))
        assertTrue(conv(FieldType.TEXT, "x".repeat(121)) is Conversion.Failed)
        assertEquals(Conversion.Value(FieldValue.Integer(2400)), conv(FieldType.INTEGER, "2,400"))
        assertEquals(Conversion.Value(FieldValue.Text("2345")), conv(FieldType.LAST4, "12345"))
        assertTrue(conv(FieldType.LAST4, "123456789") is Conversion.Failed)
        assertTrue(conv(FieldType.ACCOUNT_SUFFIX, "12") is Conversion.Failed)
        assertTrue(conv(FieldType.REF, "AB1") is Conversion.Failed)
    }

    // ------------------------------------------------------------------------------------------ 7.2, 7.3

    @ParameterizedTest
    @CsvSource(
        "21-Dec-26, dd-MMM-yy, 2026-12-21",
        "21-DEC-2026, dd-MON-yyyy, 2026-12-21",
        "5 december 2026, d MMMM yyyy, 2026-12-05",
        "'Dec 5, 2026', 'MMM d, yyyy', 2026-12-05",
        "05/01/27, dd/MM/yy, 2027-01-05",
        "29-02-2028, dd-MM-yyyy, 2028-02-29",
        "1/2/2026, d/M/yyyy, 2026-02-01",
    )
    fun `dates`(raw: String, format: String, expected: String) {
        assertNull(DateTimeFormats.dateFormatError(format))
        assertEquals(LocalDate.parse(expected), DateTimeFormats.parseDate(raw, format, received))
    }

    @ParameterizedTest
    @CsvSource("31-04-2026, dd-MM-yyyy", "29-02-2026, dd-MM-yyyy", "00-01-2026, dd-MM-yyyy", "1-12-2026, dd-MM-yyyy", "21-Dec-26x, dd-MMM-yy")
    fun `impossible or malformed dates`(raw: String, format: String) {
        assertNull(DateTimeFormats.parseDate(raw, format, received))
    }

    @Test
    fun `year inference picks the nearest date in India time`() {
        val r = Instant.parse("2026-12-31T20:00:00Z") // 2027-01-01 01:30 in India
        assertEquals(LocalDate.of(2027, 1, 5), DateTimeFormats.parseDate("05-Jan", "dd-MMM", r))
        assertEquals(LocalDate.of(2026, 12, 28), DateTimeFormats.parseDate("28-Dec", "dd-MMM", r))
        // 29 Feb only exists in 2028 among 2026..2028 when R is in 2027.
        assertEquals(LocalDate.of(2028, 2, 29), DateTimeFormats.parseDate("29/02", "dd/MM", Instant.parse("2027-06-01T00:00:00Z")))
        // Tie: R = 2028-07-02 is 183 days after 2028-01-01 and 183 days before 2029-01-01; the earlier date wins.
        assertEquals(LocalDate.of(2028, 1, 1), DateTimeFormats.parseDate("01/01", "dd/MM", Instant.parse("2028-07-02T00:00:00Z")))
    }

    @ParameterizedTest
    @ValueSource(strings = ["dd-MM", "yyyy-MM-dd", "d MMM", "dd MONTH yy", "mon d, yyyy"])
    fun `valid date formats`(f: String) = assertNull(DateTimeFormats.dateFormatError(f))

    @ParameterizedTest
    @ValueSource(strings = ["dd-yy", "MM-yyyy", "dMM-yy", "dd-MM-yyyy-yy", "dd-MMx", "dd-MM-y", "MMMMM-dd"])
    fun `invalid date formats`(f: String) = assertNotNull(DateTimeFormats.dateFormatError(f))

    @ParameterizedTest
    @CsvSource(
        "14:32:05, HH:mm:ss, 14:32:05",
        "02:05 PM, hh:mm a, 14:05:00",
        "12:00 am, hh:mm a, 00:00:00",
        "12:30PM, h:mma, 12:30:00",
        "9.05, H.mm, 09:05:00",
    )
    fun `times`(raw: String, format: String, expected: String) {
        assertEquals(LocalTime.parse(expected), DateTimeFormats.parseTime(raw, format))
    }

    @ParameterizedTest
    @ValueSource(strings = ["hh:mm", "HH:mm a", "HH:mm:ss:ss", "Hmm", "HH", "HH:m"])
    fun `invalid time formats`(f: String) = assertNotNull(DateTimeFormats.timeFormatError(f))

    @Test
    fun `rendering follows the 7_2 table`() {
        val d = LocalDate.of(2027, 1, 8)
        assertEquals("08-Jan-27", DateTimeFormats.renderDate(d, "dd-MMM-yy"))
        assertEquals("8 JANUARY 2027", DateTimeFormats.renderDate(d, "d MONTH yyyy"))
        assertEquals("jan 8", DateTimeFormats.renderDate(d, "mon d"))
        assertEquals("9:05 PM", DateTimeFormats.renderTime(LocalTime.of(21, 5), "h:mm a"))
        assertEquals("21:05:00", DateTimeFormats.formatTime(LocalTime.of(21, 5)))
    }

    // ------------------------------------------------------------------------------------------ 8.4

    @Test
    fun `literal presence for LLM values`() {
        val text = "Rs.1,250.00 spent on card XX4821 at SAMPLE MART on 21-12-26. Bal Rs.15000"
        assertEquals(FieldValue.Amount(125000), FieldConversion.checkLiteral("amount", "1,250.00", "125000", text, received))
        // Claimed value differs from what the raw converts to.
        assertNull(FieldConversion.checkLiteral("amount", "1,250.00", "1250", text, received))
        // Not in the text.
        assertNull(FieldConversion.checkLiteral("card_last4", "4822", "4822", text, received))
        // Present only inside a longer number.
        assertNull(FieldConversion.checkLiteral("amount", "1500", "150000", text, received))
        assertEquals(FieldValue.Text("4821"), FieldConversion.checkLiteral("card_last4", "4821", "4821", text, received))
        assertEquals(
            FieldValue.Date(LocalDate.of(2026, 12, 21)),
            FieldConversion.checkLiteral("txn_date", "21-12-26", "2026-12-21", text, received),
        )
        assertNull(FieldConversion.checkLiteral("merchant", "sample mart", "sample mart", text, received))
    }
}
