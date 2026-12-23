package dev.thecodepapaya.cardmaxxing.ui.home

import dev.thecodepapaya.cardmaxxing.ui.design.ScreenshotTest
import android.app.Application
import androidx.compose.foundation.lazy.rememberLazyListState
import dev.thecodepapaya.cardmaxxing.ui.design.PHONE_QUALIFIERS
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Renders Home in each state, in dark, light and at font scale 1.3 (both themes), from synthetic preview data.
 * Record with `./gradlew :app:recordRoborazziDebug --tests '*HomeScreenshotTest*'`;
 * PNGs: app/build/outputs/roborazzi/home_<state>_<variant>.png. A plain `testDebugUnitTest` runs the same
 * compositions without writing files, so this also guards every state against crashes.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = PHONE_QUALIFIERS, application = Application::class)
class HomeScreenshotTest : ScreenshotTest() {

    @Test fun populatedFirstScreen() = captureVariants("home_populated") { HomeScreen(HomePreviewStates.populated()) }

    /** The middle of the populated screen: scrolled so the benefits section is at the top. */
    @Test fun populatedScrolled() = captureVariants("home_populated_scrolled") {
        HomeScreen(HomePreviewStates.populated(), listState = rememberLazyListState(initialFirstVisibleItemIndex = 2))
    }

    @Test fun populatedBottom() = captureVariants("home_populated_bottom") {
        HomeScreen(HomePreviewStates.populated(), listState = rememberLazyListState(initialFirstVisibleItemIndex = 6))
    }

    @Test fun settled() = captureVariants("home_settled") { HomeScreen(HomePreviewStates.settled()) }

    /** Dues lead the screen, so the overdue (red) and near (amber) bills show on the first screen. */
    @Test fun overdue() = captureVariants("home_overdue") { HomeScreen(HomePreviewStates.overdue()) }

    @Test fun loading() = captureVariants("home_loading") { HomeScreen(HomePreviewStates.loading()) }

    @Test fun empty() = captureVariants("home_empty") { HomeScreen(HomePreviewStates.empty()) }

    @Test fun error() = captureVariants("home_error") { HomeScreen(HomePreviewStates.error()) }

    @Test fun catalogPending() = captureVariants("home_catalog_pending") { HomeScreen(HomePreviewStates.catalogPending()) }

    @Test fun noBenefits() = captureVariants("home_no_benefits") { HomeScreen(HomePreviewStates.noBenefits()) }
}
