package dev.thecodepapaya.cardmaxxing.ui.settings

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
 * Renders the settings screen in each state, in dark, light and at font scale 1.3 (both themes).
 * Record: `./gradlew :app:recordRoborazziDebug --tests '*SettingsScreenshotTest*'`;
 * PNGs: app/build/outputs/roborazzi/settings_<state>_<variant>.png.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = PHONE_QUALIFIERS, application = Application::class)
class SettingsScreenshotTest : ScreenshotTest() {
    private val s = SettingsPreviewStates

    @Test fun loading() = captureVariants("settings_loading") { SettingsScreen(s.loading) }

    @Test fun basic() = captureVariants("settings_basic") { SettingsScreen(s.basic) }

    @Config(qualifiers = TALL)
    @Test fun advanced() = captureVariants("settings_advanced", heightDp = 2150) { SettingsScreen(s.advanced) }

    @Config(qualifiers = TALL)
    @Test fun firstRun() = captureVariants("settings_first_run", heightDp = 1300) { SettingsScreen(s.firstRun) }

    @Test fun failed() = captureVariants("settings_failed") { SettingsScreen(s.failed) }

    @Config(qualifiers = TALL)
    @Test fun checking() = captureVariants("settings_checking", heightDp = 2150) { SettingsScreen(s.checking) }

    @Test fun overrideSheet() = captureVariants("settings_sheet", heightDp = 520) { Sheet(s.estimatedCycle) }

    @Test fun overrideSheetSet() = captureVariants("settings_sheet_set", heightDp = 560) { Sheet(s.overriddenCycle) }

    /** The sheet drawn in place (a modal sheet is a separate window, which the JVM render skips). */
    @androidx.compose.runtime.Composable
    private fun Sheet(row: CycleRow) {
        SheetPreview { StatementDaySheet(row, onSave = {}, onUseEstimate = {}) }
    }
}

/** A tall window, so the long advanced states render in one image. */
private const val TALL = "w360dp-h2150dp-xhdpi"
