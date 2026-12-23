package dev.thecodepapaya.cardmaxxing.ui.design

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import dev.thecodepapaya.cardmaxxing.theme.Motion
import kotlinx.coroutines.CancellationException

/**
 * A whole-app cross-fade for a theme change (ui-design.md 7.2 "Theme change"). The app's content is drawn through one
 * [GraphicsLayer] (one extra render node, nothing else). [change] grabs the current frame as a bitmap, applies the new
 * theme, and draws the old frame over the new one while it fades out over [Motion.LONG] on the standard curve, so
 * Dark → Light dissolves instead of flashing. Draw phase only: the theme recomposes once, the fade only redraws.
 *
 * Use one per window, around the theme: `ThemeCrossfade(state) { CardMaxxingTheme(dark) { … } }`.
 */
@Stable
class ThemeCrossfadeState internal constructor(internal val layer: GraphicsLayer) {
    internal var snapshot by mutableStateOf<ImageBitmap?>(null)
    internal val alpha = Animatable(0f)

    /**
     * Runs [apply] (which changes the theme) under a cross-fade from the current frame. With [animate] false, or if
     * the frame cannot be captured (nothing drawn yet), [apply] runs alone.
     */
    suspend fun change(animate: Boolean = true, apply: () -> Unit) {
        if (!animate) { apply(); return }
        val frame = try {
            if (layer.size.width > 0 && layer.size.height > 0) layer.toImageBitmap() else null
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            null
        }
        if (frame == null) { apply(); return }
        alpha.snapTo(1f)
        snapshot = frame
        apply()
        try {
            alpha.animateTo(0f, Motion.standard(Motion.LONG))
        } finally {
            snapshot = null
        }
    }
}

@Composable
fun rememberThemeCrossfadeState(): ThemeCrossfadeState {
    val layer = rememberGraphicsLayer()
    return remember(layer) { ThemeCrossfadeState(layer) }
}

/** Draws [content] through the state's layer, with the old frame fading out on top while a theme change runs. */
@Composable
fun ThemeCrossfade(state: ThemeCrossfadeState, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Box(
        modifier.fillMaxSize().drawWithContent {
            state.layer.record { this@drawWithContent.drawContent() }
            drawLayer(state.layer)
            val old = state.snapshot
            val a = state.alpha.value
            if (old != null && a > 0f) drawImage(old, alpha = a)
        },
    ) { content() }
}
