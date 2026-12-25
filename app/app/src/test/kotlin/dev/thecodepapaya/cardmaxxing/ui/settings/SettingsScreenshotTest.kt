package dev.thecodepapaya.cardmaxxing.ui.settings

import dev.thecodepapaya.cardmaxxing.ui.design.ScreenshotTest
import android.app.Application
import dev.thecodepapaya.cardmaxxing.ui.design.SheetPreview
import dev.thecodepapaya.cardmaxxing.ui.design.PHONE_QUALIFIERS
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import dev.thecodepapaya.cardmaxxing.theme.CardMaxxingTheme
import dev.thecodepapaya.cardmaxxing.theme.LocalThemeController
import dev.thecodepapaya.cardmaxxing.theme.Spacing
import dev.thecodepapaya.cardmaxxing.theme.ThemeController
import dev.thecodepapaya.cardmaxxing.theme.ThemeMode
import dev.thecodepapaya.cardmaxxing.ui.design.ThemeCrossfade
import dev.thecodepapaya.cardmaxxing.ui.design.rememberThemeCrossfadeState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsDisplayed
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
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

    @Test fun error() = captureVariants("settings_error") { SettingsScreen(s.error) }

    @Config(qualifiers = TALL)
    @Test fun missed() = captureVariants("settings_missed", heightDp = 2200) { SettingsScreen(s.missed) }

    @Config(qualifiers = TALL)
    @Test fun basic() = captureVariants("settings_basic", heightDp = 2200) { SettingsScreen(s.basic) }

    @Config(qualifiers = "w360dp-h3400dp-xhdpi")
    @Test fun advanced() {
        captureVariants("settings_advanced", heightDp = 3400) { SettingsScreen(s.advanced) }
        // The end of the screen, in the last variant (large text): cut off, the image would not show the pack's version.
        composeRule.onNodeWithText("SMS formats").assertIsDisplayed()
    }

    @Config(qualifiers = TALL)
    @Test fun firstRun() = captureVariants("settings_first_run", heightDp = 2400) { SettingsScreen(s.firstRun) }

    @Config(qualifiers = TALL)
    @Test fun failed() = captureVariants("settings_failed", heightDp = 2200) { SettingsScreen(s.failed) }

    @Config(qualifiers = TALL)
    @Test fun checking() = captureVariants("settings_checking", heightDp = 2400) { SettingsScreen(s.checking) }

    @Test fun overrideSheet() = captureVariants("settings_sheet", heightDp = 520) { Sheet(s.estimatedCycle) }

    @Test fun overrideSheetSet() = captureVariants("settings_sheet_set", heightDp = 560) { Sheet(s.overriddenCycle) }

    /** Bill dates with a card that is not listed and one from a bank nobody listed. */
    @Config(qualifiers = TALL)
    @Test fun anyCard() = captureVariants("settings_any_card", heightDp = 2400) { SettingsScreen(s.anyCard) }

    /** The bill date sheet for a card whose bank is not on the list: the second, optional field "Pay by". */
    @Test fun payBySheet() = captureVariants("settings_sheet_pay_by", heightDp = 640) { Sheet(s.payByCycle) }

    @Test fun payBySheetSet() = captureVariants("settings_sheet_pay_by_set", heightDp = 700) { Sheet(s.payBySetCycle) }

    @Test fun licences() = captureVariants("settings_licences", heightDp = 800) {
        SheetPreview {
            LicencesSheet(SettingsPresenter.licences, initiallyOpen = "inter", readText = { LICENCE_SAMPLE })
        }
    }

    // ----- Filmstrips ------------------------------------------------------------------------------------------------

    /** Opening Diagnostics (debug builds): the section springs open, its blocks rise in, the confidence bars fill. */
    @Config(qualifiers = TALL)
    @Test fun advancedRevealStrip() {
        var state by mutableStateOf(s.basic.copy(showDiagnostics = true))
        captureFilmstrip(
            "settings_advanced_reveal",
            frames = listOf(0L, 80L, 160L, 250L, 400L, 700L, 1000L),
            heightDp = 2400,
            action = { composeRule.onNodeWithText("Diagnostics").performClick() },
        ) { SettingsScreen(state, onAdvanced = { state = state.copy(showAdvanced = it) }) }
    }

    /** Check for updates finishing: the status cross-fades from checking to up to date and the spinner gives way. */
    @Config(qualifiers = TALL)
    @Test fun syncResultStrip() {
        var state by mutableStateOf(s.basic.copy(sync = s.checking.sync))
        captureFilmstrip(
            "settings_sync_result",
            frames = listOf(0L, 50L, 100L, 150L, 250L, 400L),
            heightDp = 2200,
            action = { state = s.basic },
        ) { SettingsScreen(state) }
    }

    /** Dark → Light from the theme control: the whole window cross-fades instead of flashing. */
    @Test fun themeCrossfadeStrip() {
        var mode by mutableStateOf(ThemeMode.Dark)
        var scope: CoroutineScope? = null
        var change: (() -> Unit)? = null
        captureFilmstrip(
            "settings_theme_crossfade",
            frames = listOf(0L, 50L, 100L, 200L, 300L, 450L),
            heightDp = 800,
            action = { change!!() },
        ) {
            val fade = rememberThemeCrossfadeState()
            scope = rememberCoroutineScope()
            change = { scope!!.launch { fade.change { mode = ThemeMode.Light } } }
            ThemeCrossfade(fade) {
                CardMaxxingTheme(darkTheme = mode == ThemeMode.Dark, reduceMotion = false) {
                    CompositionLocalProvider(LocalThemeController provides ThemeController(mode) { mode = it }) {
                        SettingsScreen(s.basic)
                    }
                }
            }
        }
    }

    /** The sheet drawn in place (a modal sheet is a separate window, which the JVM render skips). */
    @androidx.compose.runtime.Composable
    private fun Sheet(row: CycleRow) {
        SheetPreview { StatementDaySheet(row, onSave = {}, onUseEstimate = {}) }
    }
}

private val LICENCE_SAMPLE = """Copyright (c) 2016 The Inter Project Authors (https://github.com/rsms/inter)

This Font Software is licensed under the SIL Open Font License, Version 1.1.
This license is copied below, and is also available with a FAQ at:
http://scripts.sil.org/OFL"""

/** A tall window, so the long advanced states render in one image. */
private const val TALL = "w360dp-h2400dp-xhdpi"
