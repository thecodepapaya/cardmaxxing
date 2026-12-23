package app.cccompare.android.ui.cards

import app.cccompare.android.ui.design.ScreenshotTest
import android.app.Application
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import app.cccompare.android.theme.CcTheme
import app.cccompare.android.theme.Radii
import app.cccompare.android.theme.Spacing
import app.cccompare.android.ui.design.PHONE_QUALIFIERS
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Renders the Cards screen in each state, in light, dark and at font scale 1.3.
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
        SheetFrame { MappingSheetContent(CardsPreviewStates.newCard, catalogReady = true, onConfirm = {}, onHide = {}, initialSelection = "nwb-pulse-upi-credit") }
    }

    @Test fun mappingSheetSearch() = captureVariants("cards_sheet_search") {
        SheetFrame { MappingSheetContent(CardsPreviewStates.newCard, catalogReady = true, onConfirm = {}, onHide = {}, initialQuery = "meridian") }
    }

    @Test fun mappingSheetNoCatalog() = captureVariants("cards_sheet_no_catalog") {
        SheetFrame { MappingSheetContent(CardsPreviewStates.newCardNoCatalog, catalogReady = false, onConfirm = {}, onHide = {}) }
    }
}

/**
 * A sheet as CcBottomSheet shows it: scrim above, card colour, 28dp top corners and the slim drag handle. The modal
 * window itself cannot be captured.
 */
@Composable
private fun SheetFrame(content: @Composable () -> Unit) {
    Box(
        Modifier.fillMaxSize().background(MaterialTheme.colorScheme.scrim.copy(alpha = if (CcTheme.colors.isDark) 0.6f else 0.32f)),
        contentAlignment = Alignment.BottomCenter,
    ) {
        Column(
            Modifier.fillMaxWidth().padding(top = 96.dp)
                .clip(RoundedCornerShape(topStart = Radii.xl, topEnd = Radii.xl)).background(CcTheme.colors.card),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(
                Modifier.padding(top = Spacing.md, bottom = Spacing.xs).size(width = 36.dp, height = 4.dp).clip(RoundedCornerShape(2.dp))
                    .background(MaterialTheme.colorScheme.outline.copy(alpha = 0.4f)),
            )
            content()
        }
    }
}
