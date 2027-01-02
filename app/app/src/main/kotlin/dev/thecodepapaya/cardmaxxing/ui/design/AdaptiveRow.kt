package dev.thecodepapaya.cardmaxxing.ui.design

import androidx.compose.runtime.Composable
import dev.thecodepapaya.cardmaxxing.theme.Spacing
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.max

/**
 * Text with a trailing action that moves under the text when it would squeeze it (ui-design.md "Banner"): the
 * [action] sits on the right, vertically centred, as long as the [text] block wraps to no more lines beside it than
 * it does at the full width, and breaks no word; otherwise (font scale 1.3, a long translation) the action drops under the text, aligned
 * to its start less [belowStartOffset] (so a padded text button's label lines up with the text above). Measured
 * with intrinsics in one layout pass: no subcomposition, no extra frame.
 */
@Composable
fun ActionBesideOrBelow(
    text: @Composable () -> Unit,
    action: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    gap: Dp = 4.dp,
    belowStartOffset: Dp = 0.dp,
) {
    Layout(contents = listOf(text, action), modifier = modifier) { (textM, actionM), constraints ->
        val t = textM.first()
        val a = actionM.first()
        val width = if (constraints.hasBoundedWidth) constraints.maxWidth else t.maxIntrinsicWidth(Constraints.Infinity) + a.maxIntrinsicWidth(Constraints.Infinity)
        val gapPx = gap.roundToPx()
        val actionW = a.maxIntrinsicWidth(Constraints.Infinity)
        val besideW = (width - actionW - gapPx).coerceAtLeast(0)
        // A cut-off text is as short in a sliver as at the full width, so its longest word has to fit too.
        val beside = besideW >= t.minIntrinsicWidth(Constraints.Infinity) && t.minIntrinsicHeight(besideW) <= t.minIntrinsicHeight(width)
        if (beside) {
            val tp = t.measure(Constraints(maxWidth = besideW))
            val ap = a.measure(Constraints(maxWidth = actionW))
            val h = max(tp.height, ap.height)
            layout(width, h) {
                tp.placeRelative(0, (h - tp.height) / 2)
                ap.placeRelative(width - ap.width, (h - ap.height) / 2)
            }
        } else {
            val tp = t.measure(Constraints(maxWidth = width))
            val offset = belowStartOffset.roundToPx()
            val ap = a.measure(Constraints(maxWidth = width + offset))
            layout(width, tp.height + ap.height) {
                tp.placeRelative(0, 0)
                ap.placeRelative(-offset, tp.height)
            }
        }
    }
}

/**
 * Two pieces on one line, the second at the end, when both fit at their natural width; otherwise the second drops
 * under the first ([endAlign]: at the end or the start of its own line), so nothing wraps into a narrow column beside
 * it at large font sizes. Exactly two children.
 */
@Composable
internal fun EndOrBelow(endAlign: Alignment.Horizontal, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val gap = Spacing.md
    val rowGap = Spacing.xxs
    Layout(content, modifier.fillMaxWidth()) { measurables, constraints ->
        val (first, second) = measurables
        val w = constraints.maxWidth
        val gapPx = gap.roundToPx()
        val secondP = second.measure(constraints.copy(minWidth = 0, minHeight = 0))
        val fits = first.maxIntrinsicWidth(constraints.maxHeight) + gapPx + secondP.width <= w
        if (fits) {
            val firstP = first.measure(constraints.copy(minWidth = 0, minHeight = 0, maxWidth = (w - gapPx - secondP.width).coerceAtLeast(0)))
            val h = maxOf(firstP.height, secondP.height)
            layout(w, h) {
                firstP.placeRelative(0, (h - firstP.height) / 2)
                secondP.placeRelative(w - secondP.width, (h - secondP.height) / 2)
            }
        } else {
            val firstP = first.measure(constraints.copy(minWidth = 0, minHeight = 0))
            val gapY = if (secondP.height > 0) rowGap.roundToPx() else 0
            layout(w, firstP.height + gapY + secondP.height) {
                firstP.placeRelative(0, 0)
                val x = if (endAlign == Alignment.End) w - secondP.width else 0
                secondP.placeRelative(x, firstP.height + gapY)
            }
        }
    }
}
