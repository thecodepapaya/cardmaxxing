package dev.thecodepapaya.cardmaxxing.ui.design

import android.content.res.Configuration
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.tooling.preview.Preview
import dev.thecodepapaya.cardmaxxing.theme.CardMaxxingTheme
import dev.thecodepapaya.cardmaxxing.theme.CcTheme
import dev.thecodepapaya.cardmaxxing.theme.Spacing

/**
 * What a piece of UI means, which decides its colour (ui-design.md section 2.2). Colour is never the only signal:
 * pair a tone with a word or an icon.
 */
enum class Tone {
    /** Default. Most things. */
    Neutral,
    /** Interactive or selected; "available now". */
    Accent,
    /** Money in, goal met, done. */
    Positive,
    /** Needs the user's attention soon (due in 3 days, setup needed). Not an error. */
    Warning,
    /** Something is wrong or overdue. */
    Negative,
}

/** Foreground, container and on-container colours of a [Tone]. */
@Immutable
data class ToneColors(val content: Color, val container: Color, val onContainer: Color)

@Composable
@ReadOnlyComposable
fun Tone.colors(): ToneColors {
    val s = MaterialTheme.colorScheme
    val c = CcTheme.colors
    return when (this) {
        Tone.Neutral -> ToneColors(s.onSurfaceVariant, s.surfaceContainer, s.onSurface)
        Tone.Accent -> ToneColors(s.primary, s.primaryContainer, s.onPrimaryContainer)
        Tone.Positive -> ToneColors(c.positive, c.positiveContainer, c.onPositiveContainer)
        Tone.Warning -> ToneColors(c.warning, c.warningContainer, c.onWarningContainer)
        Tone.Negative -> ToneColors(s.error, s.errorContainer, s.onErrorContainer)
    }
}

/** Horizontal screen gutter. Apply to every top-level element of a screen's list that is not edge to edge. */
fun Modifier.gutter(): Modifier = padding(horizontal = Spacing.gutter)

/** Content padding for horizontally scrolling rows, so the first and last items align with the gutter. */
val GutterPadding = PaddingValues(horizontal = Spacing.gutter)

/** Light and dark previews at phone width. Put it on every component preview. */
@Preview(name = "Light", widthDp = 360, showBackground = true, backgroundColor = 0xFFF5F6F8)
@Preview(name = "Dark", widthDp = 360, showBackground = true, backgroundColor = 0xFF0C0E11, uiMode = Configuration.UI_MODE_NIGHT_YES)
annotation class CcPreviews

/** Theme plus screen background, for previews and screenshots. */
@Composable
fun PreviewSurface(darkTheme: Boolean? = null, content: @Composable () -> Unit) {
    val dark = darkTheme ?: ((androidx.compose.ui.platform.LocalConfiguration.current.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
        Configuration.UI_MODE_NIGHT_YES)
    CardMaxxingTheme(darkTheme = dark, reduceMotion = true) {
        Box(Modifier.background(MaterialTheme.colorScheme.background).padding(vertical = Spacing.lg)) {
            CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onBackground) { content() }
        }
    }
}
