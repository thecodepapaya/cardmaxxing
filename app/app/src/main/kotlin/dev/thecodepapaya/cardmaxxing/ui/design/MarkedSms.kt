package dev.thecodepapaya.cardmaxxing.ui.design

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import dev.thecodepapaya.cardmaxxing.theme.CcTheme
import dev.thecodepapaya.cardmaxxing.theme.Motion
import dev.thecodepapaya.cardmaxxing.theme.Radii
import dev.thecodepapaya.cardmaxxing.theme.Spacing

/** Same received-message shape as [SmsBubble]. */
private val MarkedBubbleShape = RoundedCornerShape(topStart = Radii.xs, topEnd = Radii.lg, bottomEnd = Radii.lg, bottomStart = Radii.lg)

/** How far into one mark's sweep the next one starts (fraction of a sweep). */
private const val MARK_STAGGER = 0.45f

/**
 * A bank SMS drawn as a received message with the parts the app reads marked (ui-design.md "Marked SMS"): the same
 * look as [SmsBubble], and each range in [marks] gets an accent-container highlight. As [progress] runs from 0 to 1
 * the highlights sweep left to right, one after another (each starts when the previous is about half way), on the
 * standard curve; pass nothing for the settled state. Use it to show what an SMS turns into (onboarding) or which
 * spans a template extracts. Only synthetic examples or the user's own messages on the phone.
 *
 * Draw phase only: [progress] is read inside `drawBehind`, so animating it never recomposes or relays out. Marks
 * that wrap across lines are drawn per line and sweep through them in reading order.
 */
@Composable
fun MarkedSmsBubble(
    sender: String,
    text: String,
    marks: List<IntRange>,
    modifier: Modifier = Modifier,
    progress: () -> Float = { 1f },
    textStyle: TextStyle = MaterialTheme.typography.bodyLarge,
) {
    var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
    val markColor = MaterialTheme.colorScheme.primaryContainer
    Column(
        modifier
            .clip(MarkedBubbleShape)
            .background(MaterialTheme.colorScheme.surfaceContainer)
            .semantics(mergeDescendants = true) {}
            .padding(horizontal = Spacing.lg, vertical = Spacing.md + 2.dp),
        verticalArrangement = Arrangement.spacedBy(Spacing.xs),
    ) {
        Text(sender, style = MaterialTheme.typography.labelMedium, color = CcTheme.colors.inkFaint)
        Text(
            text,
            Modifier.drawBehind { layout?.let { drawMarks(it, marks, progress(), markColor) } },
            style = textStyle,
            color = MaterialTheme.colorScheme.onSurface,
            onTextLayout = { layout = it },
        )
    }
}

private fun DrawScope.drawMarks(l: TextLayoutResult, marks: List<IntRange>, p: Float, color: Color) {
    if (marks.isEmpty() || p <= 0f) return
    val length = l.layoutInput.text.length
    val total = (marks.size - 1) * MARK_STAGGER + 1f
    val padX = 3.dp.toPx()
    val insetY = 1.dp.toPx()
    val radius = CornerRadius(Radii.sm.toPx())
    marks.forEachIndexed { i, range ->
        val local = (p * total - i * MARK_STAGGER).coerceIn(0f, 1f)
        if (local <= 0f) return@forEachIndexed
        val start = range.first.coerceIn(0, length)
        val endExclusive = (range.last + 1).coerceIn(start, length)
        if (endExclusive <= start) return@forEachIndexed
        val firstLine = l.getLineForOffset(start)
        val lastLine = l.getLineForOffset(endExclusive - 1)
        var budget = 0f
        val segments = (firstLine..lastLine).map { line ->
            val x0 = if (line == firstLine) l.getBoundingBox(start).left else l.getLineLeft(line)
            val x1 = if (line == lastLine) l.getBoundingBox(endExclusive - 1).right else l.getLineRight(line)
            budget += (x1 - x0)
            Triple(line, x0, x1)
        }
        budget *= Motion.Standard.transform(local)
        for ((line, x0, x1) in segments) {
            if (budget <= 0f) break
            val w = minOf(x1 - x0, budget)
            budget -= w
            val top = l.getLineTop(line) + insetY
            drawRoundRect(
                color,
                topLeft = Offset(x0 - padX, top),
                size = Size(w + 2 * padX, l.getLineBottom(line) - insetY - top),
                cornerRadius = radius,
            )
        }
    }
}
