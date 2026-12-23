package dev.thecodepapaya.cardmaxxing.ui.cards

import dev.thecodepapaya.cardmaxxing.ui.design.ScreenshotTest
import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.performTextInput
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

    @Test fun mappingSheetDone() = captureVariants("cards_sheet_done") {
        SheetPreview { MappingSheetContent(CardsPreviewStates.newCard, catalogReady = true, onConfirm = {}, onHide = {}, initialDone = "nwb-pulse-upi-credit") }
    }

    /** The screen's first frame: title, then the new-card hero (its face shines once), then each row, staggered. */
    @Test fun entranceFilmstrip() = captureFilmstrip("cards_entrance", frames = listOf(0L, 60L, 120L, 200L, 320L, 480L, 800L, 1300L)) {
        CardsScreen(CardsPreviewStates.populated)
    }

    /** A new card set up: the hero cross-fades into a row and travels down into Credit cards; the rest make room. */
    @Test fun setUpFilmstrip() {
        var state by mutableStateOf(CardsPreviewStates.populated)
        captureFilmstrip("cards_set_up", frames = listOf(0L, 50L, 100L, 150L, 250L, 400L, 700L), action = { state = CardsPreviewStates.populatedMapped }) {
            CardsScreen(state)
        }
    }

    /** "Use this card": the picker gives way to the confirmation, the card face pops in with its check. */
    @Test fun sheetDoneFilmstrip() = captureFilmstrip(
        "cards_sheet_done",
        frames = listOf(0L, 60L, 120L, 200L, 320L, 480L, 800L, 1300L),
        action = { composeRule.onNodeWithText("Use this card").performClick() },
    ) {
        SheetPreview { MappingSheetContent(CardsPreviewStates.newCard, catalogReady = true, onConfirm = {}, onHide = {}, initialSelection = "nwb-pulse-upi-credit") }
    }

    /** Opening the hidden list: the chevron turns, the note fades, the hidden rows fade in under it. */
    @Test fun hiddenToggleFilmstrip() = captureFilmstrip(
        "cards_hidden_toggle",
        frames = listOf(0L, 50L, 100L, 150L, 250L, 400L, 700L),
        action = { composeRule.onNodeWithContentDescription("Show hidden cards").performClick() },
    ) {
        CardsScreen(CardsPreviewStates.busyBottom)
    }

    /** Typing in the picker: rows that stop matching fade out and the rest slide up. */
    @Test fun searchFilmstrip() = captureFilmstrip(
        "cards_sheet_search",
        frames = listOf(0L, 50L, 100L, 150L, 250L, 400L, 700L),
        action = { composeRule.onNode(hasSetTextAction()).performTextInput("meridian") },
    ) {
        SheetPreview { MappingSheetContent(CardsPreviewStates.newCard, catalogReady = true, onConfirm = {}, onHide = {}) }
    }

    @Test fun mappingSheetNoCatalog() = captureVariants("cards_sheet_no_catalog") {
        SheetPreview { MappingSheetContent(CardsPreviewStates.newCardNoCatalog, catalogReady = false, onConfirm = {}, onHide = {}) }
    }
}
