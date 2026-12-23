package dev.thecodepapaya.cardmaxxing.ui.benefits

import dev.thecodepapaya.cardmaxxing.ui.design.ScreenshotTest
import android.app.Application
import androidx.compose.foundation.lazy.rememberLazyListState
import dev.thecodepapaya.cardmaxxing.ui.design.PHONE_QUALIFIERS
import dev.thecodepapaya.cardmaxxing.ui.preview.BenefitsPreviewData
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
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

    /** Two cards opened: the status chip and the engine's shortened reason revealed under the figure. */
    @Config(qualifiers = "w360dp-h1600dp-xhdpi")
    @Test fun expanded() = captureVariants("benefits_expanded", heightDp = 1600) {
        val p = BenefitsPreviewData.populated
        BenefitsScreen(p, initiallyExpanded = listOf(p.loungeEntitlements.first().key, p.loungeEntitlements.last().key, p.otherBenefits.first().key))
    }

    /** First appearance: hero counts roll up, cards rise in one after another, progress fills. */
    @Test fun entranceFilmstrip() = captureFilmstrip("benefits_entrance", frames = listOf(0L, 60L, 120L, 200L, 300L, 450L, 700L, 1000L)) {
        BenefitsScreen(BenefitsPreviewData.populated)
    }

    /** Tapping a benefit card: the chevron turns and the reason springs open below the count. */
    @Test fun expandFilmstrip() = captureFilmstrip(
        "benefits_expand",
        frames = listOf(0L, 50L, 100L, 150L, 250L, 400L, 700L),
        action = { composeRule.onAllNodesWithText("Domestic airport lounge access")[0].performClick() },
    ) { BenefitsScreen(BenefitsPreviewData.populated) }

    /** "Log a visit": the button sinks and springs back, then the engine's new count rolls 2 → 1 in card and hero. */
    @Test fun logVisitFilmstrip() {
        val before = BenefitsPreviewData.populated
        val after = BenefitsPreviewData.afterLog
        var state by mutableStateOf(before)
        captureFilmstrip(
            "benefits_log_visit",
            frames = listOf(0L, 60L, 120L, 150L, 180L, 220L, 280L, 400L, 700L),
            action = { composeRule.onAllNodesWithText("Log a visit")[0].performTouchInput { down(center) } },
            events = mapOf(100L to { composeRule.onAllNodesWithText("Log a visit")[0].performTouchInput { up() }; state = after }),
        ) { BenefitsScreen(state) }
    }
}
