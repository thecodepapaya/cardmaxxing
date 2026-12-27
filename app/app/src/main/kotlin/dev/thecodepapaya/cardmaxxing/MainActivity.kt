package dev.thecodepapaya.cardmaxxing

import android.content.Intent
import android.content.res.Configuration
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.ViewTreeObserver
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.withFrameNanos
import dev.thecodepapaya.cardmaxxing.ui.design.ThemeCrossfade
import dev.thecodepapaya.cardmaxxing.ui.design.rememberThemeCrossfadeState
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.thecodepapaya.cardmaxxing.shell.AppShell
import dev.thecodepapaya.cardmaxxing.shell.LaunchTarget
import dev.thecodepapaya.cardmaxxing.shell.TopLevelDestination
import dev.thecodepapaya.cardmaxxing.sms.NotificationInstrumentNotifier
import dev.thecodepapaya.cardmaxxing.theme.CardMaxxingTheme
import dev.thecodepapaya.cardmaxxing.theme.LocalThemeController
import dev.thecodepapaya.cardmaxxing.theme.ThemeController
import dev.thecodepapaya.cardmaxxing.theme.ThemePreference
import dev.thecodepapaya.cardmaxxing.theme.rememberSystemReduceMotion
import dev.thecodepapaya.cardmaxxing.ui.AppUi
import dev.thecodepapaya.cardmaxxing.ui.source.uiEnv

/**
 * The only activity. Everything else is Compose navigation inside [AppShell].
 *
 * Theme before first frame: the manifest theme is dark (window background, splash and system bars dark from the first
 * pixel). The stored [ThemePreference] is read before `super.onCreate`; if it resolves to light, the light window
 * theme is applied before any view exists, so neither choice flashes the other. The system draws the splash screen
 * before this process runs, so it is told the theme to use next time ([rememberSplashTheme]).
 */
class MainActivity : ComponentActivity() {
    /** False while the launch screen should stay up: until the app knows whether to open onboarding or Home. */
    private var firstScreenKnown = false

    override fun onCreate(savedInstanceState: Bundle?) {
        val themePref = ThemePreference.get(this)
        val systemDark = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        val startDark = themePref.mode.value.isDark(systemDark)
        if (!startDark) setTheme(R.style.Theme_CardMaxxing_Light)
        super.onCreate(savedInstanceState)
        // Only a fresh start: after a rotation the intent is the old one and the user may have moved on.
        if (savedInstanceState == null) openFrom(intent)
        applySystemBars(startDark)
        rememberSplashTheme(startDark)
        val env = appContainer.uiEnv()
        setContent {
            LaunchedEffect(Unit) {
                withTimeoutOrNull(FIRST_SCREEN_TIMEOUT_MS) { env.source.onboardingDone.firstOrNull() }
                // AppUi reads the same flow: give it the frames to put the first screen in place.
                repeat(2) { withFrameNanos {} }
                firstScreenKnown = true
            }
            val mode by themePref.mode.collectAsStateWithLifecycle()
            val systemDark = isSystemInDarkTheme()
            val dark = mode.isDark(systemDark)
            LaunchedEffect(dark) {
                applySystemBars(dark)
                rememberSplashTheme(dark)
            }
            // A theme change that flips dark/light cross-fades the whole window (ThemeCrossfade); others apply at once.
            val crossfade = rememberThemeCrossfadeState()
            val scope = rememberCoroutineScope()
            val reduceMotion = rememberSystemReduceMotion()
            val change = remember { arrayOfNulls<Job>(1) }
            val controller = remember(mode, systemDark, reduceMotion) {
                ThemeController(mode) { next ->
                    // The latest choice wins: one still waiting for its cross-fade must not land after it.
                    change[0]?.cancel()
                    if (next.isDark(systemDark) == dark) themePref.set(next)
                    else change[0] = scope.launch { crossfade.change(animate = !reduceMotion) { themePref.set(next) } }
                }
            }
            CompositionLocalProvider(LocalThemeController provides controller) {
                ThemeCrossfade(crossfade) {
                    CardMaxxingTheme(darkTheme = dark) {
                        AppUi(env)
                    }
                }
            }
        }
        if (savedInstanceState == null) holdLaunchScreen()
    }

    /** On screen, also after being away: a message the receiver missed shows up now and not at the next charge. */
    override fun onStart() {
        super.onStart()
        appContainer.catchUpInbox()
    }

    /** The activity is singleTop, so a notification tapped while the app is open arrives here and keeps its state. */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        openFrom(intent)
    }

    /**
     * Draws nothing until [firstScreenKnown], so the system keeps the splash (or the window background, before API 31)
     * instead of showing a placeholder for a few frames.
     */
    private fun holdLaunchScreen() {
        val content = findViewById<View>(android.R.id.content)
        content.viewTreeObserver.addOnPreDrawListener(object : ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                if (!firstScreenKnown) return false
                content.viewTreeObserver.removeOnPreDrawListener(this)
                return true
            }
        })
    }

    /** The system keeps this choice, so the next cold start's splash is already in the app's theme. */
    private fun rememberSplashTheme(dark: Boolean) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        splashScreen.setSplashScreenTheme(if (dark) R.style.Theme_CardMaxxing else R.style.Theme_CardMaxxing_Light)
    }

    /** The new-card notification asks for Cards; the shell goes there once it is on screen ([LaunchTarget]). */
    private fun openFrom(intent: Intent?) {
        // Reopened from Recents: the intent is the one that first started the task, not a new tap.
        if (intent != null && intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return
        if (intent?.getStringExtra(NotificationInstrumentNotifier.EXTRA_OPEN) == NotificationInstrumentNotifier.OPEN_CARDS) {
            LaunchTarget.request(TopLevelDestination.CARDS)
        }
    }

    /** Transparent bars over the app's own background; light icons on dark, dark icons on light. */
    private fun applySystemBars(dark: Boolean) {
        val style = if (dark) SystemBarStyle.dark(Color.TRANSPARENT) else SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
        enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
        window.setBackgroundDrawableResource(if (dark) R.color.canvas_dark else R.color.canvas_light)
    }

    private companion object {
        /** The launch screen never waits longer than this for the first screen. */
        const val FIRST_SCREEN_TIMEOUT_MS = 1_000L
    }
}
