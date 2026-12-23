package dev.thecodepapaya.cardmaxxing.ui.design

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.max

/**
 * Text with a trailing action that moves under the text when it would squeeze it (ui-design.md "Banner"): the
 * [action] sits on the right, vertically centred, as long as the [text] block wraps to no more lines beside it than
 * it does at the full width; otherwise (font scale 1.3, a long translation) the action drops under the text, aligned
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
        val beside = besideW > 0 && t.minIntrinsicHeight(besideW) <= t.minIntrinsicHeight(width)
        if (beside) {
            val tp = t.measure(Constraints(maxWidth = besideW))
            val ap = a.measure(Constraints(maxWidth = actionW))
            val h = max(tp.height, ap.height)
            layout(width, h) {
                tp.place(0, (h - tp.height) / 2)
                ap.place(width - ap.width, (h - ap.height) / 2)
            }
        } else {
            val tp = t.measure(Constraints(maxWidth = width))
            val offset = belowStartOffset.roundToPx()
            val ap = a.measure(Constraints(maxWidth = width + offset))
            layout(width, tp.height + ap.height) {
                tp.place(0, 0)
                ap.place(-offset, tp.height)
            }
        }
    }
}
