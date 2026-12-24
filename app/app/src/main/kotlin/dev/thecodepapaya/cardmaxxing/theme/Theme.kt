package dev.thecodepapaya.cardmaxxing.theme

import android.content.Context
import android.database.ContentObserver
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.compose.foundation.LocalIndication
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode

/**
 * The app theme: Material 3 with the fixed palette, type scale and shapes of ui-design.md, plus the app's own roles
 * ([CcTheme.colors], [CcTheme.numbers]), [LocalReduceMotion] and the press indication every `clickable` uses
 * ([CcPressIndication]: a short scale-down and tone overlay instead of a ripple).
 *
 * Dark is the default (D-row of 2026-12-23). The app passes [darkTheme] from the user's [ThemeMode]; previews and
 * screenshots pass it explicitly. Dynamic colour is off: wallpaper colours would clash with the money semantics
 * (green = money in) and the fixed palette is tuned for contrast.
 */
@Composable
fun CardMaxxingTheme(
    darkTheme: Boolean = true,
    dynamicColor: Boolean = false,
    reduceMotion: Boolean? = null,
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val colors: ColorScheme = when {
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S ->
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        darkTheme -> DarkColorScheme
        else -> LightColorScheme
    }
    val inspection = LocalInspectionMode.current
    val systemReduce = rememberSystemReduceMotion()
    CompositionLocalProvider(
        LocalCcColors provides if (darkTheme) DarkCcColors else LightCcColors,
        LocalCcNumbers provides CcNumbers,
        LocalReduceMotion provides (reduceMotion ?: (systemReduce || inspection)),
    ) {
        MaterialTheme(colorScheme = colors, typography = CcTypography, shapes = CcShapes) {
            // After MaterialTheme, which provides a ripple: every clickable in the app gets the press scale instead.
            CompositionLocalProvider(LocalIndication provides CcPressIndication, content = content)
        }
    }
}

/**
 * Whether the system's animations are off ("Remove animations", animator duration scale 0). Follows the setting while
 * the app is open, so a change from quick settings or accessibility settings needs no restart.
 */
@Composable
fun rememberSystemReduceMotion(): Boolean {
    val context = LocalContext.current
    var reduce by remember(context) { mutableStateOf(systemAnimationsOff(context)) }
    DisposableEffect(context) {
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                reduce = systemAnimationsOff(context)
            }
        }
        // Previews have no settings provider; they keep the value read above.
        val registered = runCatching {
            context.contentResolver.registerContentObserver(Settings.Global.getUriFor(Settings.Global.ANIMATOR_DURATION_SCALE), false, observer)
        }.isSuccess
        // The setting may have changed between the first read and the registration.
        reduce = systemAnimationsOff(context)
        onDispose { if (registered) context.contentResolver.unregisterContentObserver(observer) }
    }
    return reduce
}

private fun systemAnimationsOff(context: Context): Boolean =
    runCatching { Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f }
        .getOrDefault(false)

/** Access to the app's own theme roles, alongside `MaterialTheme`. */
object CcTheme {
    val colors: CcColors
        @Composable @ReadOnlyComposable get() = LocalCcColors.current

    val numbers: CcNumberStyles
        @Composable @ReadOnlyComposable get() = LocalCcNumbers.current
}
