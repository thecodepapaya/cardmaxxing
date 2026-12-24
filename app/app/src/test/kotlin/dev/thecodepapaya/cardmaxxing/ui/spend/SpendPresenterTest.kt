package dev.thecodepapaya.cardmaxxing.ui.spend

import dev.thecodepapaya.cardmaxxing.ui.preview.FakeData
import dev.thecodepapaya.cardmaxxing.ui.preview.SpendFakeData
import dev.thecodepapaya.cardmaxxing.core.model.Rail
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SpendPresenterTest {
    private val f = FakeData

    private fun build(filters: SpendFilters = SpendFilters()) =
        SpendPresenter.build(f.catalog, f.instruments, f.events, filters, f.TODAY)

    @Test fun heroLabelAndCaptionSayPeriodCountAndRefunds() {
        val s = build()
        assertEquals("Spent this month", s.heroLabel)
        assertEquals("1 – 23 Dec · 5 spends, net of ₹560 refunded", s.heroCaption)
        assertEquals("Spent last month", build(SpendFilters(period = SpendPeriod.LAST_MONTH)).heroLabel)
    }

    @Test fun windowLabelsCollapseTheSharedMonthAndShowOtherYears() {
        val today = LocalDate.of(2026, 12, 23)
        assertEquals("1 – 23 Dec", SpendPresenter.windowLabel(LocalDate.of(2026, 12, 1), today, today))
        assertEquals("1 Oct – 23 Dec", SpendPresenter.windowLabel(LocalDate.of(2026, 10, 1), today, today))
        assertEquals("1 Dec 2025 – 3 Jan", SpendPresenter.windowLabel(LocalDate.of(2025, 12, 1), LocalDate.of(2026, 1, 3), today))
        assertEquals("23 Dec", SpendPresenter.windowLabel(today, today, today))
    }

    @Test fun breakdownSharesAddUpAndSeriesColoursAreStablePerKey() {
        val all = build()
        assertEquals(listOf("52%", "48%"), all.byRail.map { it.share })
        assertEquals(1f, all.byRail.sumOf { it.shareOfTotal.toDouble() }.toFloat(), 0.001f)
        assertEquals(Rail.CARD.ordinal, all.byRail.first { it.key == "CARD" }.seriesIndex)
        // A category keeps its colour when a filter changes its rank.
        val travelAll = all.byCategory.first { it.key == "travel" }.seriesIndex
        val travelUpi = build(SpendFilters(rail = Rail.UPI)).byCategory.first { it.key == "travel" }.seriesIndex
        assertEquals(travelAll, travelUpi)
        // Categories draw in distinct colours; a card's dot matches its card face.
        assertEquals(all.byCategory.size, all.byCategory.map { it.seriesIndex }.toSet().size)
        all.byCard.forEach { assertEquals(SpendPresenter.cardSeries(dev.thecodepapaya.cardmaxxing.core.model.InstrumentId(it.key)), it.seriesIndex) }
    }

    @Test fun breakdownAmountsAreWholeRupeesButRowsKeepPaise() {
        assertEquals("₹53,210", SpendPresenter.wholeRupees(5_320_990))
        assertEquals("₹24,199", SpendPresenter.wholeRupees(2_419_949))
        assertEquals("₹0", SpendPresenter.wholeRupees(49))
        val busy = SpendPresenter.build(SpendFakeData.catalog, f.instruments, SpendFakeData.events, SpendFilters(), f.TODAY)
        val breakdowns = busy.byCategory + busy.byCard + busy.byRail
        assertTrue(breakdowns.none { '.' in it.amount })
        assertTrue("some row keeps its paise", busy.transactions.any { '.' in it.amount })
    }

    @Test fun transactionsGroupByDayNewestFirstWithNetTotals() {
        val s = build()
        assertEquals(listOf("Yesterday", "Mon, 21 Dec", "Sun, 20 Dec", "Wed, 16 Dec", "Mon, 14 Dec", "Tue, 8 Dec"), s.days.map { it.label })
        assertEquals("Yesterday", s.days.first().label)
        assertEquals(s.transactions, s.days.flatMap { it.transactions })
        val refundDay = s.days.first { d -> d.transactions.any { it.refund } }
        assertTrue(refundDay.credit)
        assertEquals("+₹560", refundDay.total)
    }

    @Test fun transactionRowsShowMerchantCategoryCardRailAndTime() {
        val s = build()
        val cafe = s.transactions.first { it.id == "sms:a1:0" }
        assertEquals("Blue Kettle Cafe", cafe.title)
        assertEquals("Dining", cafe.subtitle)
        assertEquals("Aurora Credit x4401 · Card", cafe.caption)
        assertEquals("dining", cafe.categoryId)
        assertTrue(cafe.canRecategorise)
        val person = s.transactions.first { it.id == "sms:u1:0" }
        assertEquals("Uncategorised", person.categoryLabel)
        // With one card selected the card name gives way to the rail.
        val aurora = build(SpendFilters(instrumentId = f.AURORA)).transactions.first { it.id == "sms:a1:0" }
        assertEquals("Dining", aurora.subtitle)
        assertEquals("Card · 6:42\u00A0PM", aurora.caption)
        // The row's split fields: the card (or the time with one card picked) beside the category, the rail under the amount.
        assertEquals("Aurora Credit\u00A0x4401", cafe.detail)
        assertEquals("Card", cafe.rail)
        assertEquals("Aurora Credit", cafe.detailName)
        assertEquals("x4401", cafe.detailDigits)
        assertEquals("6:42\u00A0PM", aurora.detail)
        assertEquals("6:42\u00A0PM", aurora.detailName)
        assertEquals("", aurora.detailDigits)
        assertEquals("Card", aurora.rail)
    }

    @Test fun merchantNamesReadAsWordsButAcronymsStay() {
        assertEquals("Blue Kettle Cafe", dev.thecodepapaya.cardmaxxing.ui.format.Format.merchant("BLUE KETTLE CAFE"))
        assertEquals("Spice Route KFC", dev.thecodepapaya.cardmaxxing.ui.format.Format.merchant("SPICE ROUTE KFC"))
        assertEquals("Store 24X7", dev.thecodepapaya.cardmaxxing.ui.format.Format.merchant("STORE 24X7"))
        assertEquals("Threads And Co", dev.thecodepapaya.cardmaxxing.ui.format.Format.merchant("THREADS AND CO"))
        assertEquals("Already Mixed", dev.thecodepapaya.cardmaxxing.ui.format.Format.merchant("Already Mixed"))
    }

    @Test fun filterLabelsAndChoices() {
        val s = build(SpendFilters(instrumentId = f.HARBOR, rail = Rail.UPI))
        assertEquals("Harbor Credit x7720", s.cardLabel)
        // The card and rail picked are on the chips; the hero caption does not repeat them.
        assertEquals("1 – 23 Dec · 1 spend", s.heroCaption)
        assertEquals("Meridian bank account x778", SpendPresenter.cardLabel(dev.thecodepapaya.cardmaxxing.ui.common.Names(f.catalog, f.instruments), f.SAVINGS, medium = true))
        assertEquals("Meridian bank account x778", SpendPresenter.cardLabel(dev.thecodepapaya.cardmaxxing.ui.common.Names(f.catalog, f.instruments), f.SAVINGS, medium = false))
        val harbor = build().byCard.first { it.key == f.HARBOR.value }
        assertEquals("Harbor Credit x7720", harbor.label)
        // Drawn in two parts, so the name can ellipsize and the last four never do.
        assertEquals("Harbor Credit", harbor.name)
        assertEquals("x7720", harbor.digits)
        assertEquals("", build().byCategory.first().digits)
        assertEquals("Northwind credit card x9087", SpendPresenter.cardLabel(dev.thecodepapaya.cardmaxxing.ui.common.Names(f.catalog, f.instruments), f.NEW_CARD, medium = false))
        assertEquals("UPI", s.railLabel)
        assertTrue(s.filtered)
        assertEquals(SpendPeriod.entries.size, s.periodChoices.size)
        assertEquals("1 – 23 Dec", s.periodChoices.first().window)
        // Most used first (groceries three times), then ties A to Z.
        assertEquals(listOf("groceries", "dining", "travel"), s.categoryChoices.map { it.id })
        assertTrue(s.categoryChoices.all { it.used })
        assertTrue(s.cardChoices.first { it.id == f.SAVINGS }.account)
        assertFalse(build().filtered)
    }

    @Test fun noCatalogIsAPartialStateAndBlocksCorrections() {
        val s = SpendPresenter.build(null, f.instruments, f.events, SpendFilters(), f.TODAY)
        assertTrue(s.catalogMissing)
        assertEquals("₹9,898", s.total)
        assertTrue(s.categoryChoices.isEmpty())
        assertTrue(s.transactions.none { it.canRecategorise })
    }

    @Test fun firstRunHasNoActivityButAQuietPeriodDoes() {
        assertFalse(SpendPresenter.build(f.catalog, f.instruments, emptyList(), SpendFilters(), f.TODAY).hasAnyActivity)
        val last = build(SpendFilters(period = SpendPeriod.LAST_MONTH))
        assertTrue(last.hasAnyActivity)
        assertTrue(last.days.isEmpty())
    }

    @Test fun categorySheetListsUsedCategoriesFirstThenTheRestAToZ() {
        val s = SpendPresenter.build(SpendFakeData.catalog, f.instruments, SpendFakeData.events, SpendFilters(), f.TODAY)
        val choices = s.categoryChoices
        assertEquals(SpendFakeData.catalog.spendCategories.map { it.id }.toSet(), choices.map { it.id }.toSet())
        assertEquals(choices.size, choices.map { it.id }.toSet().size)
        val (used, rest) = choices.partition { it.used }
        // Used ones form one block at the top.
        assertEquals(used, choices.take(used.size))
        assertEquals("dining", used.first().id)
        assertTrue(used.map { it.id }.containsAll(listOf("groceries", "travel", "apparel", "telecom", "transport")))
        assertEquals(rest.map { it.label.lowercase() }.sorted(), rest.map { it.label.lowercase() })
        assertTrue(rest.any { it.id == "healthcare" })
        // Filters do not reorder the sheet.
        assertEquals(choices, SpendPresenter.build(SpendFakeData.catalog, f.instruments, SpendFakeData.events, SpendFilters(rail = Rail.UPI), f.TODAY).categoryChoices)
    }

    @Test fun busyMonthKeepsEveryTransactionAndFlagsNoneHidden() {
        val s = SpendPresenter.build(SpendFakeData.catalog, f.instruments, SpendFakeData.events, SpendFilters(), f.TODAY)
        assertEquals(0, s.hiddenCount)
        assertEquals(s.days.sumOf { it.transactions.size }, s.transactions.size)
        assertTrue(s.byCategory.size > 5)
    }
}
