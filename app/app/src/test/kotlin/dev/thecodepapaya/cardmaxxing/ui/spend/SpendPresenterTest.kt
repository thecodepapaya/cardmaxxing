package dev.thecodepapaya.cardmaxxing.ui.spend

import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

import dev.thecodepapaya.cardmaxxing.ui.preview.FakeData
import dev.thecodepapaya.cardmaxxing.ui.preview.SpendFakeData
import dev.thecodepapaya.cardmaxxing.core.model.Rail
import dev.thecodepapaya.cardmaxxing.core.model.Spend
import dev.thecodepapaya.cardmaxxing.ui.home.HomePresenter
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SpendPresenterTest {
    private val f = FakeData

    private fun build(filters: SpendFilters = SpendFilters()) =
        SpendPresenter.build(f.catalog, f.instruments, f.events, filters, f.TODAY)

    @Test fun heroLabelAndCaptionSayPeriodAndRefunds() {
        val s = build()
        assertEquals("Spent this month", s.heroLabel)
        assertEquals("1 – 23 Dec · after ₹560 in refunds", s.heroCaption.replace('\u00A0', ' '))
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
        all.byCard.forEach { assertEquals(Math.floorMod(SpendPresenter.cardSeries(dev.thecodepapaya.cardmaxxing.core.model.InstrumentId(it.key)), 6), it.seriesIndex % 6) }
        assertEquals(all.byCard.size, all.byCard.map { it.seriesIndex }.toSet().size)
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
        assertEquals("Aurora Credit ending 4401 · Card", cafe.caption)
        assertEquals("dining", cafe.categoryId)
        assertTrue(cafe.canRecategorise)
        val person = s.transactions.first { it.id == "sms:u1:0" }
        assertEquals("Other", person.categoryLabel)
        // With one card selected the card name gives way to the rail.
        val aurora = build(SpendFilters(instrumentId = f.AURORA)).transactions.first { it.id == "sms:a1:0" }
        assertEquals("Dining", aurora.subtitle)
        assertEquals("Card · 6:42\u00A0PM", aurora.caption)
        // The row's split fields: the card (or the time with one card picked) beside the category, the rail under the amount.
        assertEquals("Aurora Credit ending\u00A04401", cafe.detail)
        assertEquals("Card", cafe.rail)
        assertEquals("Aurora", cafe.detailName)
        assertEquals("··4401", cafe.detailDigits)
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
        assertEquals("Harbor ··7720", s.cardLabel)
        assertEquals("Meridian ··778", build(SpendFilters(instrumentId = f.SAVINGS)).cardLabel)
        // The card and rail picked are on the chips; the hero caption does not repeat them.
        assertEquals("1 – 23 Dec", s.heroCaption.replace('\u00A0', ' '))
        assertEquals("Meridian bank account ending 778", SpendPresenter.cardLabel(dev.thecodepapaya.cardmaxxing.ui.common.Names(f.catalog, f.instruments), f.SAVINGS, medium = true))
        assertEquals("Meridian bank account ending 778", SpendPresenter.cardLabel(dev.thecodepapaya.cardmaxxing.ui.common.Names(f.catalog, f.instruments), f.SAVINGS, medium = false))
        val harbor = build().byCard.first { it.key == f.HARBOR.value }
        assertEquals("Harbor Credit ending 7720", harbor.label)
        // Drawn in two parts, so the name can ellipsize and the last four never do.
        assertEquals("Harbor Credit", harbor.name)
        assertEquals("ending 7720", harbor.digits)
        assertEquals("", build().byCategory.first().digits)
        assertEquals("Northwind credit card ending 9087", SpendPresenter.cardLabel(dev.thecodepapaya.cardmaxxing.ui.common.Names(f.catalog, f.instruments), f.NEW_CARD, medium = false))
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

    @Test fun aCategoryRowNarrowsTheScreenToThatCategory() {
        val all = build()
        val groceries = build(SpendFilters(category = "groceries"))
        assertTrue(groceries.filtered)
        assertEquals("Groceries", groceries.categoryLabel)
        assertTrue(groceries.transactions.isNotEmpty() && groceries.transactions.all { it.categoryId == "groceries" })
        assertEquals(all.transactions.filter { it.categoryId == "groceries" }.map { it.id }, groceries.transactions.map { it.id })
        assertEquals(all.byCategory.first { it.key == "groceries" }.amount, groceries.total)
        // "Other" (the empty key) is a category to pick, not the absence of a filter.
        val other = build(SpendFilters(category = ""))
        assertTrue(other.filtered)
        assertEquals("Other", other.categoryLabel)
        assertEquals(listOf("sms:u1:0"), other.transactions.map { it.id })
        assertEquals("Any category", all.categoryLabel)
    }

    @Test fun theCategoryFilterOffersWhatTheOtherFiltersLeave() {
        val all = build()
        assertEquals(all.byCategory.map { it.key to it.amount }, all.categoryFilters.map { it.key to it.amount })
        // Picking one does not empty the sheet it is changed from.
        assertEquals(all.categoryFilters, build(SpendFilters(category = "dining")).categoryFilters)
        // The picked one stays listed when another filter leaves nothing in it.
        val none = build(SpendFilters(rail = Rail.UPI, category = "dining"))
        assertTrue(none.transactions.isEmpty())
        assertEquals("₹0", none.categoryFilters.single { it.key == "dining" }.amount)
    }

    @Test fun aPaymentsTileHasItsCategorysColour() {
        for (s in listOf(build(), SpendPresenter.build(SpendFakeData.catalog, f.instruments, SpendFakeData.events, SpendFilters(), f.TODAY))) {
            val slots = s.byCategory.associate { it.key to it.seriesIndex }
            val shown = s.transactions.filter { it.categoryId.orEmpty() in slots }
            assertTrue(shown.isNotEmpty())
            shown.forEach { assertEquals(it.title, slots.getValue(it.categoryId.orEmpty()), it.categorySeries) }
        }
    }

    @Test fun hiddenCardsAreLeftOutOfEveryFigureAndList() {
        val hidden = f.instruments.map { if (it.id == f.HARBOR) it.copy(archived = true) else it }
        val s = SpendPresenter.build(f.catalog, hidden, f.events, SpendFilters(), f.TODAY)
        assertEquals("₹5,398", s.total)
        assertTrue(s.byCard.none { it.key == f.HARBOR.value })
        assertTrue(s.byCategory.none { it.key == "travel" })
        assertTrue(s.transactions.none { it.id == "sms:h1:0" })
        assertTrue(s.cardChoices.none { it.id == f.HARBOR })
        // Home and Spend say the same.
        assertEquals(s.total, HomePresenter.build(f.catalog, hidden, f.events, f.cycles, f.entitlements, 0, f.TODAY).spent!!.amount)
        assertFalse(SpendPresenter.build(f.catalog, f.instruments.map { it.copy(archived = true) }, f.events, SpendFilters(), f.TODAY).hasAnyActivity)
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

    @Test fun everySeedCategoryAndTheUncategorisedRowNeverShareASlot() {
        val ids = seedCategoryIds()
        // The previews and screenshots carry the seed's full list, so they cannot fall behind it.
        assertEquals(ids, dev.thecodepapaya.cardmaxxing.ui.preview.SpendFakeData.catalog.spendCategories.map { it.id })
        assertEquals(ids.size, dev.thecodepapaya.cardmaxxing.ui.preview.SpendFakeData.everyCategory.size)
        val order = SpendPresenter.categorySlots(ids)
        val slots = (ids + "").map { SpendPresenter.categorySlot(it, order) }
        assertEquals(ids.size + 1, slots.toSet().size)
        assertTrue(slots.all { it in 0 until 30 })
        // The common categories sit in the clear groups 0 and 1.
        listOf("telecom", "transport", "groceries", "dining", "online_shopping", "travel", "fuel", "utilities").forEach {
            assertTrue(it, order.getValue(it) < 12)
        }
        // Every slot reads as a colour in both themes: far from pure ink, the canvas and every other slot.
        fun c(v: Long) = androidx.compose.ui.graphics.Color(v)
        fun dist(x: androidx.compose.ui.graphics.Color, y: androidx.compose.ui.graphics.Color): Double {
            val d = doubleArrayOf((x.red - y.red) * 255.0, (x.green - y.green) * 255.0, (x.blue - y.blue) * 255.0)
            return Math.sqrt(d.sumOf { it * it })
        }
        val darkSeries = listOf(0xFF8E98FF, 0xFF45CDBE, 0xFFF0A25A, 0xFFC89AF5, 0xFF74B4F7, 0xFFF28AB3).map(::c)
        val lightSeries = listOf(0xFF4B53D9, 0xFF0C8A7D, 0xFFB8610C, 0xFF8840C2, 0xFF2F72CF, 0xFFB83570).map(::c)
        data class Theme(val dark: Boolean, val series: List<androidx.compose.ui.graphics.Color>, val canvas: androidx.compose.ui.graphics.Color, val ink: androidx.compose.ui.graphics.Color)
        for (t in listOf(Theme(true, darkSeries, c(0xFF060708), c(0xFFFFFFFF)), Theme(false, lightSeries, c(0xFFF3F3F5), c(0xFF000000)))) {
            val colours = (0 until 30).map { dev.thecodepapaya.cardmaxxing.ui.design.seriesTone(t.series, it % 6, it / 6, t.dark) }
            assertEquals(30, colours.toSet().size)
            colours.forEachIndexed { i, col ->
                assertTrue("dark=${t.dark} slot $i vs ink: ${dist(col, t.ink)}", dist(col, t.ink) >= MIN_FROM_EXTREME)
                assertTrue("dark=${t.dark} slot $i vs canvas: ${dist(col, t.canvas)}", dist(col, t.canvas) >= MIN_FROM_EXTREME)
                for (j in i + 1 until colours.size) assertTrue("dark=${t.dark} slots $i/$j: ${dist(col, colours[j])}", dist(col, colours[j]) >= MIN_APART)
            }
        }
    }

    @Test fun cardsOfOneHueGetDifferentTonesOverManyCards() {
        val ids = (0 until 20).map { dev.thecodepapaya.cardmaxxing.core.model.InstrumentId("card-$it") }
        val slots = SpendPresenter.cardSlots(ids)
        assertEquals(20, slots.values.toSet().size)
        assertEquals(slots, SpendPresenter.cardSlots(ids.reversed()))
    }
    private fun seedCategoryIds(): List<String> {
        val path = requireNotNull(System.getProperty("catalog.seed")) { "catalog.seed not set" }
        val root = kotlinx.serialization.json.Json.parseToJsonElement(java.io.File(path).readText()).jsonObject
        return root.getValue("spend_categories").jsonArray.map { it.jsonObject.getValue("id").jsonPrimitive.content }
    }

    private companion object { const val MIN_FROM_EXTREME = 80.0; const val MIN_APART = 30.0 }

    // ----- Other currencies (phone-data-model.md 8.8) -----

    private fun abroad(events: List<dev.thecodepapaya.cardmaxxing.core.model.Event> = SpendFakeData.events + SpendFakeData.abroad) =
        SpendPresenter.build(SpendFakeData.catalog, f.instruments, events, SpendFilters(), f.TODAY)

    @Test fun totalsHoldOnlyRupeesAndTheNoteSaysWhatIsLeftOut() {
        val open = SpendFakeData.abroad.take(2)
        val without = abroad(SpendFakeData.events)
        val with = abroad(SpendFakeData.events + open)
        assertEquals(without.total, with.total)
        assertEquals(null, without.heroNote)
        val note = with.heroNote!!.replace('\u00A0', ' ')
        assertTrue(note, "USD 25.00" in note && "EUR 14.50" in note && note.endsWith("not in rupees yet"))
    }

    @Test fun aForeignPaymentShowsItsOwnCurrencyUntilItsRupeesAreKnown() {
        val rows = abroad().transactions.associateBy { it.id.substringAfter(':').substringBefore(':') }
        fun row(id: String) = rows.getValue(id).let { listOf(it.amount, it.note, it.rupees?.value).map { t -> t?.replace('\u00A0', ' ') } }
        assertEquals(listOf("USD 25.00", "Not in rupees yet", ""), row("f01"))
        assertEquals("typed by the user: can be changed", listOf("₹2,104.55", "USD 25.00", "2104.55"), row("f03"))
        assertEquals("stated by the bank: stands", listOf("₹1,065.20", "GBP 9.99", null), row("f04"))
    }

    @Test fun anEstimateCountsAndSaysThatItIsOne() {
        val before = abroad(SpendFakeData.events)
        val s = abroad(SpendFakeData.events + SpendFakeData.estimated)
        fun paise(total: String) = total.filter { it.isDigit() || it == '.' }.toBigDecimal().movePointRight(2).longValueExact()
        assertEquals(241_827L + 150_008L - 172_075L, paise(s.total) - paise(before.total))
        assertEquals("Includes about ₹2,198 we estimated\n+ KWD 12.00 not in rupees yet", s.heroNote!!.replace('\u00A0', ' '))
        val rows = s.transactions.associateBy { it.id.substringAfter(':').substringBefore(':') }
        fun row(id: String) = rows.getValue(id).let { listOf(it.amount, it.note, it.rupees!!.value).map { t -> t.replace('\u00A0', ' ') } }
        assertEquals(listOf("≈ ₹2,418", "USD 25.00", ""), row("f05"))
        assertEquals("a refund", listOf("≈ +₹1,721", "JPY 3,000", ""), row("f07"))
        assertEquals("no rate", listOf("KWD 12.00", "Not in rupees yet", ""), row("f08"))
        assertEquals(listOf("+₹221"), abroad(SpendFakeData.estimated.slice(1..2)).days.map { it.total.removePrefix("≈ ") })
        fun basis(id: String) = rows.getValue(id).rupees!!.basis?.replace('\u00A0', ' ')
        assertEquals("USD 25.00 at the European Central Bank's rate for 22 Dec (USD 1 was ₹92.89), plus your card's 3.5% foreign currency fee and GST.", basis("f05"))
        assertTrue(basis("f06")!!.endsWith("for 18 Dec (EUR 1 was ₹99.35), plus 3.5% and GST because we don't know your card's foreign currency fee."))
        assertTrue(basis("f07")!!.endsWith("(JPY 100 was ₹57.36). Your card adds no foreign currency fee."))
        assertEquals(null, basis("f08"))
    }

    @Test fun aDayWithNothingInRupeesHasNoTotal() {
        assertEquals(listOf(""), abroad(SpendFakeData.abroad.take(1)).days.map { it.total })
    }

    @Test fun theRupeeFieldTakesAFigureAndNothingElse() {
        assertEquals("2104.55", RupeeInput.clean("₹2,104.559"))
        assertEquals("0.5", RupeeInput.clean(".5"))
        assertEquals("7", RupeeInput.clean("007"))
        assertEquals("999999999", RupeeInput.clean("99999999999"))
        assertEquals(listOf(210_455L, 210_450L, 210_400L, null, null), listOf("2104.55", "2104.5", "2104.", "", "0.00").map { RupeeInput.paise(it)?.value })
        assertEquals(listOf("2104.05", "2104"), listOf(210_405L, 210_400L).map { RupeeInput.of(dev.thecodepapaya.cardmaxxing.core.model.Paise(it)) })
    }
}
