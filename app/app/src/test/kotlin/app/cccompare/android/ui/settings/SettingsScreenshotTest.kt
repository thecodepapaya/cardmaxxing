package app.cccompare.android.ui.settings

import app.cccompare.android.ui.design.ScreenshotTest
import android.app.Application
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import app.cccompare.android.theme.CcTheme
import app.cccompare.android.ui.design.PHONE_QUALIFIERS
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Renders the settings screen in each state, in light, dark and at font scale 1.3.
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

    /** The sheet body as the bottom sheet shows it (a modal sheet is a separate window, which the JVM render skips). */
    @androidx.compose.runtime.Composable
    private fun Sheet(row: CycleRow) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
            Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)).background(CcTheme.colors.card)) {
                StatementDaySheet(row, onSave = {}, onUseEstimate = {}, modifier = Modifier.padding(top = 24.dp))
            }
        }
    }
}

/** A tall window, so the long advanced states render in one image. */
private const val TALL = "w360dp-h2150dp-xhdpi"
