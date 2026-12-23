package dev.thecodepapaya.cardmaxxing.ui.benefits

import dev.thecodepapaya.cardmaxxing.ui.design.ScreenshotTest
import android.app.Application
import androidx.compose.foundation.lazy.rememberLazyListState
import dev.thecodepapaya.cardmaxxing.ui.design.PHONE_QUALIFIERS
import dev.thecodepapaya.cardmaxxing.ui.preview.BenefitsPreviewData
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Renders the Benefits screen in every state, in dark, light and at font scale 1.3 (both themes).
 * Record with `./gradlew :app:recordRoborazziDebug --tests '*BenefitsScreenshotTest*'`;
 * PNGs: app/build/outputs/roborazzi/benefits_<state>_<variant>.png.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = PHONE_QUALIFIERS, application = Application::class)
class BenefitsScreenshotTest : ScreenshotTest() {
    // Tall cases render the whole scrolling list: the Robolectric window must be as tall as the capture.


    @Config(qualifiers = "w360dp-h3400dp-xhdpi")
    @Test fun populated() = captureVariants("benefits_populated", heightDp = 3400) { BenefitsScreen(BenefitsPreviewData.populated) }

    @Test fun populatedFirstScreen() = captureVariants("benefits_first_screen") { BenefitsScreen(BenefitsPreviewData.populated) }

    @Config(qualifiers = "w360dp-h1800dp-xhdpi")
    @Test fun basic() = captureVariants("benefits_basic", heightDp = 1800) { BenefitsScreen(BenefitsPreviewData.basic) }

    @Config(qualifiers = "w360dp-h1400dp-xhdpi")
    @Test fun usedUp() = captureVariants("benefits_used_up", heightDp = 1400) { BenefitsScreen(BenefitsPreviewData.usedUp) }

    /** Scrolled to the lounge directory: the list clamps the index to its end. */
    @Test fun searchNoMatch() = captureVariants("benefits_search_no_match") {
        BenefitsScreen(BenefitsPreviewData.noMatch, listState = rememberLazyListState(initialFirstVisibleItemIndex = 99))
    }

    @Test fun loungeDirectory() = captureVariants("benefits_lounges") {
        BenefitsScreen(BenefitsPreviewData.populated, listState = rememberLazyListState(initialFirstVisibleItemIndex = 12))
    }

    @Config(qualifiers = "w360dp-h1200dp-xhdpi")
    @Test fun pending() = captureVariants("benefits_pending", heightDp = 1200) { BenefitsScreen(BenefitsPreviewData.pending) }

    @Test fun loading() = captureVariants("benefits_loading") { BenefitsScreen(BenefitsPreviewData.loading) }

    @Test fun noCatalog() = captureVariants("benefits_no_catalog") { BenefitsScreen(BenefitsPreviewData.noCatalog) }

    @Test fun noCards() = captureVariants("benefits_no_cards") { BenefitsScreen(BenefitsPreviewData.noCards) }

    @Test fun unmatched() = captureVariants("benefits_unmatched") { BenefitsScreen(BenefitsPreviewData.unmatched, onOpenCards = {}) }

    @Test fun error() = captureVariants("benefits_error") { BenefitsScreen(BenefitsPreviewData.error) }
}
