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
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull

/**
 * A whole-app cross-fade for a theme change (ui-design.md 7.2 "Theme change"). At rest the content is drawn directly
 * and this costs nothing. [change] has the next frame drawn through one [GraphicsLayer], grabs it as a bitmap, applies
 * the new theme, and draws the old frame over the new one while it fades out over [Motion.LONG] on the standard curve, so
 * Dark → Light dissolves instead of flashing. Draw phase only: the theme recomposes once, the fade only redraws.
 *
 * Use one per window, around the theme: `ThemeCrossfade(state) { CardMaxxingTheme(dark) { … } }`.
 */
@Stable
class ThemeCrossfadeState internal constructor(internal val layer: GraphicsLayer) {
    internal var snapshot by mutableStateOf<ImageBitmap?>(null)

    /** Set while a frame is wanted in [layer]; the draw that records it completes the signal. */
    internal var capture by mutableStateOf<CompletableDeferred<Unit>?>(null)
    internal val alpha = Animatable(0f)

    /**
     * Runs [apply] (which changes the theme) under a cross-fade from the current frame. With [animate] false, or if
     * the frame cannot be captured (nothing drawn yet), [apply] runs alone.
     */
    suspend fun change(animate: Boolean = true, apply: () -> Unit) {
        if (!animate) { apply(); return }
        val recorded = CompletableDeferred<Unit>()
        capture = recorded
        val frame = try {
            // Nothing is drawn while the window is hidden: then do not hold the theme back.
            if (withTimeoutOrNull(CAPTURE_TIMEOUT_MS) { recorded.await() } != null) layer.toImageBitmap() else null
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            null
        } finally {
            if (capture === recorded) capture = null
        }
        if (frame == null) { apply(); return }
        alpha.snapTo(1f)
        snapshot = frame
        apply()
        try {
            alpha.animateTo(0f, Motion.standard(Motion.LONG))
        } finally {
            if (snapshot === frame) snapshot = null
        }
    }

    private companion object {
        const val CAPTURE_TIMEOUT_MS = 200L
    }
}

@Composable
fun rememberThemeCrossfadeState(): ThemeCrossfadeState {
    val layer = rememberGraphicsLayer()
    return remember(layer) { ThemeCrossfadeState(layer) }
}

/** Draws [content] (through the state's layer only while a frame is being captured), with the old frame fading out on top while a theme change runs. */
@Composable
fun ThemeCrossfade(state: ThemeCrossfadeState, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Box(
        modifier.fillMaxSize().drawWithContent {
            val wanted = state.capture
            if (wanted != null && size.width > 0f && size.height > 0f) {
                state.layer.record { this@drawWithContent.drawContent() }
                drawLayer(state.layer)
                wanted.complete(Unit)
            } else {
                drawContent()
            }
            val old = state.snapshot
            val a = state.alpha.value
            if (old != null && a > 0f) drawImage(old, alpha = a)
        },
    ) { content() }
}
