package app.cccompare.android.ui.home

import android.app.Application
import app.cccompare.android.ui.design.PHONE_QUALIFIERS
import app.cccompare.android.ui.design.captureVariants
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Renders Home in each state, in light, dark and at font scale 1.3, from synthetic preview data.
 * Record with `./gradlew :app:recordRoborazziDebug --tests '*HomeScreenshotTest*'`;
 * PNGs: app/build/outputs/roborazzi/home_<state>_<variant>.png. A plain `testDebugUnitTest` runs the same
 * compositions without writing files, so this also guards every state against crashes.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = PHONE_QUALIFIERS, application = Application::class)
class HomeScreenshotTest {

    @Test fun populatedFirstScreen() = captureVariants("home_populated") { HomeScreen(HomePreviewStates.populated()) }

    @Test fun populatedFullLength() = captureVariants("home_populated_full", heightDp = 1800) { HomeScreen(HomePreviewStates.populated()) }

    @Test fun settled() = captureVariants("home_settled", heightDp = 1400) { HomeScreen(HomePreviewStates.settled()) }

    @Test fun overdue() = captureVariants("home_overdue", heightDp = 1200) { HomeScreen(HomePreviewStates.overdue()) }

    @Test fun loading() = captureVariants("home_loading") { HomeScreen(HomePreviewStates.loading()) }

    @Test fun empty() = captureVariants("home_empty") { HomeScreen(HomePreviewStates.empty()) }

    @Test fun error() = captureVariants("home_error") { HomeScreen(HomePreviewStates.error()) }

    @Test fun catalogPending() = captureVariants("home_catalog_pending", heightDp = 1000) { HomeScreen(HomePreviewStates.catalogPending()) }

    @Test fun noBenefits() = captureVariants("home_no_benefits", heightDp = 1000) { HomeScreen(HomePreviewStates.noBenefits()) }
}
