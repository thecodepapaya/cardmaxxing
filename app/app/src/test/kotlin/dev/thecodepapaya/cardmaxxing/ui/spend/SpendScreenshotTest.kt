package dev.thecodepapaya.cardmaxxing.ui.spend

import dev.thecodepapaya.cardmaxxing.ui.design.ScreenshotTest
import android.app.Application
import dev.thecodepapaya.cardmaxxing.ui.design.PHONE_QUALIFIERS
import dev.thecodepapaya.cardmaxxing.ui.design.SheetPreview
import dev.thecodepapaya.cardmaxxing.ui.preview.FakeData
import dev.thecodepapaya.cardmaxxing.ui.preview.SpendFakeData
import dev.thecodepapaya.cardmaxxing.core.model.Rail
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
    private fun build(filters: SpendFilters = SpendFilters(), catalog: Boolean = true, events: List<dev.thecodepapaya.cardmaxxing.core.model.Event> = SpendFakeData.events) =
        SpendPresenter.build(if (catalog) SpendFakeData.catalog else null, FakeData.instruments, events, filters, FakeData.TODAY)

    /** The whole list on one tall phone, so every section can be checked at once. */
    @Config(qualifiers = "w360dp-h2400dp-xhdpi")
    @Test fun populated() = captureVariants("spend_populated", heightDp = 2400) { SpendScreen(build()) }

    @Test fun firstScreen() = captureVariants("spend_fold") { SpendScreen(build()) }

    @Config(qualifiers = "w360dp-h1000dp-xhdpi")
    @Test fun oneCardOnUpi() = captureVariants("spend_filtered", heightDp = 1000) {
        SpendScreen(build(SpendFilters(instrumentId = FakeData.HARBOR, rail = Rail.UPI)))
    }

    @Test fun loading() = captureVariants("spend_loading") { SpendScreen(SpendUiState()) }

    @Test fun error() = captureVariants("spend_error") { SpendScreen(SpendUiState(loading = false, error = true)) }

    @Test fun firstRun() = captureVariants("spend_first_run") { SpendScreen(build(events = emptyList())) }

    @Test fun emptyPeriod() = captureVariants("spend_empty_period") { SpendScreen(build(SpendFilters(period = SpendPeriod.LAST_MONTH))) }

    @Test fun emptyFiltered() = captureVariants("spend_empty_filtered") {
        SpendScreen(build(SpendFilters(instrumentId = FakeData.COMPASS, rail = Rail.UPI)))
    }

    @Config(qualifiers = "w360dp-h1400dp-xhdpi")
    @Test fun catalogMissing() = captureVariants("spend_no_catalog", heightDp = 1400) {
        SpendScreen(build(catalog = false, events = FakeData.events))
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
}
