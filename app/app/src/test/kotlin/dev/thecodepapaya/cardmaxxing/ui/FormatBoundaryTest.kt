package dev.thecodepapaya.cardmaxxing.ui

import dev.thecodepapaya.cardmaxxing.ui.format.Format
import dev.thecodepapaya.cardmaxxing.core.model.Paise
import dev.thecodepapaya.cardmaxxing.core.parsing.template.FieldConversion
import java.time.Instant
import java.time.LocalDate
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Money and India-time boundaries of the display formatting. */
class FormatBoundaryTest {

    @Test
    fun moneyRoundTripsThroughTheSmsAmountParser() {
        // Format.money prints what an SMS would print; the template engine must read it back to the same paise.
        val rnd = Random(4401)
        val samples = listOf(0L, 1L, 99L, 100L, 1_00_000L, 99_999_99L, 1_00_000_00L, 9_999_999_999_999_99L) +
            List(5000) { rnd.nextLong(0, 10_000_000_000_000_00L) }
        for (p in samples) {
            val printed = Format.money(Paise(p))
            assertTrue(printed, printed.startsWith("₹"))
            assertEquals(printed, p, FieldConversion.amount(printed.removePrefix("₹")))
        }
    }

    @Test
    fun indianGroupingTable() {
        val cases = mapOf(
            0L to "0", 999L to "999", 1000L to "1,000", 99_999L to "99,999", 1_00_000L to "1,00,000",
            12_34_567L to "12,34,567", 1_23_45_678L to "1,23,45,678", 10_00_00_000L to "10,00,00,000",
            Long.MAX_VALUE to "92,23,37,20,36,85,47,75,807",
        )
        for ((n, s) in cases) assertEquals(s, Format.indianGrouping(n))
    }

    @Test
    fun negativeMoneyAndPointsKeepTheSignOutsideTheGrouping() {
        assertEquals("-₹1,00,000.05", Format.money(Paise(-1_00_000_05L)))
        assertEquals("-1,500 points", Format.points(-1500))
    }

    @Test
    fun agoNeverSaysOneDaysAcrossIndiaMidnight() {
        // now = 23 Dec 00:30 India; then = 21 Dec 23:30 India: 25 hours earlier, two calendar days earlier.
        val now = Instant.parse("2026-12-22T19:00:00Z")
        val then = Instant.parse("2026-12-21T18:00:00Z")
        val s = Format.ago(then, now)
        assertFalse(s, s.contains("1 days"))
        assertEquals("2 days ago", s)
    }

    @Test
    fun agoAfterADayIsYesterdayOrAtLeastTwoDaysForEveryHourOfTheDay() {
        // For each hour of the day "now" is at and each gap of 24..71 hours: "yesterday" exactly when the India date is one back.
        val base = Instant.parse("2026-12-22T18:30:00Z") // 23 Dec 00:00 India
        for (hour in 0 until 24) {
            val now = base.plusSeconds(hour * 3600L)
            for (gap in 24..71) {
                val then = now.minusSeconds(gap * 3600L)
                val calendarDays = java.time.temporal.ChronoUnit.DAYS.between(
                    then.atZone(dev.thecodepapaya.cardmaxxing.core.model.serialization.INDIA).toLocalDate(),
                    now.atZone(dev.thecodepapaya.cardmaxxing.core.model.serialization.INDIA).toLocalDate(),
                )
                val s = Format.ago(then, now)
                if (calendarDays == 1L) {
                    assertEquals("hour $hour gap $gap", "yesterday", s)
                } else {
                    // Whole days elapsed or India calendar days, but never fewer than 2 once it is not "yesterday".
                    val n = Regex("^([0-9]+) days ago$").find(s)?.groupValues?.get(1)?.toLong()
                    assertTrue("hour $hour gap $gap: $s", n != null && n >= 2 && (n == gap / 24L || n == calendarDays))
                }
            }
        }
    }

    @Test
    fun dateTimeIsShownInIndiaTimeWhateverTheInstant() {
        val today = LocalDate.of(2026, 12, 23)
        assertEquals("31 Dec, 11:59\u00A0PM", Format.dateTime(Instant.parse("2026-12-31T18:29:00Z"), today))
        assertEquals("1 Jan 2027, 12:00\u00A0AM", Format.dateTime(Instant.parse("2026-12-31T18:30:00Z"), today))
        assertEquals("29 Feb 2028, 5:30\u00A0AM", Format.dateTime(Instant.parse("2028-02-29T00:00:00Z"), today))
    }

    @Test
    fun dueInAcrossMonthEndsAndLeapDays() {
        assertEquals("due in 2 days", Format.dueIn(LocalDate.of(2028, 3, 1), LocalDate.of(2028, 2, 28)))
        assertEquals("due tomorrow", Format.dueIn(LocalDate.of(2027, 3, 1), LocalDate.of(2027, 2, 28)))
        assertEquals("was due 366 days ago", Format.dueIn(LocalDate.of(2028, 1, 1), LocalDate.of(2029, 1, 1)))
    }
}
