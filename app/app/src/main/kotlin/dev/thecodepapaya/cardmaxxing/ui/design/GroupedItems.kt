package dev.thecodepapaya.cardmaxxing.ui.design

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.thecodepapaya.cardmaxxing.theme.CcTheme
import dev.thecodepapaya.cardmaxxing.theme.Radii
import dev.thecodepapaya.cardmaxxing.theme.Sizes
import dev.thecodepapaya.cardmaxxing.theme.Spacing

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
 * Draws one slice of a card (surface 1, 24dp corners, the raised-surface edge) so that consecutive slices read as one
 * [CardGroup]. Rows after the first get an inset hairline on top, like [CardGroup]. Pass the theme's card and
 * hairline colours (`CcTheme.colors.card`, `CcTheme.colors.hairline`).
 */
fun Modifier.groupSlice(
    position: GroupPosition,
    card: Color,
    line: Color,
    dividerInset: Dp = Spacing.lg,
    edgeTop: Color = line,
    edgeBottom: Color = line,
): Modifier = this
    .drawWithCache {
        val r = Radii.lg.toPx()
        val stroke = Sizes.hairline.toPx()
        // Corners that should look square are pushed outside the slice and clipped away.
        val top = if (position.isFirst) 0f else -(2 * r)
        val bottom = if (position.isLast) size.height else size.height + 2 * r
        val inset = dividerInset.toPx()
        val endInset = Spacing.lg.toPx()
        onDrawBehind {
            clipRect {
                drawRoundRect(card, topLeft = Offset(0f, top), size = Size(size.width, bottom - top), cornerRadius = CornerRadius(r, r))
                // The raised-surface edge: light catches the first slice's top and fades out down the group.
                drawRoundRect(
                    if (position.isFirst && edgeTop != edgeBottom) Brush.verticalGradient(listOf(edgeTop, edgeBottom), startY = 0f, endY = size.height) else SolidColor(edgeBottom),
                    topLeft = Offset(stroke / 2, top + stroke / 2),
                    size = Size(size.width - stroke, bottom - top - stroke),
                    cornerRadius = CornerRadius(r - stroke / 2, r - stroke / 2),
                    style = Stroke(stroke),
                )
                if (!position.isFirst) drawRect(line, topLeft = Offset(inset, 0f), size = Size(size.width - inset - endInset, stroke))
            }
        }
    }
    .padding(top = if (position.isFirst) Spacing.xs else 0.dp, bottom = if (position.isLast) Spacing.xs else 0.dp)

/**
 * Rows of one card as separate lazy items, for lists longer than a [CardGroup] should hold (ui-design.md "List row":
 * longer lists go straight into the LazyColumn). Looks exactly like a [CardGroup] at the gutter, but each row is
 * keyed, composed lazily and animated on its own.
 */
fun <T> LazyListScope.groupedItems(
    items: List<T>,
    key: (T) -> Any,
    contentType: String = "group-row",
    dividerInset: Dp = Spacing.lg,
    row: @Composable LazyItemScope.(T) -> Unit,
) {
    itemsIndexed(items, key = { _, it -> key(it) }, contentType = { _, _ -> contentType }) { i, item ->
        val colors = CcTheme.colors
        Box(Modifier.animateItem().gutter().groupSlice(GroupPosition.of(i, items.size), colors.card, colors.hairline, dividerInset, colors.edgeTop, colors.edgeBottom)) { row(item) }
    }
}
