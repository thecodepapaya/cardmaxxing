package dev.thecodepapaya.cardmaxxing.theme

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.IndicationNodeFactory
import androidx.compose.foundation.interaction.FocusInteraction
import androidx.compose.foundation.interaction.HoverInteraction
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.node.CompositionLocalConsumerModifierNode
import androidx.compose.ui.node.DelegatableNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.currentValueOf
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.max
import kotlin.math.min

/**
 * The app's press feedback (ui-design.md section 7, "Press"), installed as `LocalIndication` by [CardMaxxingTheme], so
 * every `clickable`, `selectable` and `toggleable` gets it without opting in.
 *
 * One rule for the whole app:
 * - Something that is its own surface (button, chip, icon action, card) **sinks**: what the clickable draws shrinks by
 *   [PRESS_DEPTH] dp on its longer side (at most 4%: a 48dp icon button and a full-width card feel equally "pushed in")
 *   and a faint ink tint shrinks with it, in the same transform, so there is never a second outline around it.
 * - Something that rests on a surface that stays put (a row in a card, a segment, a navigation bar item) is only
 *   **tinted**: `ccPressIndication(shape, sink = false)`.
 *
 * Press-in is a firm spring; release springs back with a small overshoot. A tap shorter than a frame still shows a
 * visible dip (the release waits until the press reached half depth); a press that turns into a scroll just lets go.
 * With animations off nothing sinks and the tint switches on and off. Keyboard, D-pad and switch focus draws an accent
 * outline, a mouse over the control half the tint. Everything happens in the draw phase: no layout, no recomposition.
 *
 * This default tints a rectangle. A surface with rounded corners passes its shape through [ccPressIndication]. Order:
 * `clip(shape)`, then `clickable`, then the surface's `background(color, shape)`, so the background sinks with the
 * content.
 */
object CcPressIndication : IndicationNodeFactory {
    override fun create(interactionSource: InteractionSource): DelegatableNode =
        PressNode(interactionSource, RectangleShape, sink = true, tint = true)

    override fun equals(other: Any?): Boolean = other === this
    override fun hashCode(): Int = javaClass.hashCode()
}

/**
 * [CcPressIndication] for a surface of [shape]: tint and focus outline follow the shape. Pass the shape the surface is
 * clipped to. [sink] false tints without shrinking, for things that rest on a surface that does not move.
 */
fun ccPressIndication(shape: Shape, sink: Boolean = true): IndicationNodeFactory = ShapedPressIndication(shape, sink, tint = true)

/** Only the focus outline: for a control whose press is drawn by something around it (a row in a `GroupSlice`). */
val CcFocusIndication: IndicationNodeFactory = ShapedPressIndication(RectangleShape, sink = false, tint = false)

private data class ShapedPressIndication(val shape: Shape, val sink: Boolean, val tint: Boolean) : IndicationNodeFactory {
    override fun create(interactionSource: InteractionSource): DelegatableNode = PressNode(interactionSource, shape, sink, tint)
}

/** How far a pressed surface sinks on its longer side. */
internal val PRESS_DEPTH = 5.dp

/** Upper bound of the shrink, as a fraction of size, for small targets. */
internal const val MAX_SHRINK = 0.04f

/** How far a very short tap still dips, and how long it takes to get there. */
private const val TAP_DIP = 0.6f
private const val TAP_DIP_MS = 60

/** The tint of a hovered control, as a fraction of the pressed one. */
private const val HOVER_TINT = 0.5f

private val FocusStroke = 2.dp

/** The scale a surface of [width] x [height] px draws at when pressed to [progress] (0 at rest, 1 fully pressed). */
internal fun pressScale(width: Float, height: Float, depthPx: Float, progress: Float): Float {
    if (progress == 0f) return 1f
    val longest = max(width, height).coerceAtLeast(1f)
    return 1f - min(MAX_SHRINK, depthPx / longest) * progress
}

private class PressNode(
    private val source: InteractionSource,
    private val shape: Shape,
    private val sink: Boolean,
    private val tint: Boolean,
) : Modifier.Node(), DrawModifierNode, CompositionLocalConsumerModifierNode {

    // All read in draw(), so a change redraws and nothing else.
    private val progress = Animatable(0f)
    private var focused by mutableStateOf(false)
    private var hovered by mutableStateOf(false)
    private var anim: Job? = null

    override fun onAttach() {
        coroutineScope.launch {
            // A list may reuse this node after it was detached in the middle of a press.
            if (progress.value != 0f) progress.snapTo(0f)
            val presses = ArrayList<PressInteraction.Press>(1)
            val focuses = ArrayList<FocusInteraction.Focus>(1)
            val hovers = ArrayList<HoverInteraction.Enter>(1)
            source.interactions.collect { i ->
                when (i) {
                    is PressInteraction.Press -> { presses += i; animatePress(pressed = true) }
                    is PressInteraction.Release -> { presses -= i.press; animatePress(presses.isNotEmpty(), dip = true) }
                    is PressInteraction.Cancel -> { presses -= i.press; animatePress(presses.isNotEmpty()) }
                    is FocusInteraction.Focus -> { focuses += i; focused = true }
                    is FocusInteraction.Unfocus -> { focuses -= i.focus; focused = focuses.isNotEmpty() }
                    is HoverInteraction.Enter -> { hovers += i; hovered = true }
                    is HoverInteraction.Exit -> { hovers -= i.enter; hovered = hovers.isNotEmpty() }
                }
            }
        }
    }

    override fun onDetach() {
        anim = null
        focused = false
        hovered = false
    }

    private fun CoroutineScope.animatePress(pressed: Boolean, dip: Boolean = false) {
        if (!tint && !sink) return
        val reduce = currentValueOf(LocalReduceMotion)
        anim?.cancel()
        anim = launch {
            when {
                reduce -> progress.snapTo(if (pressed) 1f else 0f)
                pressed -> progress.animateTo(1f, Motion.pressIn())
                else -> {
                    if (dip && progress.value < 0.5f) progress.animateTo(TAP_DIP, tween(TAP_DIP_MS))
                    progress.animateTo(0f, Motion.pressOut())
                }
            }
        }
    }

    override fun ContentDrawScope.draw() {
        val p = progress.value
        if (p == 0f && !focused && !hovered) {
            drawContent()
            return
        }
        val s = if (sink && !currentValueOf(LocalReduceMotion)) pressScale(size.width, size.height, PRESS_DEPTH.toPx(), p) else 1f
        // Content, tint and focus outline share this transform: the pressed control is one shape.
        scale(s) {
            this@draw.drawContent()
            val colors = currentValueOf(LocalCcColors)
            val amount = if (tint) max(p.coerceIn(0f, 1f), if (hovered) HOVER_TINT else 0f) else 0f
            if (amount > 0f) {
                val overlay = colors.pressOverlay
                drawOutline(shape.createOutline(size, layoutDirection, this), overlay.copy(alpha = overlay.alpha * amount))
            }
            if (focused) {
                val w = FocusStroke.toPx()
                val inner = Size((size.width - w).coerceAtLeast(0f), (size.height - w).coerceAtLeast(0f))
                val accent = (if (colors.isDark) DarkColorScheme else LightColorScheme).primary
                translate(w / 2, w / 2) { drawOutline(shape.createOutline(inner, layoutDirection, this), accent, style = Stroke(w)) }
            }
        }
    }
}
