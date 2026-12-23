package dev.thecodepapaya.cardmaxxing.ui.cards

import dev.thecodepapaya.cardmaxxing.ui.design.ScreenshotTest
import android.app.Application
import dev.thecodepapaya.cardmaxxing.ui.design.SheetPreview
import dev.thecodepapaya.cardmaxxing.ui.design.PHONE_QUALIFIERS
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Renders the Cards screen in each state, in dark, light and at font scale 1.3 (both themes).
 * Record with `./gradlew :app:recordRoborazziDebug --tests '*CardsScreenshotTest*'`;
 * PNGs: app/build/outputs/roborazzi/cards_<state>_<variant>.png.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = PHONE_QUALIFIERS, application = Application::class)
class CardsScreenshotTest : ScreenshotTest() {

    @Test fun populated() = captureVariants("cards_populated") { CardsScreen(CardsPreviewStates.populated) }

    @Test fun busy() = captureVariants("cards_busy") { CardsScreen(CardsPreviewStates.busy) }

    /** The bottom of [CardsPreviewStates.busy]: accounts and the hidden list, opened. */
    @Test fun hiddenOpen() = captureVariants("cards_hidden_open") {
        CardsScreen(CardsPreviewStates.busyBottom, initialHiddenExpanded = true)
    }

    @Test fun hiddenClosed() = captureVariants("cards_hidden_closed") { CardsScreen(CardsPreviewStates.busyBottom) }

    @Test fun loading() = captureVariants("cards_loading") { CardsScreen(CardsPreviewStates.loading) }

    @Test fun empty() = captureVariants("cards_empty") { CardsScreen(CardsPreviewStates.empty) }

    @Test fun error() = captureVariants("cards_error") { CardsScreen(CardsPreviewStates.error) }

    @Test fun catalogNotDownloaded() = captureVariants("cards_no_catalog") { CardsScreen(CardsPreviewStates.noCatalog) }

    @Test fun onlyNewCard() = captureVariants("cards_only_new") { CardsScreen(CardsPreviewStates.onlyNew) }

    @Test fun mappingSheet() = captureVariants("cards_sheet") {
        SheetPreview { MappingSheetContent(CardsPreviewStates.newCard, catalogReady = true, onConfirm = {}, onHide = {}, initialSelection = "nwb-pulse-upi-credit") }
    }

    @Test fun mappingSheetSearch() = captureVariants("cards_sheet_search") {
        SheetPreview { MappingSheetContent(CardsPreviewStates.newCard, catalogReady = true, onConfirm = {}, onHide = {}, initialQuery = "meridian") }
    }

    @Test fun mappingSheetNoCatalog() = captureVariants("cards_sheet_no_catalog") {
        SheetPreview { MappingSheetContent(CardsPreviewStates.newCardNoCatalog, catalogReady = false, onConfirm = {}, onHide = {}) }
    }
}
