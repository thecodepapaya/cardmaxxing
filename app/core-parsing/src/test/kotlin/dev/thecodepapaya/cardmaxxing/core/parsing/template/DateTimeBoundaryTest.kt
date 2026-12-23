package dev.thecodepapaya.cardmaxxing.core.parsing.template

import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.Year
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit
import kotlin.random.Random
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource

/** Leap years, month ends, India Standard Time year inference and 12-hour clocks (template-format.md 7.2, 7.3). */
class DateTimeBoundaryTest {

    private val anyInstant = Instant.parse("2026-12-15T06:30:00Z")

    @ParameterizedTest
    @CsvSource(
        "29-02-2000, true", "29-02-1900, false", "29-02-2100, false", "29-02-2024, true", "29-02-2028, true",
        "29-02-2026, false", "29-02-0000, true", "31-01-2027, true", "31-04-2027, false", "31-06-2027, false",
        "31-09-2027, false", "31-11-2027, false", "30-02-2028, false", "31-12-2027, true", "01-01-0000, true",
    )
    fun `leap years and month lengths follow the proleptic Gregorian calendar`(raw: String, exists: Boolean) {
        val d = DateTimeFormats.parseDate(raw, "dd-MM-yyyy", anyInstant)
        assertEquals(exists, d != null, raw)
    }

    @Test
    fun `every day of every month from 1996 to 2032 parses and renders back in every numeric layout`() {
        val formats = listOf("dd-MM-yyyy", "d/M/yyyy", "dd.MM.yy", "yyyy-MM-dd", "dd MMM yyyy", "d MONTH yyyy", "MMM d, yyyy", "dd-mon-yy")
        var d = LocalDate.of(1996, 1, 1)
        while (d.year <= 2032) {
            for (f in formats) {
                if ((f.contains("yy") && !f.contains("yyyy")) && d.year < 2000) continue // yy means 20yy
                val text = DateTimeFormats.renderDate(d, f)
                assertEquals(d, DateTimeFormats.parseDate(text, f, anyInstant), "$text with $f")
            }
            d = d.plusDays(1)
        }
    }

    @Test
    fun `year inference uses the India date of received_at, not the UTC date`() {
        // 31 Dec 2026 18:29:59 UTC is 31 Dec 23:59:59 in India; one second later it is 1 Jan 2027 in India.
        val beforeMidnight = Instant.parse("2026-12-31T18:29:59Z")
        val afterMidnight = Instant.parse("2026-12-31T18:30:00Z")
        // 2 July 2026 is 182 days before 31 Dec 2026 and 2 July 2027 is 183 days after it; from 1 Jan 2027 the
        // distances swap. So the India date, not the UTC date (still 31 Dec), decides the year.
        assertEquals(LocalDate.of(2026, 7, 2), DateTimeFormats.parseDate("02-07", "dd-MM", beforeMidnight))
        assertEquals(LocalDate.of(2027, 7, 2), DateTimeFormats.parseDate("02-07", "dd-MM", afterMidnight))
        // In UTC terms this instant is still 2026; the India date is 2027-01-01.
        assertEquals(LocalDate.of(2027, 1, 1), DateTimeFormats.parseDate("01-Jan", "dd-MMM", afterMidnight))
        assertEquals(LocalDate.of(2026, 12, 31), DateTimeFormats.parseDate("31-Dec", "dd-MMM", afterMidnight))
    }

    @Test
    fun `inferred year is always the nearest existing date, ties to the earlier`() {
        val r = Random(7_2_2)
        val ist = ZoneOffset.ofHoursMinutes(5, 30)
        repeat(4000) {
            val received = Instant.ofEpochSecond(r.nextLong(Instant.parse("2020-01-01T00:00:00Z").epochSecond, Instant.parse("2032-12-31T00:00:00Z").epochSecond))
            val month = r.nextInt(1, 13)
            val day = r.nextInt(1, 32)
            val raw = "%02d/%02d".format(day, month)
            val got = DateTimeFormats.parseDate(raw, "dd/MM", received)
            val today = received.atOffset(ist).toLocalDate()
            val candidates = (today.year - 1..today.year + 1).mapNotNull {
                if (day <= java.time.YearMonth.of(it, month).lengthOfMonth()) LocalDate.of(it, month, day) else null
            }
            if (candidates.isEmpty()) {
                assertNull(got, "$raw at $received")
                return@repeat
            }
            assertNotNull(got, "$raw at $received")
            got!!
            val best = candidates.minOf { Math.abs(ChronoUnit.DAYS.between(today, it)) }
            assertEquals(best, Math.abs(ChronoUnit.DAYS.between(today, got)), "$raw at $received")
            assertEquals(candidates.filter { Math.abs(ChronoUnit.DAYS.between(today, it)) == best }.min(), got)
            if (candidates.size == 3) assertTrue(best <= 183, "$raw at $received is $best days away")
        }
    }

    @Test
    fun `29 February without a year finds the nearest leap year within one year`() {
        // R in 2027: 2028-02-29 is the only candidate. R in 2025: 2024-02-29 is the only candidate.
        assertEquals(LocalDate.of(2028, 2, 29), DateTimeFormats.parseDate("29 Feb", "dd MMM", Instant.parse("2027-03-01T00:00:00Z")))
        assertEquals(LocalDate.of(2024, 2, 29), DateTimeFormats.parseDate("29 Feb", "dd MMM", Instant.parse("2025-01-01T00:00:00Z")))
        // R in 2026: 2025, 2026 and 2027 have no 29 February, so the date cannot exist.
        assertNull(DateTimeFormats.parseDate("29 Feb", "dd MMM", Instant.parse("2026-06-01T00:00:00Z")))
        assertNull(DateTimeFormats.parseDate("29/02", "dd/MM", Instant.parse("2026-02-28T18:29:59Z")))
    }

    @ParameterizedTest
    @CsvSource(
        "12:00 AM, hh:mm a, 00:00:00",
        "12:59 AM, hh:mm a, 00:59:00",
        "01:00 AM, hh:mm a, 01:00:00",
        "11:59 AM, hh:mm a, 11:59:00",
        "12:00 PM, hh:mm a, 12:00:00",
        "12:01 pm, hh:mm a, 12:01:00",
        "11:59 PM, hh:mm a, 23:59:00",
        "1:00 Pm, h:mm a, 13:00:00",
        "00:00:00, HH:mm:ss, 00:00:00",
        "23:59:59, HH:mm:ss, 23:59:59",
        "0.00, H.mm, 00:00:00",
    )
    fun `twelve and twenty-four hour clocks at their edges`(raw: String, format: String, expected: String) {
        assertEquals(LocalTime.parse(expected), DateTimeFormats.parseTime(raw, format))
    }

    @ParameterizedTest
    @CsvSource(
        "00:30 AM, hh:mm a", "13:00 PM, hh:mm a", "0:30 AM, h:mm a", "24:00, HH:mm", "23:60, HH:mm", "23:59:60, HH:mm:ss",
        "9:05, HH:mm", "09:5, HH:mm", "09:05 XM, hh:mm a", "09:05 A, hh:mm a", "09:05, hh:mm a", "09:05PM, hh:mm a",
        "123:05, H:mm",
    )
    fun `impossible or malformed times`(raw: String, format: String) {
        assertNull(DateTimeFormats.parseTime(raw, format))
    }

    @Test
    fun `every minute of the day renders and parses back in every clock style`() {
        val formats = listOf("HH:mm", "H:mm", "hh:mm a", "h:mm a", "hh:mma", "HH:mm:ss", "hh.mm.ss a")
        var t = LocalTime.MIDNIGHT
        do {
            for (f in formats) {
                val withSeconds = if (f.contains("ss")) t.withSecond(37) else t
                val text = DateTimeFormats.renderTime(withSeconds, f)
                assertEquals(withSeconds, DateTimeFormats.parseTime(text, f), "$text with $f")
            }
            t = t.plusMinutes(1)
        } while (t != LocalTime.MIDNIGHT)
    }

    @Test
    fun `two-digit years are 2000 to 2099`() {
        assertEquals(LocalDate.of(2000, 1, 1), DateTimeFormats.parseDate("01-01-00", "dd-MM-yy", anyInstant))
        assertEquals(LocalDate.of(2099, 12, 31), DateTimeFormats.parseDate("31-12-99", "dd-MM-yy", anyInstant))
        assertTrue(Year.isLeap(2000))
        assertEquals(LocalDate.of(2000, 2, 29), DateTimeFormats.parseDate("29-02-00", "dd-MM-yy", anyInstant))
    }
}
