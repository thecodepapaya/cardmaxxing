package dev.thecodepapaya.cardmaxxing

import android.content.res.Configuration
import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.thecodepapaya.cardmaxxing.shell.AppShell
import dev.thecodepapaya.cardmaxxing.theme.CardMaxxingTheme
import dev.thecodepapaya.cardmaxxing.theme.LocalThemeController
import dev.thecodepapaya.cardmaxxing.theme.ThemeController
import dev.thecodepapaya.cardmaxxing.theme.ThemePreference
import dev.thecodepapaya.cardmaxxing.ui.AppUi
import dev.thecodepapaya.cardmaxxing.ui.source.uiEnv

/**
 * The only activity. Everything else is Compose navigation inside [AppShell].
 *
 * Theme before first frame: the manifest theme is dark (window background, splash and system bars dark from the first
 * pixel). The stored [ThemePreference] is read before `super.onCreate`; if it resolves to light, the light window
 * theme is applied before any view exists, so neither choice flashes the other.
 */
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        val themePref = ThemePreference.get(this)
        val systemDark = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        val startDark = themePref.mode.value.isDark(systemDark)
        if (!startDark) setTheme(R.style.Theme_CardMaxxing_Light)
        super.onCreate(savedInstanceState)
        applySystemBars(startDark)
        val env = appContainer.uiEnv()
        setContent {
            val mode by themePref.mode.collectAsStateWithLifecycle()
            val dark = mode.isDark(isSystemInDarkTheme())
            LaunchedEffect(dark) { applySystemBars(dark) }
            val controller = remember(mode) { ThemeController(mode, themePref::set) }
            CompositionLocalProvider(LocalThemeController provides controller) {
                CardMaxxingTheme(darkTheme = dark) {
                    AppUi(env)
                }
            }
        }
    }

    /** Transparent bars over the app's own background; light icons on dark, dark icons on light. */
    private fun applySystemBars(dark: Boolean) {
        val style = if (dark) SystemBarStyle.dark(Color.TRANSPARENT) else SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
        enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
        window.setBackgroundDrawableResource(if (dark) R.color.canvas_dark else R.color.canvas_light)
    }
}
