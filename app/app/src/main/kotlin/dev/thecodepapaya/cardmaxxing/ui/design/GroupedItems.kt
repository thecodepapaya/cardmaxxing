package dev.thecodepapaya.cardmaxxing.ui.design

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.node.CompositionLocalConsumerModifierNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.currentValueOf
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.thecodepapaya.cardmaxxing.theme.CcTheme
import dev.thecodepapaya.cardmaxxing.theme.LocalCcColors
import dev.thecodepapaya.cardmaxxing.theme.LocalReduceMotion
import dev.thecodepapaya.cardmaxxing.theme.Motion
import dev.thecodepapaya.cardmaxxing.theme.Radii
import dev.thecodepapaya.cardmaxxing.theme.Sizes
import dev.thecodepapaya.cardmaxxing.theme.Spacing
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** Where a row sits in a [groupedItems] card: decides which corners are rounded. */
enum class GroupPosition {
    Only, First, Middle, Last;

    val isFirst: Boolean get() = this == Only || this == First
    val isLast: Boolean get() = this == Only || this == Last

    companion object {
        fun of(index: Int, size: Int): GroupPosition = when {
            size <= 1 -> Only
            index == 0 -> First
            index == size - 1 -> Last
            else -> Middle
        }
    }
}

/**
 * The press source of the [GroupSlice] a row sits in, or null outside one. A row's own click (`rowClick`) reports its
 * presses here, and the slice draws the press over its whole area in its own shape.
 */
val LocalSlicePress = staticCompositionLocalOf<MutableInteractionSource?> { null }

/**
 * Draws one slice of a card (surface 1, 24dp corners, the raised-surface edge) so that consecutive slices read as one
 * [CardGroup]. Rows after the first get an inset hairline on top, like [CardGroup]. Pass the theme's card and
 * hairline colours (`CcTheme.colors.card`, `CcTheme.colors.hairline`).
 *
 * Motion (draw phase only, snaps when animations are off): when the slice's [position] changes (a row above or below
 * arrived or left) its corners round or square off over [Motion.MEDIUM] instead of snapping; with a [press] source
 * the whole slice, padding included, takes the press tint in its own shape. A grouped row never shrinks: that would
 * open a gap to its neighbours.
 */
fun Modifier.groupSlice(
    position: GroupPosition,
    card: Color,
    line: Color,
    dividerInset: Dp = Spacing.lg,
    edgeTop: Color = line,
    edgeBottom: Color = line,
    press: InteractionSource? = null,
): Modifier = this
    .then(GroupSliceElement(position, card, line, dividerInset, edgeTop, edgeBottom, press))
    .padding(top = if (position.isFirst) Spacing.xs else 0.dp, bottom = if (position.isLast) Spacing.xs else 0.dp)

/**
 * One [groupSlice] around [content], wired for press: rows inside that use the design system's row click tint the
 * whole slice. Use this rather than a bare `groupSlice` for rows that are tappable.
 */
@Composable
fun GroupSlice(
    position: GroupPosition,
    modifier: Modifier = Modifier,
    dividerInset: Dp = Spacing.lg,
    content: @Composable () -> Unit,
) {
    val colors = CcTheme.colors
    val press = remember { MutableInteractionSource() }
    Box(modifier.groupSlice(position, colors.card, colors.hairline, dividerInset, colors.edgeTop, colors.edgeBottom, press)) {
        CompositionLocalProvider(LocalSlicePress provides press, content = content)
    }
}

private data class GroupSliceElement(
    val position: GroupPosition,
    val card: Color,
    val line: Color,
    val dividerInset: Dp,
    val edgeTop: Color,
    val edgeBottom: Color,
    val press: InteractionSource?,
) : ModifierNodeElement<GroupSliceNode>() {
    override fun create() = GroupSliceNode(position, card, line, dividerInset, edgeTop, edgeBottom, press)
    override fun update(node: GroupSliceNode) = node.update(position, card, line, dividerInset, edgeTop, edgeBottom, press)
}

private class GroupSliceNode(
    var position: GroupPosition,
    var card: Color,
    var line: Color,
    var dividerInset: Dp,
    var edgeTop: Color,
    var edgeBottom: Color,
    var press: InteractionSource?,
) : Modifier.Node(), DrawModifierNode, CompositionLocalConsumerModifierNode {
    /** 1 = the top corners are rounded, 0 = square; likewise [bottom]. Animated when the position changes. */
    private val top = Animatable(if (position.isFirst) 1f else 0f)
    private val bottom = Animatable(if (position.isLast) 1f else 0f)
    private val pressed = Animatable(0f)
    private var pressJob: Job? = null
    private var pressAnim: Job? = null

    override val shouldAutoInvalidate: Boolean get() = false

    override fun onAttach() {
        collectPresses()
    }

    fun update(position: GroupPosition, card: Color, line: Color, dividerInset: Dp, edgeTop: Color, edgeBottom: Color, press: InteractionSource?) {
        val moved = position != this.position
        this.position = position
        this.card = card
        this.line = line
        this.dividerInset = dividerInset
        this.edgeTop = edgeTop
        this.edgeBottom = edgeBottom
        if (press != this.press) {
            this.press = press
            if (isAttached) collectPresses()
        }
        if (moved && isAttached) {
            val reduce = currentValueOf(LocalReduceMotion)
            coroutineScope.launch { settle(top, if (position.isFirst) 1f else 0f, reduce) }
            coroutineScope.launch { settle(bottom, if (position.isLast) 1f else 0f, reduce) }
        }
        invalidateDraw()
    }

    private suspend fun settle(a: Animatable<Float, *>, target: Float, reduce: Boolean) {
        if (reduce) a.snapTo(target) else a.animateTo(target, tween(Motion.MEDIUM, easing = Motion.Standard)) { invalidateDraw() }
        invalidateDraw()
    }

    private fun collectPresses() {
        pressJob?.cancel()
        val source = press ?: return
        pressJob = coroutineScope.launch {
            val reduce = currentValueOf(LocalReduceMotion)
            val presses = ArrayList<PressInteraction.Press>(1)
            source.interactions.collect { i ->
                when (i) {
                    is PressInteraction.Press -> presses += i
                    is PressInteraction.Release -> presses -= i.press
                    is PressInteraction.Cancel -> presses -= i.press
                    else -> return@collect
                }
                val down = presses.isNotEmpty()
                pressAnim?.cancel()
                pressAnim = launch {
                    when {
                        reduce -> pressed.snapTo(if (down) 1f else 0f)
                        down -> pressed.animateTo(1f, Motion.pressIn()) { invalidateDraw() }
                        else -> {
                            if (pressed.value < 0.5f) pressed.animateTo(0.6f, tween(60)) { invalidateDraw() }
                            pressed.animateTo(0f, Motion.pressOut()) { invalidateDraw() }
                        }
                    }
                    invalidateDraw()
                }
            }
        }
    }

    override fun ContentDrawScope.draw() {
        val r = Radii.lg.toPx()
        val stroke = Sizes.hairline.toPx()
        // Corners that should look square are pushed outside the slice and clipped away; in between they slide out.
        val topY = -(2 * r) * (1f - top.value)
        val bottomY = size.height + 2 * r * (1f - bottom.value)
        val inset = dividerInset.toPx()
        val endInset = Spacing.lg.toPx()
        clipRect {
            drawRoundRect(card, topLeft = Offset(0f, topY), size = Size(size.width, bottomY - topY), cornerRadius = CornerRadius(r, r))
            // The raised-surface edge: light catches the first slice's top and fades out down the group.
            val first = top.value > 0.5f
            drawRoundRect(
                if (first && edgeTop != edgeBottom) Brush.verticalGradient(listOf(edgeTop, edgeBottom), startY = 0f, endY = size.height) else SolidColor(edgeBottom),
                topLeft = Offset(stroke / 2, topY + stroke / 2),
                size = Size(size.width - stroke, bottomY - topY - stroke),
                cornerRadius = CornerRadius(r - stroke / 2, r - stroke / 2),
                style = Stroke(stroke),
            )
            // The divider fades as the slice becomes the first of its group.
            val divider = 1f - top.value
            if (divider > 0f) drawRect(line.copy(alpha = line.alpha * divider), topLeft = Offset(inset, 0f), size = Size(size.width - inset - endInset, stroke))
        }
        drawContent()
        val p = pressed.value.coerceIn(0f, 1f)
        if (p > 0f) {
            val overlay = currentValueOf(LocalCcColors).pressOverlay
            clipRect {
                drawRoundRect(overlay.copy(alpha = overlay.alpha * p), topLeft = Offset(0f, topY), size = Size(size.width, bottomY - topY), cornerRadius = CornerRadius(r, r))
            }
        }
    }
}

/**
 * Rows of one card as separate lazy items, for lists longer than a [CardGroup] should hold (ui-design.md "List row":
 * longer lists go straight into the LazyColumn). Looks exactly like a [CardGroup] at the gutter, but each row is
 * keyed, composed lazily and animated on its own; each row is a [GroupSlice], so a pressed row tints its whole slice (it never
 * shrinks) and corners morph when rows arrive or leave.
 */
fun <T> LazyListScope.groupedItems(
    items: List<T>,
    key: (T) -> Any,
    contentType: String = "group-row",
    dividerInset: Dp = Spacing.lg,
    row: @Composable LazyItemScope.(T) -> Unit,
) {
    itemsIndexed(items, key = { _, it -> key(it) }, contentType = { _, _ -> contentType }) { i, item ->
        GroupSlice(GroupPosition.of(i, items.size), Modifier.animateItem().gutter(), dividerInset) { row(item) }
    }
}
