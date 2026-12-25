package dev.thecodepapaya.cardmaxxing.ui.design

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.layout.AlignmentLine
import androidx.compose.ui.layout.FirstBaseline
import androidx.compose.ui.layout.IntrinsicMeasurable
import androidx.compose.ui.layout.IntrinsicMeasureScope
import androidx.compose.ui.layout.LastBaseline
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.node.LayoutModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import dev.thecodepapaya.cardmaxxing.ui.format.Format
import kotlin.math.ceil
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.isSpecified
import dev.thecodepapaya.cardmaxxing.theme.CcTheme
import dev.thecodepapaya.cardmaxxing.theme.LocalReduceMotion
import dev.thecodepapaya.cardmaxxing.theme.Motion
import dev.thecodepapaya.cardmaxxing.theme.Spacing
import dev.thecodepapaya.cardmaxxing.ui.format.MoneyParts
import androidx.compose.ui.semantics.semantics

/** How an amount is coloured (ui-design.md "Amount display"). */
enum class AmountTone {
    /** Ink. Spend, balances, dues: the default. Never red: spending is not an error. */
    Default,
    /** Money in: refunds, payments received, cashback. Green with a leading `+`. */
    Credit,
    /** De-emphasised: struck-off or secondary figures. */
    Muted,
}

@Composable
private fun AmountTone.color(): Color = when (this) {
    AmountTone.Default -> LocalContentColor.current
    AmountTone.Credit -> CcTheme.colors.positive
    AmountTone.Muted -> MaterialTheme.colorScheme.onSurfaceVariant
}

/** Symbol and paise are drawn at this fraction of the figure; smaller still on large figures. */
private fun minorScale(size: TextUnit): Float = if (size.isSpecified && size.value >= 22f) 0.6f else 0.85f

/**
 * Builds the styled string for an amount. `₹` and paise are smaller and the `≈` prefix is muted, so the whole rupees
 * read first. Text that is not an amount ("Amount not stated") is returned unchanged.
 */
fun moneyAnnotated(text: String, style: TextStyle, muted: Color, addPlus: Boolean = false): AnnotatedString {
    val p = MoneyParts.parse(text) ?: return AnnotatedString(text)
    val minor = SpanStyle(fontSize = minorScale(style.fontSize).em, fontWeight = FontWeight.Medium)
    return buildAnnotatedString {
        if (p.prefix.isNotEmpty()) withStyle(SpanStyle(color = muted, fontWeight = FontWeight.Normal)) { append("≈\u2009") }
        val sign = if (addPlus && p.sign.isEmpty()) "+" else p.sign.replace("-", "−")
        append(sign)
        withStyle(minor) { append(p.symbol) }
        append(p.whole)
        if (p.fraction.isNotEmpty()) withStyle(minor) { append(p.fraction) }
    }
}

/**
 * An amount, as formatted by `Format.money` (pass the string the presenter built). Tabular figures, smaller symbol
 * and paise. With [estimated] a muted `≈` is prefixed, which is how every estimate is marked (D46). An amount too long
 * for its place is drawn smaller ([shrinkToFitWidth]); it is never cut, wrapped or ellipsized.
 */
@Composable
fun MoneyText(
    text: String,
    modifier: Modifier = Modifier,
    style: TextStyle = CcTheme.numbers.row,
    tone: AmountTone = AmountTone.Default,
    estimated: Boolean = false,
    color: Color = Color.Unspecified,
) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val full = if (estimated && !text.startsWith("≈")) "≈ $text" else text
    val annotated = remember(full, style, muted, tone) { moneyAnnotated(full, style, muted, addPlus = tone == AmountTone.Credit) }
    Text(
        annotated,
        modifier = modifier.clearAndSetSemantics { contentDescription = spoken(full, tone) }.shrinkToFitWidth(),
        style = style,
        color = if (color.isSpecified) color else tone.color(),
        maxLines = 1,
        overflow = TextOverflow.Clip,
        softWrap = false,
    )
}

/**
 * Fits one line of figures into the width it is given: the content is measured at its natural width and, when that is
 * more than there is room for, scaled down as a whole (glyphs, tracking and baselines together) until it fits. An
 * amount must stay complete, so there is no lower limit and no ellipsis: `₹12,34,56,789.00` in the hero style at font
 * scale 2 on a 320dp screen still reads in full, at a little under half that size. Text that fits is not touched.
 * Works inside intrinsic-height rows (a [StatTileRow]), and because the size comes from the final text, a counting
 * figure keeps one size from the first frame to the last. The content must not wrap (`softWrap = false`).
 */
internal fun Modifier.shrinkToFitWidth(): Modifier = this then ShrinkToFitElement

private object ShrinkToFitElement : ModifierNodeElement<ShrinkToFitNode>() {
    override fun create() = ShrinkToFitNode()
    override fun update(node: ShrinkToFitNode) = Unit
    override fun hashCode(): Int = 17
    override fun equals(other: Any?): Boolean = other === this
}

private class ShrinkToFitNode : Modifier.Node(), LayoutModifierNode {
    private fun fit(natural: Int, available: Int): Float =
        if (available == Constraints.Infinity || natural <= available || natural == 0) 1f else available / natural.toFloat()

    override fun MeasureScope.measure(measurable: Measurable, constraints: Constraints): MeasureResult {
        val placeable = measurable.measure(constraints.copy(minHeight = 0, maxWidth = Constraints.Infinity, maxHeight = Constraints.Infinity))
        val s = fit(placeable.width, constraints.maxWidth)
        if (s == 1f) {
            return layout(placeable.width, placeable.height.coerceAtLeast(constraints.minHeight)) { placeable.place(0, 0) }
        }
        val lines = buildMap<AlignmentLine, Int> {
            for (line in listOf(FirstBaseline, LastBaseline)) {
                val at = placeable[line]
                if (at != AlignmentLine.Unspecified) put(line, (at * s).roundToInt())
            }
        }
        val height = ceil(placeable.height * s).toInt().coerceAtLeast(constraints.minHeight)
        return layout(constraints.maxWidth, height, lines) {
            placeable.placeWithLayer(0, 0) {
                scaleX = s
                scaleY = s
                transformOrigin = TransformOrigin(0f, 0f)
            }
        }
    }

    // Spelled out because the default implementations run `measure` with stand-ins whose width is not the text's.
    override fun IntrinsicMeasureScope.minIntrinsicHeight(measurable: IntrinsicMeasurable, width: Int): Int = heightAt(measurable, width)
    override fun IntrinsicMeasureScope.maxIntrinsicHeight(measurable: IntrinsicMeasurable, width: Int): Int = heightAt(measurable, width)
    override fun IntrinsicMeasureScope.minIntrinsicWidth(measurable: IntrinsicMeasurable, height: Int): Int = measurable.minIntrinsicWidth(height)
    override fun IntrinsicMeasureScope.maxIntrinsicWidth(measurable: IntrinsicMeasurable, height: Int): Int = measurable.maxIntrinsicWidth(height)

    private fun heightAt(measurable: IntrinsicMeasurable, width: Int): Int {
        val s = fit(measurable.maxIntrinsicWidth(Constraints.Infinity), width)
        return ceil(measurable.maxIntrinsicHeight(Constraints.Infinity) * s).toInt()
    }
}

private fun spoken(text: String, tone: AmountTone): String {
    val t = text.replace("≈ ", "about ").replace("−", "minus ")
    return if (tone == AmountTone.Credit && "+" !in t) "plus $t" else t
}

/**
 * An amount that counts to its value (ui-design.md section 7, "Count"): when the value changes it counts from the old
 * figure to the new one over [Motion.EMPHASIS] ms on the emphasized-decelerate curve, and with [countUp] it also
 * counts up from zero when it first appears during a screen's entrance. Every intermediate figure keeps Indian
 * grouping, the small `₹` and the paise format. The figures are drawn in the draw phase from one measured layout of
 * the final text: no recomposition and no relayout per frame, and tabular figures keep the width steady. Snaps when
 * motion is reduced, and when the value keeps changing (again within [RAPID_CHANGE_NS]), so a figure never keeps rolling.
 * Too long for its place, it is drawn smaller ([shrinkToFitWidth]). Use for hero totals and stat tiles.
 */
@Composable
fun AnimatedMoneyText(
    text: String,
    modifier: Modifier = Modifier,
    style: TextStyle = CcTheme.numbers.hero,
    tone: AmountTone = AmountTone.Default,
    estimated: Boolean = false,
    countUp: Boolean = false,
) {
    val full = if (estimated && !text.startsWith("≈")) "≈ $text" else text
    val parts = MoneyParts.parse(full)
    if (LocalReduceMotion.current || parts == null) {
        MoneyText(full, modifier, style, tone)
        return
    }
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val annotated = remember(full, style, muted, tone) { moneyAnnotated(full, style, muted, addPlus = tone == AmountTone.Credit) }
    val paise = remember(parts) { parts.whole.replace(",", "").toLong() * 100 + parts.fraction.drop(1).padEnd(2, '0').ifEmpty { "0" }.toLong() }
    val showPaise = parts.fraction.isNotEmpty()
    CountingText(
        target = paise,
        finalText = annotated,
        format = { v ->
            val rupees = v / 100
            val frac = if (showPaise) "." + (v % 100).toString().padStart(2, '0') else ""
            moneyAnnotated(parts.prefix + parts.sign + parts.symbol + Format.indianGrouping(rupees) + frac, style, muted, addPlus = tone == AmountTone.Credit)
        },
        style = style,
        color = tone.color(),
        countUp = countUp,
        modifier = modifier.clearAndSetSemantics { contentDescription = spoken(full, tone) },
    )
}

/**
 * The counting engine behind [AnimatedMoneyText] and [AnimatedCount]. Lays out [finalText] once (that is the size it
 * takes), and while counting draws [format] of the current value over it instead, in the draw phase. Counting goes
 * from the previously shown value to [target]; from zero first when [countUp] and the screen's entrance is running.
 */
@Composable
internal fun CountingText(
    target: Long,
    finalText: AnnotatedString,
    format: (Long) -> AnnotatedString,
    style: TextStyle,
    color: Color,
    countUp: Boolean,
    modifier: Modifier = Modifier,
) {
    val entrance = LocalEntrance.current
    val start = remember { if (countUp && entrance?.isOpen() == true) 0L else target }
    var from by remember { mutableLongStateOf(start) }
    val progress = remember { Animatable(if (start == target) 1f else 0f) }
    var shownTarget by remember { mutableLongStateOf(if (start == target) target else start) }
    val changes = remember { ChangeClock() }
    LaunchedEffect(target) {
        if (changes.isRapid()) {
            from = target
            shownTarget = target
            progress.snapTo(1f)
        } else if (shownTarget != target || progress.value < 1f) {
            // Start from whatever is on screen now, so a change mid-count continues smoothly.
            from = if (progress.value < 1f) lerp(from, shownTarget, progress.value) else shownTarget
            shownTarget = target
            progress.snapTo(0f)
            progress.animateTo(1f, tween(Motion.EMPHASIS, delayMillis = if (from == 0L) Motion.STAGGER * 2 else 0, easing = Motion.EmphasizedDecelerate))
        }
    }
    val measurer = rememberTextMeasurer(cacheSize = 4)
    val resolved = style.copy(color = color)
    Text(
        finalText,
        modifier.shrinkToFitWidth().drawWithContent {
            val p = progress.value
            if (p >= 1f) {
                drawContent()
            } else {
                val value = lerp(from, shownTarget, p)
                val frame = measurer.measure(format(value), resolved, softWrap = false, maxLines = 1)
                // Counting down from a longer figure: early frames are wider than the final one, so they are fitted to it.
                val fit = if (frame.size.width > size.width && size.width > 0f) size.width / frame.size.width else 1f
                if (fit == 1f) drawText(frame) else scale(fit, fit, pivot = Offset(0f, size.height)) { drawText(frame) }
            }
        },
        style = style,
        color = color,
        maxLines = 1,
        softWrap = false,
        overflow = TextOverflow.Visible,
    )
}

/** A value that changes again within this time is updating often: it is shown at once instead of counted. */
private const val RAPID_CHANGE_NS = 1_000_000_000L

/** Notes when a figure last changed. The first call is its first appearance, not a change. */
private class ChangeClock {
    private var seen = false
    private var last: Long? = null

    /** Records a change now; true when the one before it was less than [RAPID_CHANGE_NS] ago. */
    fun isRapid(): Boolean {
        if (!seen) {
            seen = true
            return false
        }
        val now = System.nanoTime()
        val before = last
        last = now
        return before != null && now - before < RAPID_CHANGE_NS
    }
}

private fun lerp(a: Long, b: Long, t: Float): Long = a + ((b - a) * t.toDouble()).roundToLong()

/**
 * The hero figure of a screen: a label, the amount, and one supporting line (ui-design.md "Amount display").
 * At most one per screen. [caption] says where the figure comes from ("Updated 2 hours ago") or the count behind the total.
 * [note] is a [ForeignNote].
 */
@Composable
fun MoneyHeadline(
    label: String,
    amount: String,
    modifier: Modifier = Modifier,
    caption: String? = null,
    estimated: Boolean = false,
    tag: (@Composable () -> Unit)? = null,
    note: String? = null,
) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
        HeroLabel(label)
        Spacer(Modifier.height(Spacing.xxs))
        AnimatedMoneyText(amount, style = CcTheme.numbers.hero, estimated = estimated, countUp = true)
        if (caption != null || tag != null) {
            Spacer(Modifier.height(Spacing.xxs))
            Row(horizontalArrangement = Arrangement.spacedBy(Spacing.sm), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                tag?.invoke()
                caption?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = CcTheme.colors.inkFaint) }
            }
        }
        note?.let { ForeignNote(it) }
    }
}

/** What is estimated in a rupee total and what it leaves out, quietly under it: `Format.foreignNote` (ui-design.md "Other currencies"). Never an alert. */
@Composable
fun ForeignNote(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        modifier.semantics { contentDescription = text.replace("+", "plus").replace("−", "minus") },
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}
