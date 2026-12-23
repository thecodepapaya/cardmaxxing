package app.cccompare.android.ui.design

import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Stable
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.cccompare.android.theme.CcTheme
import app.cccompare.android.theme.Radii
import app.cccompare.android.theme.Sizes
import app.cccompare.android.theme.Spacing

/** Where an item sits in a [groupedItem] run. */
enum class GroupPosition {
    Single, First, Middle, Last;

    val isFirst: Boolean get() = this == Single || this == First
    val isLast: Boolean get() = this == Single || this == Last

    companion object {
        fun of(index: Int, count: Int): GroupPosition = when {
            count <= 1 -> Single
            index == 0 -> First
            index == count - 1 -> Last
            else -> Middle
        }
    }
}

/**
 * A [CardGroup] that is split across lazy list items, for lists too long to compose at once (ui-design.md "List
 * row": longer lists are rows straight in the LazyColumn). Each item draws its slice of one card: card colour, the
 * hairline border with 20dp corners only at the ends of the run, and an inset hairline above every row but the first.
 * Put it after `Modifier.gutter()` and before the row's own click handling, so the ripple stays inside the card.
 *
 * Added for the Benefits lounge list; any screen with a long grouped list can use it.
 */
@Stable
fun Modifier.groupedItem(position: GroupPosition, dividerInset: Dp = Spacing.lg): Modifier = composed {
    val card = CcTheme.colors.card
    val hairline = CcTheme.colors.hairline
    val shape = RoundedCornerShape(
        topStart = if (position.isFirst) Radii.lg else 0.dp,
        topEnd = if (position.isFirst) Radii.lg else 0.dp,
        bottomStart = if (position.isLast) Radii.lg else 0.dp,
        bottomEnd = if (position.isLast) Radii.lg else 0.dp,
    )
    this
        .clip(shape)
        .drawWithCache {
            val stroke = Sizes.hairline.toPx()
            // Extend the outline past the edges that continue into a neighbour, so clipping removes those edges and
            // only the outer border of the whole group is drawn.
            val extraTop = if (position.isFirst) 0f else stroke * 2
            val extraBottom = if (position.isLast) 0f else stroke * 2
            val outlineSize = Size(size.width - stroke, size.height - stroke + extraTop + extraBottom)
            val outline = shape.createOutline(outlineSize, layoutDirection, this)
            val path = Path().apply {
                when (outline) {
                    is Outline.Rectangle -> addRect(outline.rect)
                    is Outline.Rounded -> addRoundRect(outline.roundRect)
                    is Outline.Generic -> addPath(outline.path)
                }
            }
            val inset = dividerInset.toPx()
            val endInset = Spacing.lg.toPx()
            onDrawBehind {
                drawRect(card)
                translate(stroke / 2, stroke / 2 - extraTop) { drawPath(path, hairline, style = Stroke(stroke)) }
                if (!position.isFirst) {
                    drawLine(hairline, Offset(inset, stroke / 2), Offset(size.width - endInset, stroke / 2), strokeWidth = stroke)
                }
            }
        }
        .padding(top = if (position.isFirst) Spacing.xs else 0.dp, bottom = if (position.isLast) Spacing.xs else 0.dp)
}
