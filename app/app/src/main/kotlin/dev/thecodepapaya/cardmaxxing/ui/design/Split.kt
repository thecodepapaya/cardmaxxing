package dev.thecodepapaya.cardmaxxing.ui.design

import dev.thecodepapaya.cardmaxxing.theme.Radii
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.State
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.thecodepapaya.cardmaxxing.theme.CcTheme
import dev.thecodepapaya.cardmaxxing.theme.LocalReduceMotion
import dev.thecodepapaya.cardmaxxing.theme.Motion
import dev.thecodepapaya.cardmaxxing.theme.Sizes
import dev.thecodepapaya.cardmaxxing.theme.Spacing

/** One part of a [SplitBar]: a stable [key], its share of the whole (0..1) and its series colour index. */
@Immutable
data class SplitSegment(val key: String, val label: String, val fraction: Float, val seriesIndex: Int)

/**
 * A whole split into parts (ui-design.md "Breakdown", split variant): one slanted bar, each part a parallelogram in its
 * series colour, separated by 3dp gaps. Use it where the parts add up to a total ("card vs UPI"), above [SplitLegendRow]s that carry
 * the figures. Widths animate over [Motion.EMPHASIS] when the split changes; the first composition draws the final
 * state. TalkBack reads the shares once.
 */
@Composable
fun SplitBar(segments: List<SplitSegment>, modifier: Modifier = Modifier, height: Dp = 10.dp) {
    val series = CcTheme.colors.series
    val track = CcTheme.colors.track
    val segColors = segments.associate { it.key to seriesColor(it.seriesIndex) }
    val reduce = LocalReduceMotion.current
    val animated: List<Pair<SplitSegment, State<Float>>> = segments.map { s ->
        key(s.key) {
            s to animateFloatAsState(
                s.fraction.coerceIn(0f, 1f),
                if (reduce) snap() else Motion.standard(Motion.EMPHASIS),
                label = "split",
            )
        }
    }
    val spoken = remember(segments) { segments.joinToString(", ") { "${it.label} ${(it.fraction * 100).toInt()}%" } }
    val path = remember { Path() }
    Canvas(
        modifier.fillMaxWidth().height(height).clearAndSetSemantics { contentDescription = spoken },
    ) {
        // Slanted segments with gaps between them, like the brand bars laid flat (D80).
        val gap = BAR_GAP.toPx()
        val lean = size.height * FLAT_SLANT
        val span = size.width - lean
        val total = animated.sumOf { it.second.value.toDouble() }.toFloat().coerceAtLeast(0.0001f)
        val visible = animated.filter { it.second.value > 0f }
        if (visible.isEmpty()) {
            drawSlantBar(path, track, 0f, span, 0f, size.height, lean)
            return@Canvas
        }
        val usable = span - gap * (visible.size - 1)
        var x = 0f
        visible.forEachIndexed { i, (seg, f) ->
            val w = if (i == visible.lastIndex) span - x else (usable * f.value / total).coerceAtLeast(lean)
            drawSlantBar(path, segColors[seg.key] ?: series[0], x, x + w, 0f, size.height, lean)
            x += w + gap
        }
    }
}

/**
 * The figures under a [SplitBar]: series dot, label, share and amount. With [onClick] the row is one target (for
 * example "show only UPI") and ends in a chevron.
 */
@Composable
fun SplitLegendRow(
    label: String,
    amount: String,
    seriesIndex: Int,
    modifier: Modifier = Modifier,
    share: String? = null,
    onClick: (() -> Unit)? = null,
    onClickLabel: String? = null,
) {
    val series = CcTheme.colors.series
    val color = seriesColor(seriesIndex)
    Row(
        modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(Radii.md))
            .rowClick(onClick, onClickLabel)
            .semantics(mergeDescendants = true) {}
            .heightIn(min = Sizes.touch),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Canvas(Modifier.size(10.dp)) { drawRoundRect(color, cornerRadius = CornerRadius(Radii.xs.toPx())) }
        Spacer(Modifier.width(Spacing.md))
        Text(
            label,
            Modifier.weight(1f).padding(end = Spacing.md),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        share?.let {
            Text(it, style = CcTheme.numbers.small.copy(fontWeight = null), color = CcTheme.colors.inkFaint, maxLines = 1, softWrap = false)
            Spacer(Modifier.width(Spacing.md))
        }
        MoneyText(amount, style = CcTheme.numbers.row)
        if (onClick != null) {
            Spacer(Modifier.width(Spacing.xs))
            Icon(CcIcons.ChevronRight, contentDescription = null, Modifier.size(Sizes.chevron), tint = CcTheme.colors.inkFaint)
        }
    }
}

/**
 * A small label above a group of rows inside a long list, such as a day above its transactions
 * (ui-design.md "List row"). Quieter than a [SectionTitle]: label on the left, an optional figure on the right, both
 * inset to line up with the rows' content inside the card below. A heading for TalkBack, so users can jump from day to day.
 */
@Composable
fun GroupLabel(label: String, modifier: Modifier = Modifier, trailing: String? = null, trailingCredit: Boolean = false) {
    Row(
        modifier.fillMaxWidth().heightIn(min = 36.dp).padding(start = Spacing.gutter + Spacing.lg, end = Spacing.gutter + Spacing.lg, top = Spacing.md, bottom = Spacing.sm)
            .semantics(mergeDescendants = true) { heading() },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            label,
            Modifier.weight(1f).padding(end = Spacing.md),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        trailing?.let {
            MoneyText(
                it,
                style = CcTheme.numbers.small,
                tone = if (trailingCredit) AmountTone.Credit else AmountTone.Muted,
            )
        }
    }
}
