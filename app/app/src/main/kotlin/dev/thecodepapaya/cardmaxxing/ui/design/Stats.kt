package dev.thecodepapaya.cardmaxxing.ui.design

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.thecodepapaya.cardmaxxing.theme.CcTheme
import dev.thecodepapaya.cardmaxxing.theme.LocalReduceMotion
import dev.thecodepapaya.cardmaxxing.theme.Motion
import dev.thecodepapaya.cardmaxxing.theme.Radii
import dev.thecodepapaya.cardmaxxing.theme.Sizes
import dev.thecodepapaya.cardmaxxing.theme.Spacing
import dev.thecodepapaya.cardmaxxing.ui.format.Format

/**
 * A labelled figure in a card (ui-design.md "Stat tile"): small label, large tabular value, one supporting line.
 * Use two side by side in a [StatTileRow]; never three on a phone. [value] may be money or a count.
 */
@Composable
fun StatTile(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    supporting: String? = null,
    tone: Tone = Tone.Neutral,
    estimated: Boolean = false,
    onClick: (() -> Unit)? = null,
) {
    CcCard(modifier, onClick = onClick, spacing = Spacing.xs) {
        Text(label, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
        AnimatedMoneyText(
            value,
            style = CcTheme.numbers.large,
            estimated = estimated,
            tone = AmountTone.Default,
            countUp = true,
        )
        supporting?.let {
            Text(
                it,
                style = MaterialTheme.typography.bodySmall,
                color = if (tone == Tone.Neutral) CcTheme.colors.inkFaint else tone.colors().content,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** Two [StatTile]s of equal height side by side at the gutter. */
@Composable
fun StatTileRow(modifier: Modifier = Modifier, content: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit) {
    Row(
        modifier.fillMaxWidth().gutter().height(IntrinsicSize.Min),
        horizontalArrangement = Arrangement.spacedBy(Spacing.md),
        content = content,
    )
}

/** Weight-1, full-height modifier for tiles inside [StatTileRow]. */
fun androidx.compose.foundation.layout.RowScope.tile(): Modifier = Modifier.weight(1f).fillMaxHeight()

/**
 * Slanted progress bar (ui-design.md "Progress"): a parallelogram fill, a 3dp gap, the rest of the track. Fills from empty when it first appears during the screen's
 * entrance, then animates every change, over [Motion.EMPHASIS] on the emphasized-decelerate curve. Drawn in the draw
 * phase (the animated fraction is read only inside the Canvas). Optional [marker] fraction draws a thin tick (a cap).
 */
@Composable
fun ProgressBar(
    fraction: Float,
    modifier: Modifier = Modifier,
    tone: Tone = Tone.Accent,
    color: Color = Color.Unspecified,
    height: Dp = Sizes.progress,
    marker: Float? = null,
    segmented: Boolean = false,
) {
    val target = fraction.coerceIn(0f, 1f)
    val reduce = LocalReduceMotion.current
    val entrance = LocalEntrance.current
    val animated = remember { Animatable(if (!reduce && entrance?.isOpen() == true) 0f else target) }
    LaunchedEffect(target, reduce) {
        if (reduce) animated.snapTo(target)
        else animated.animateTo(target, tween(Motion.EMPHASIS, delayMillis = if (animated.value == 0f) Motion.STAGGER * 3 else 0, easing = Motion.EmphasizedDecelerate))
    }
    val fill = if (color != Color.Unspecified) color else tone.colors().content
    val track = CcTheme.colors.track
    val tick = MaterialTheme.colorScheme.onSurfaceVariant
    val path = remember { Path() }
    if (segmented) {
        // The meter form (D84): a row of slanted segments at the brand lean. Accent progress lights them like the
        // mark (grey stepping up to ink, the leading segment iris); another tone fills them in that tone.
        val meter = meterColors()
        val stepped = color == Color.Unspecified && tone == Tone.Accent
        Canvas(
            modifier.fillMaxWidth().height(Sizes.segmentTrack)
                .semantics { progressBarRangeInfo = ProgressBarRangeInfo(target, 0f..1f) },
        ) {
            val h = size.height
            val lean = h * SLANT
            val w = h * SEGMENT_W
            val g = BAR_GAP.toPx()
            val count = ((size.width - lean + g) / (w + g)).toInt().coerceAtLeast(1)
            // Spread the leftover so the last segment ends flush with the bar's end.
            val pitch = if (count > 1) (size.width - lean - w) / (count - 1) else 0f
            val v = animated.value
            val shown = v * count
            // The iris head rides the lit edge as it fills.
            val litBars = kotlin.math.ceil(shown - EDGE_EPS).toInt().coerceAtLeast(1)
            for (i in 0 until count) {
                val left = i * pitch
                drawSlantBar(path, track, left, left + w, 0f, h, lean)
                val on = (shown - i).coerceIn(0f, 1f)
                if (on > 0f) {
                    val c = if (stepped) meter.lit(i, litBars) else fill
                    drawSlantBar(path, c, left, left + w, 0f, h, lean, alpha = on)
                }
            }
            marker?.let { m -> drawSlantTick(tick, lean / 2 + (size.width - lean) * m.coerceIn(0f, 1f), 2.dp.toPx()) }
        }
        return
    }
    Canvas(
        modifier.fillMaxWidth().height(height)
            .semantics { progressBarRangeInfo = ProgressBarRangeInfo(target, 0f..1f) },
    ) {
        // Slanted ends, no round caps (D80): the fill is a parallelogram, then a gap, then the rest of the track.
        val lean = size.height * FLAT_SLANT
        val span = size.width - lean
        val gap = BAR_GAP.toPx()
        val v = animated.value
        val end = span * v
        if (v <= 0f) {
            drawSlantBar(path, track, 0f, span, 0f, size.height, lean)
        } else {
            drawSlantBar(path, fill, 0f, end.coerceAtLeast(lean), 0f, size.height, lean)
            if (end + gap < span) drawSlantBar(path, track, end + gap, span, 0f, size.height, lean)
        }
        marker?.let { m -> drawSlantTick(tick, lean / 2 + span * m.coerceIn(0f, 1f), 2.dp.toPx()) }
    }
}

/**
 * Work in progress (reading bank messages): the thin slanted track of [ProgressBar], filled up to [fraction]. While that
 * is null, because it cannot say how far along it is, one lit stretch glides along the track, end to end; still, with the
 * stretch at the start, when motion is reduced. The same height either way. TalkBack hears the percentage or "in
 * progress". Drawn in the draw phase only.
 */
@Composable
fun WorkingBar(modifier: Modifier = Modifier, fraction: Float? = null) {
    if (fraction != null) return ProgressBar(fraction, modifier, height = WORKING_HEIGHT)
    val glide = if (LocalReduceMotion.current) null else rememberInfiniteTransition(label = "working").animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(WORKING_MS, easing = Motion.Standard), RepeatMode.Reverse),
        label = "workingGlide",
    )
    val fill = MaterialTheme.colorScheme.primary
    val track = CcTheme.colors.track
    val path = remember { Path() }
    Canvas(modifier.fillMaxWidth().height(WORKING_HEIGHT).semantics { progressBarRangeInfo = ProgressBarRangeInfo.Indeterminate }) {
        val lean = size.height * FLAT_SLANT
        val span = size.width - lean
        val lit = span * WORKING_SHARE
        val left = (span - lit) * (glide?.value ?: 0f)
        drawSlantBar(path, track, 0f, span, 0f, size.height, lean)
        drawSlantBar(path, fill, left, left + lit, 0f, size.height, lean)
    }
}

/** How far reading past messages is: `Read 1,240 of 3,800 messages`, and the bar's fill in whole percents. */
@Immutable
data class ReadingUi(val fraction: Float, val text: String) {
    companion object {
        /** Null while the total is not known (or there is nothing to read): the bar then only moves. */
        fun of(done: Int, total: Int?): ReadingUi? {
            if (total == null || total <= 0) return null
            val read = done.coerceIn(0, total)
            return ReadingUi((read * 100L / total) / 100f, Format.messagesRead(read, total))
        }
    }
}

/**
 * Reading past messages (ui-design.md, "Reading past messages"): [WorkingBar] over one line that says how far it is, or
 * [waiting] until that is known. Always the same height. Not a live region: TalkBack reads it when focused.
 */
@Composable
fun ReadingProgress(reading: ReadingUi?, modifier: Modifier = Modifier, waiting: String = "This can take a few minutes.") {
    Column(modifier.fillMaxWidth().semantics(mergeDescendants = true) {}) {
        WorkingBar(fraction = reading?.fraction)
        Text(
            reading?.text ?: waiting,
            Modifier.padding(top = Spacing.sm).shrinkToFitWidth(),
            // Figures of one width, so the line does not jitter as it counts.
            style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
            color = CcTheme.colors.inkFaint,
            maxLines = 1,
            softWrap = false,
        )
    }
}

private val WORKING_HEIGHT = 4.dp

/** One pass of [WorkingBar]'s lit stretch, and the share of the track it covers. */
private const val WORKING_MS = 1_400
private const val WORKING_SHARE = 0.3f

/** Gap between a slanted bar's fill and the rest of its track, and between split segments. */
internal val BAR_GAP = 3.dp

/** Width of one segment of a segmented bar, as a fraction of its height. */
private const val SEGMENT_W = 0.42f

/**
 * The app's one progress toward a spend threshold (ui-design.md "Progress toward a threshold"): "₹42,300 of ₹50,000"
 * on the left, "₹7,700 to go" (accent) or a "Met" chip on the right, the bar, and "Counted 1 Jan – 31 Mar" below.
 * Met turns the bar green. When both parts of the top line do not fit (360dp at font scale 1.3 with lakh amounts)
 * the right-hand part drops to its own line instead of overlapping. One TalkBack stop that reads the whole sentence.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ThresholdProgress(
    spent: String,
    threshold: String,
    fraction: Float,
    met: Boolean,
    modifier: Modifier = Modifier,
    remaining: String? = null,
    window: String? = null,
) {
    Column(
        modifier.fillMaxWidth().clearAndSetSemantics {
            contentDescription = buildString {
                append("$spent of $threshold spent")
                if (met) append(", met") else if (remaining != null) append(", $remaining to go")
                if (window != null) append(", counted $window")
            }
            progressBarRangeInfo = ProgressBarRangeInfo(fraction.coerceIn(0f, 1f), 0f..1f)
        },
        verticalArrangement = Arrangement.spacedBy(Spacing.sm),
    ) {
        FlowRow(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalArrangement = Arrangement.spacedBy(Spacing.xs),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            Row(Modifier.padding(end = Spacing.md)) {
                MoneyText(spent, Modifier.alignByBaseline(), style = CcTheme.numbers.row)
                Text(" of ", Modifier.alignByBaseline(), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                MoneyText(threshold, Modifier.alignByBaseline(), style = CcTheme.numbers.small.copy(fontSize = MaterialTheme.typography.bodyMedium.fontSize), tone = AmountTone.Muted)
            }
            if (met) StatusChip("Met", tone = Tone.Positive, icon = CcIcons.Check)
            else if (remaining != null) {
                Row {
                    MoneyText(remaining, Modifier.alignByBaseline(), style = CcTheme.numbers.small, color = MaterialTheme.colorScheme.primary)
                    Text(" to go", Modifier.alignByBaseline(), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                }
            }
        }
        ProgressBar(fraction, tone = if (met) Tone.Positive else Tone.Accent, segmented = true)
        window?.let { Text("Counted $it", style = MaterialTheme.typography.bodySmall, color = CcTheme.colors.inkFaint) }
    }
}

/**
 * One line of a breakdown (ui-design.md "Breakdown"): coloured dot, label, amount, and a thin bar for its share.
 * [seriesIndex] is a series slot (see [seriesColor]); give rows shown together different slots. For a card, pass the name as [label] and its last four as
 * [digits]: the name ellipsizes, the digits never do. When label and amount do not fit on one line (large text, a
 * narrow screen, a long card name) the share and amount move under the label.
 */
@Composable
fun BreakdownRow(
    label: String,
    amount: String,
    fraction: Float,
    seriesIndex: Int,
    modifier: Modifier = Modifier,
    share: String? = null,
    contentPadding: PaddingValues = RowPadding,
    digits: String = "",
) {
    val color = seriesColor(seriesIndex)
    Column(
        modifier.fillMaxWidth().semantics(mergeDescendants = true) {}.padding(contentPadding),
        verticalArrangement = Arrangement.spacedBy(Spacing.sm),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Canvas(Modifier.size(8.dp)) { drawRoundRect(color, cornerRadius = CornerRadius(Radii.xs.toPx())) }
            Spacer(Modifier.width(Spacing.sm + 2.dp))
            // Share and amount sit beside the label while its whole text fits there; otherwise they take the next line.
            EndOrBelow(Alignment.End, Modifier.weight(1f)) {
                NameWithDigits(label, digits, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    share?.let {
                        Text(it, style = CcTheme.numbers.small.copy(fontWeight = null), color = CcTheme.colors.inkFaint, maxLines = 1, softWrap = false)
                        Spacer(Modifier.width(Spacing.sm))
                    }
                    MoneyText(amount, style = CcTheme.numbers.small.copy(fontSize = MaterialTheme.typography.bodyMedium.fontSize))
                }
            }
        }
        ProgressBar(fraction, color = color, height = 4.dp, modifier = Modifier.padding(start = 18.dp))
    }
}
