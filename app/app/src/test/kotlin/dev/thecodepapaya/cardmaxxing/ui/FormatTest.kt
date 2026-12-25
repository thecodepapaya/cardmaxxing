package dev.thecodepapaya.cardmaxxing.ui

import dev.thecodepapaya.cardmaxxing.ui.format.MoneyParts
import dev.thecodepapaya.cardmaxxing.core.domain.ForeignSum
import dev.thecodepapaya.cardmaxxing.core.model.catalog.PeriodType
import dev.thecodepapaya.cardmaxxing.core.model.EntitlementStatus
import dev.thecodepapaya.cardmaxxing.core.model.BenefitType
import dev.thecodepapaya.cardmaxxing.core.model.BalanceKind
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
        assertEquals("3 hours ago", Format.ago(now.minusSeconds(3 * 3600), now))
        assertEquals("yesterday", Format.ago(Instant.parse("2026-12-22T04:00:00Z"), now))
        assertEquals("4 days ago", Format.ago(now.minusSeconds(4 * 86_400), now))
        assertEquals("on 5 Oct", Format.ago(Instant.parse("2026-10-05T04:00:00Z"), now))
    }

    @Test fun dueIn() {
        val today = LocalDate.of(2026, 12, 23)
        assertEquals("due today", Format.dueIn(today, today))
        assertEquals("due tomorrow", Format.dueIn(today.plusDays(1), today))
        assertEquals("due in 9 days", Format.dueIn(LocalDate.of(2027, 1, 1), today))
        assertEquals("was due yesterday", Format.dueIn(today.minusDays(1), today))
        assertEquals("was due 3 days ago", Format.dueIn(today.minusDays(3), today))
    }

    @Test fun dateShowsYearOnlyOutsideTheCurrentYear() {
        val today = LocalDate.of(2026, 12, 23)
        assertEquals("5 Jan", Format.date(LocalDate.of(2026, 1, 5), today))
        assertEquals("5 Jan 2027", Format.date(LocalDate.of(2027, 1, 5), today))
    }

    @Test fun balanceProvenanceSaysHowFreshAndNeverAlerts() {
        val now = Instant.parse("2026-12-23T06:30:00Z")
        val observed = Format.balanceProvenance(BalanceBasis.OBSERVED, 0, now.minusSeconds(7200), now)
        val estimated = Format.balanceProvenance(BalanceBasis.ESTIMATED, 3, now.minusSeconds(7200), now)
        assertEquals("Updated 2 hours ago", observed)
        assertEquals("Last bank update 2 hours ago", estimated)
        assertEquals("Last bank update 1 hour ago", Format.balanceProvenance(BalanceBasis.ESTIMATED, 1, now.minusSeconds(3600), now))
        // D47: re-anchoring is silent.
        for (s in listOf(observed, estimated)) {
            for (word in listOf("changed", "corrected", "mismatch", "differ", "anchor")) assertFalse(s.lowercase().contains(word))
        }
    }

    @Test fun lastFourHasOneFormForSentencesAndOneForTightPlaces() {
        assertEquals("ending 7720", Format.last4("7720"))
        assertEquals("··7720", Format.tightLast4("7720"))
        assertEquals("", Format.tightLast4(""))
    }

    @Test fun benefitWordsNameTheTypeAndTheMissingDetail() {
        assertEquals("Domestic airport lounge", Format.benefitType(BenefitType.DOMESTIC_AIRPORT_LOUNGE))
        assertEquals("International lounge", Format.benefitType(BenefitType.INTERNATIONAL_AIRPORT_LOUNGE))
        assertEquals("You owe", Format.balanceKind(BalanceKind.OUTSTANDING))
        // Nothing to report: no label at all.
        assertEquals("", Format.status(EntitlementStatus.INFO))
        assertEquals("Add bill date", Format.status(EntitlementStatus.NEEDS_SETUP, PeriodType.STATEMENT_CYCLE))
        // A card year cannot be added, so it is not asked for.
        assertEquals("Needs a detail", Format.status(EntitlementStatus.NEEDS_SETUP, PeriodType.CARD_ANNIVERSARY_YEAR))
    }

    @Test fun percentAndOrdinal() {
        assertEquals("83%", Format.percent(0.833))
        assertEquals("100%", Format.percent(1.4))
        assertEquals("0%", Format.percent(-1.0))
        assertEquals(listOf("1st", "2nd", "3rd", "4th", "11th", "12th", "13th", "21st", "22nd", "31st"),
            listOf(1, 2, 3, 4, 11, 12, 13, 21, 22, 31).map(Format::ordinalDay))
    }

    @Test fun anotherCurrencyIsItsCodeAndWesternGrouping() {
        fun money(code: String, hundredths: Long) = Format.money(ForeignSum(code, hundredths))
        assertEquals("USD\u00A025.00", money("USD", 2_500))
        assertEquals("USD\u00A01,234,567.05", money("USD", 123_456_705))
        assertEquals("-EUR\u00A03.50", money("EUR", -350))
        assertEquals("JPY\u00A05,000", money("JPY", 500_000))
    }

    @Test fun whatARupeeTotalLeavesOutIsListedPerCurrency() {
        fun note(vararg sums: ForeignSum) = Format.notInRupees(sums.toList())?.replace('\u00A0', ' ')
        val usd = ForeignSum("USD", 2_500)
        val eur = ForeignSum("EUR", 1_450)
        val aed = ForeignSum("AED", 30_000)
        assertEquals(null, note())
        assertEquals("+ USD 25.00 not in rupees yet", note(usd))
        assertEquals("+ USD 25.00 + EUR 14.50 not in rupees yet", note(usd, eur))
        assertEquals("+ USD 25.00 + EUR 14.50 and 1 more currency not in rupees yet", note(usd, eur, aed))
        assertEquals("− USD 25.00 not in rupees yet", note(usd.copy(hundredths = -2_500)))
    }

    @Test fun anotherCurrencySplitsForTypography() {
        val parts = MoneyParts.parse("+" + Format.money(ForeignSum("USD", 125_050)))!!
        assertEquals(listOf("+", "USD\u00A0", "1,250", ".50"), listOf(parts.sign, parts.symbol, parts.whole, parts.fraction))
    }
}
