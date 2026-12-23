package dev.thecodepapaya.cardmaxxing.theme

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.IndicationNodeFactory
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.node.CompositionLocalConsumerModifierNode
import androidx.compose.ui.node.DelegatableNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.currentValueOf
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.max
import kotlin.math.min

/**
 * The app's press feedback (ui-design.md section 7, "Press"), installed as `LocalIndication` by [CardMaxxingTheme], so
 * every `clickable`, `selectable` and `toggleable` gets it without opting in.
 *
 * While pressed, what the clickable draws shrinks by [PRESS_DEPTH] dp on its longer side (at most 4%: a 48dp icon
 * button and a full-width row feel equally "pushed in") and a faint ink overlay appears. Press-in is a firm spring;
 * release springs back with a small overshoot. A tap shorter than a frame still shows a visible dip (the release
 * waits until the press reached half depth). Everything happens in the draw phase: no layout, no recomposition.
 *
 * Put `clip(shape)` before `clickable` and the surface's `background(color, shape)` after it, so the background scales with the
 * content and the overlay stays inside the shape.
 */
object CcPressIndication : IndicationNodeFactory {
    override fun create(interactionSource: InteractionSource): DelegatableNode = PressNode(interactionSource)
    override fun equals(other: Any?): Boolean = other === this
    override fun hashCode(): Int = javaClass.hashCode()
}

/** How far a pressed surface sinks on its longer side. */
internal val PRESS_DEPTH = 5.dp

/** Upper bound of the shrink, as a fraction of size, for small targets. */
internal const val MAX_SHRINK = 0.04f

/** The scale a surface of [width] x [height] px draws at when pressed to [progress] (0 at rest, 1 fully pressed). */
internal fun pressScale(width: Float, height: Float, depthPx: Float, progress: Float): Float {
    if (progress == 0f) return 1f
    val longest = max(width, height).coerceAtLeast(1f)
    return 1f - min(MAX_SHRINK, depthPx / longest) * progress
}

private class PressNode(private val source: InteractionSource) :
    Modifier.Node(), DrawModifierNode, CompositionLocalConsumerModifierNode {

    private val progress = Animatable(0f)
    private var anim: Job? = null

    override fun onAttach() {
        coroutineScope.launch {
            val reduce = currentValueOf(LocalReduceMotion)
            val presses = ArrayList<PressInteraction.Press>(1)
            source.interactions.collect { i ->
                when (i) {
                    is PressInteraction.Press -> presses += i
                    is PressInteraction.Release -> presses -= i.press
                    is PressInteraction.Cancel -> presses -= i.press
                    else -> return@collect
                }
                val pressed = presses.isNotEmpty()
                anim?.cancel()
                anim = launch {
                    if (reduce) {
                        progress.snapTo(if (pressed) 1f else 0f)
                    } else if (pressed) {
                        progress.animateTo(1f, Motion.pressIn())
                    } else {
                        if (progress.value < 0.5f) progress.animateTo(0.6f, tween(60))
                        progress.animateTo(0f, Motion.pressOut())
                    }
                    invalidateDraw()
                }
            }
        }
    }

    override fun ContentDrawScope.draw() {
        val p = progress.value
        if (p == 0f) {
            drawContent()
            return
        }
        scale(pressScale(size.width, size.height, PRESS_DEPTH.toPx(), p)) { this@draw.drawContent() }
        val overlay = currentValueOf(LocalCcColors).pressOverlay
        drawRect(overlay.copy(alpha = overlay.alpha * p.coerceIn(0f, 1f)))
    }
}
