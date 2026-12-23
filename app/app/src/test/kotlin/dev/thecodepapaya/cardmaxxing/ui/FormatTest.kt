package dev.thecodepapaya.cardmaxxing.ui

import dev.thecodepapaya.cardmaxxing.ui.format.Format
import dev.thecodepapaya.cardmaxxing.core.model.BalanceBasis
import dev.thecodepapaya.cardmaxxing.core.model.Paise
import java.time.Instant
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class FormatTest {
    @Test fun moneyUsesIndianGroupingAndOptionalPaise() {
        assertEquals("₹0", Format.money(Paise(0)))
        assertEquals("₹5", Format.money(Paise(500)))
        assertEquals("₹999", Format.money(Paise(99_900)))
        assertEquals("₹1,000", Format.money(Paise(100_000)))
        assertEquals("₹1,02,000", Format.money(Paise(10_200_000)))
        assertEquals("₹12,34,56,789", Format.money(Paise(123_456_789_00)))
        assertEquals("₹324.99", Format.money(Paise(32_499)))
        assertEquals("₹0.05", Format.money(Paise(5)))
        assertEquals("-₹50", Format.money(Paise(-5_000)))
    }

    @Test fun pointsSingularAndPlural() {
        assertEquals("1 point", Format.points(1))
        assertEquals("12,500 points", Format.points(12_500))
        assertEquals("0 points", Format.points(0))
    }

    @Test fun agoBuckets() {
        val now = Instant.parse("2026-12-23T06:30:00Z") // 12:00 India time
        assertEquals("just now", Format.ago(now.minusSeconds(20), now))
        assertEquals("just now", Format.ago(now.plusSeconds(60), now))
        assertEquals("12 min ago", Format.ago(now.minusSeconds(12 * 60), now))
        assertEquals("3 h ago", Format.ago(now.minusSeconds(3 * 3600), now))
        assertEquals("yesterday", Format.ago(Instant.parse("2026-12-22T04:00:00Z"), now))
        assertEquals("4 days ago", Format.ago(now.minusSeconds(4 * 86_400), now))
        assertEquals("on 5 Oct", Format.ago(Instant.parse("2026-10-05T04:00:00Z"), now))
    }

    @Test fun dueIn() {
        val today = LocalDate.of(2026, 12, 23)
        assertEquals("due today", Format.dueIn(today, today))
        assertEquals("due tomorrow", Format.dueIn(today.plusDays(1), today))
        assertEquals("due in 9 days", Format.dueIn(LocalDate.of(2027, 1, 1), today))
        assertEquals("overdue by 1 day", Format.dueIn(today.minusDays(1), today))
        assertEquals("overdue by 3 days", Format.dueIn(today.minusDays(3), today))
    }

    @Test fun dateShowsYearOnlyOutsideTheCurrentYear() {
        val today = LocalDate.of(2026, 12, 23)
        assertEquals("5 Jan", Format.date(LocalDate.of(2026, 1, 5), today))
        assertEquals("5 Jan 2027", Format.date(LocalDate.of(2027, 1, 5), today))
    }

    @Test fun balanceProvenanceSaysObservedOrEstimatedAndNeverAlerts() {
        val now = Instant.parse("2026-12-23T06:30:00Z")
        val observed = Format.balanceProvenance(BalanceBasis.OBSERVED, 0, now.minusSeconds(7200), now)
        val estimated = Format.balanceProvenance(BalanceBasis.ESTIMATED, 3, now.minusSeconds(7200), now)
        assertEquals("Observed 2 h ago", observed)
        assertEquals("Last observed 2 h ago, 3 transactions since", estimated)
        assertEquals("Last observed 2 h ago, 1 transaction since", Format.balanceProvenance(BalanceBasis.ESTIMATED, 1, now.minusSeconds(7200), now))
        // D47: re-anchoring is silent.
        for (s in listOf(observed, estimated)) {
            for (word in listOf("changed", "corrected", "mismatch", "differ", "anchor")) assertFalse(s.lowercase().contains(word))
        }
    }

    @Test fun percentAndOrdinal() {
        assertEquals("83%", Format.percent(0.833))
        assertEquals("100%", Format.percent(1.4))
        assertEquals("0%", Format.percent(-1.0))
        assertEquals(listOf("1st", "2nd", "3rd", "4th", "11th", "12th", "13th", "21st", "22nd", "31st"),
            listOf(1, 2, 3, 4, 11, 12, 13, 21, 22, 31).map(Format::ordinalDay))
    }
}
