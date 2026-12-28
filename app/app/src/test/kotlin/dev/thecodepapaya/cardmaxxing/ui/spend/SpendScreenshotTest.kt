package dev.thecodepapaya.cardmaxxing.ui.spend

import dev.thecodepapaya.cardmaxxing.ui.design.ScreenshotTest
import android.app.Application
import dev.thecodepapaya.cardmaxxing.ui.design.PHONE_QUALIFIERS
import dev.thecodepapaya.cardmaxxing.ui.design.SheetPreview
import dev.thecodepapaya.cardmaxxing.ui.preview.FakeData
import dev.thecodepapaya.cardmaxxing.ui.preview.CardDetailSamples
import dev.thecodepapaya.cardmaxxing.ui.preview.SpendFakeData
import dev.thecodepapaya.cardmaxxing.core.model.Rail
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.TextLayoutResult
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The Spend screen in each state, light, dark and font scale 1.3. Record with
 * `./gradlew :app:recordRoborazziDebug --tests '*SpendScreenshotTest*'`; PNGs: app/build/outputs/roborazzi/spend_<state>_<variant>.png.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = PHONE_QUALIFIERS, application = Application::class)
class SpendScreenshotTest : ScreenshotTest() {
    private fun build(filters: SpendFilters = SpendFilters(), events: List<dev.thecodepapaya.cardmaxxing.core.model.Event> = SpendFakeData.events) =
        SpendPresenter.build(SpendFakeData.catalog, FakeData.instruments, events, filters, FakeData.TODAY)

    /** The whole list on one tall phone, so every section can be checked at once. */
    @Config(qualifiers = "w360dp-h2400dp-xhdpi")
    @Test fun populated() = captureVariants("spend_populated", heightDp = 2400) { SpendScreen(build()) }

    /** "See all" with a spend in each of the 23 categories: no two rows share a colour. */
    @Config(qualifiers = "w360dp-h2400dp-xhdpi")
    @Test fun seeAll() = captureVariants("spend_see_all", heightDp = 2400) {
        SpendScreen(build(events = SpendFakeData.everyCategory), initialShowAll = true)
    }

    @Test fun firstScreen() = captureVariants("spend_fold") { SpendScreen(build()) }

    @Config(qualifiers = "w360dp-h1000dp-xhdpi")
    @Test fun oneCardOnUpi() = captureVariants("spend_filtered", heightDp = 1000) {
        SpendScreen(build(SpendFilters(instrumentId = FakeData.HARBOR, rail = Rail.UPI)))
    }

    /** The whole screen of a short list, down to what is left out of the total. */
    @Config(qualifiers = "w360dp-h1800dp-xhdpi")
    @Test fun footnote() = captureVariants("spend_footnote", heightDp = 1800) {
        SpendScreen(build(SpendFilters(rail = Rail.UPI, instrumentId = FakeData.HARBOR)))
    }

    @Test fun loading() = captureVariants("spend_loading") { SpendScreen(SpendUiState()) }

    @Test fun error() = captureVariants("spend_error") { SpendScreen(SpendUiState(loading = false, error = true)) }

    @Test fun firstRun() = captureVariants("spend_first_run") { SpendScreen(build(events = emptyList())) }

    /** Nothing seen and SMS access off: both ways on. */
    @Test fun firstRunSmsOff() = captureVariants("spend_first_run_sms_off") { SpendScreen(build(events = emptyList()), smsOff = true) }

    /** A category row tapped: its chip, its total, its payments. */
    @Config(qualifiers = "w360dp-h1000dp-xhdpi")
    @Test fun oneCategory() = captureVariants("spend_category", heightDp = 1000) { SpendScreen(build(SpendFilters(category = "dining"))) }

    @Test fun categoryFilterSheet() = captureVariants("spend_sheet_category_filter", heightDp = 640) {
        SheetPreview { CategoryFilterSheet(build(SpendFilters(category = "dining"))) {} }
    }

    @Test fun emptyPeriod() = captureVariants("spend_empty_period") { SpendScreen(build(SpendFilters(period = SpendPeriod.LAST_MONTH))) }

    @Test fun emptyFiltered() = captureVariants("spend_empty_filtered") {
        SpendScreen(build(SpendFilters(instrumentId = FakeData.COMPASS, rail = Rail.UPI)))
    }

    @Test fun categorySheet() = captureVariants("spend_sheet_category", heightDp = 640) {
        val s = build()
        SheetPreview { CategorySheet(s.transactions.first { it.title == "Blue Kettle Cafe" }, s.categoryChoices) {} }
    }

    @Test fun cardSheet() = captureVariants("spend_sheet_card", heightDp = 560) {
        SheetPreview { CardSheet(build(SpendFilters(instrumentId = FakeData.AURORA))) {} }
    }

    @Test fun periodSheet() = captureVariants("spend_sheet_period", heightDp = 480) {
        SheetPreview { PeriodSheet(build()) {} }
    }

    /** The breakdown switched to "Card". */
    @Config(qualifiers = "w360dp-h1400dp-xhdpi")
    @Test fun byCard() = captureVariants("spend_by_card", heightDp = 1400) { SpendScreen(build(), initialBreakdown = 1) }

    /**
     * Filter change (all rails → UPI): the hero counts down to the UPI total, the breakdown's rows cross-fade
     * together on their card and payments slide to their new places while card-only ones fade out. Nothing pops.
     */
    @Config(qualifiers = "w360dp-h1400dp-xhdpi")
    @Test fun filterChangeFilmstrip() {
        var filters by mutableStateOf(SpendFilters())
        captureFilmstrip(
            "spend_filter_change",
            frames = listOf(0L, 50L, 100L, 200L, 300L, 450L, 700L, 1000L),
            heightDp = 1400,
            action = { filters = SpendFilters(rail = Rail.UPI) },
        ) { SpendScreen(build(filters)) }
    }

    /** A category correction landing: only the row's category label cross-fades ("Dining" → "Travel"). */
    @Config(qualifiers = "w360dp-h1200dp-xhdpi")
    @Test fun categorySwapFilmstrip() {
        val base = build(SpendFilters(instrumentId = FakeData.HARBOR))
        var state by mutableStateOf(base)
        captureFilmstrip(
            "spend_category_swap",
            frames = listOf(0L, 40L, 80L, 120L, 180L, 250L, 400L),
            heightDp = 1200,
            action = {
                val first = base.days.flatMap { it.transactions }.first { it.canRecategorise && it.categoryId != "travel" }
                val changed = first.copy(categoryId = "travel", categoryLabel = "Travel", subtitle = "Travel")
                state = base.copy(
                    transactions = base.transactions.map { if (it.id == first.id) changed else it },
                    days = base.days.map { d -> d.copy(transactions = d.transactions.map { if (it.id == first.id) changed else it }) },
                )
            },
        ) { SpendScreen(state) }
    }

    /** Loading → content: the skeleton fades out while the hero, split and rows rise in and the total counts up. */
    @Test fun loadToContentFilmstrip() {
        var state by mutableStateOf(SpendUiState())
        captureFilmstrip(
            "spend_load",
            frames = listOf(0L, 50L, 100L, 200L, 300L, 450L, 700L, 1000L),
            action = { state = build() },
        ) { SpendScreen(state) }
    }

    private val abroad = SpendFakeData.events + SpendFakeData.estimated + SpendFakeData.abroad.drop(2)

    /** Payments abroad: two and a refund estimated, one with no rate, one the user gave the rupees of, one the bank did. */
    @Config(qualifiers = "w360dp-h2400dp-xhdpi")
    @Test fun otherCurrencies() = captureVariants("spend_other_currencies", heightDp = 2400) {
        SpendScreen(build(events = abroad))
    }

    private fun abroadRow(id: String) = build(events = abroad).let { s -> s.transactions.first { id in it.id } to s.categoryChoices }

    @Test fun rupeesSheet() = captureVariants("spend_sheet_rupees", heightDp = 720) {
        val (row, choices) = abroadRow("f08")
        SheetPreview { CategorySheet(row, choices) {} }
    }

    @Test fun rupeesSheetEstimated() = captureVariants("spend_sheet_rupees_estimated", heightDp = 720) {
        val (row, choices) = abroadRow("f05")
        SheetPreview { CategorySheet(row, choices) {} }
    }

    @Test fun rupeesSheetEstimatedWithTheDefaultFee() = captureVariants("spend_sheet_rupees_default_fee", heightDp = 720) {
        val (row, choices) = abroadRow("f06")
        SheetPreview { CategorySheet(row, choices) {} }
    }

    /** The narrowest phone at the largest text: how it was paid ("Harbor Credit ending 7720 · Card") is never cut, and "Save" can be reached. */
    private fun tightSheet(name: String, id: String) {
        val (row, choices) = abroadRow(id)
        captureTight(name) { SheetPreview { CategorySheet(row, choices) {} } }
        val drawn = ArrayList<TextLayoutResult>()
        composeRule.onNodeWithText(row.caption).performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(drawn) }
        val text = drawn.single()
        assertFalse("${row.caption} is cut", (0 until text.lineCount).any(text::isLineEllipsized))
        composeRule.onNodeWithText("Save").performScrollTo().assertIsDisplayed().assertHeightIsAtLeast(48.dp)
    }

    @Test fun rupeesSheetEstimatedTight() = tightSheet("spend_sheet_rupees_estimated", "f05")

    @Test fun rupeesSheetDefaultFeeTight() = tightSheet("spend_sheet_rupees_default_fee", "f06")

    @Test fun rupeesSheetSetByTheUser() = captureVariants("spend_sheet_rupees_set", heightDp = 720) {
        val (row, choices) = abroadRow("f03")
        SheetPreview { CategorySheet(row, choices) {} }
    }

    /** A payment the user said was a spend (P98): the way back, then its category. */
    private fun saidSpend() = build(events = FakeData.events + CardDetailSamples.saidSpend)

    @Composable
    private fun SaidSpendSheet(s: SpendUiState) = SheetPreview { CategorySheet(s.transactions.first { it.move != null }, s.categoryChoices) {} }

    @Test fun saidSpendSheet() = captureVariants("spend_sheet_said_spend", heightDp = 720) { SaidSpendSheet(saidSpend()) }

    @Test fun saidSpendSheetTight() = captureTight("spend_sheet_said_spend") { SaidSpendSheet(saidSpend()) }
}
