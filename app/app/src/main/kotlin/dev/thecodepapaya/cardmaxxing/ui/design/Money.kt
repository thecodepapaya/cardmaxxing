package dev.thecodepapaya.cardmaxxing.ui.design

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import dev.thecodepapaya.cardmaxxing.ui.format.Format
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
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.isSpecified
import dev.thecodepapaya.cardmaxxing.theme.CcTheme
import dev.thecodepapaya.cardmaxxing.theme.LocalReduceMotion
import dev.thecodepapaya.cardmaxxing.theme.Motion
import dev.thecodepapaya.cardmaxxing.theme.Spacing
import dev.thecodepapaya.cardmaxxing.ui.format.MoneyParts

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
 * and paise. With [estimated] a muted `≈` is prefixed, which is how every estimate is marked (D46).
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
        modifier = modifier.clearAndSetSemantics { contentDescription = spoken(full, tone) },
        style = style,
        color = if (color.isSpecified) color else tone.color(),
        maxLines = 1,
        overflow = TextOverflow.Clip,
        softWrap = false,
    )
}

private fun spoken(text: String, tone: AmountTone): String {
    val t = text.replace("≈ ", "about ").replace("−", "minus ")
    return if (tone == AmountTone.Credit && !t.startsWith("+")) "plus $t" else t
}

/**
 * An amount that counts to its value (ui-design.md section 7, "Count"): when the value changes it counts from the old
 * figure to the new one over [Motion.EMPHASIS] ms on the emphasized-decelerate curve, and with [countUp] it also
 * counts up from zero when it first appears during a screen's entrance. Every intermediate figure keeps Indian
 * grouping, the small `₹` and the paise format. The figures are drawn in the draw phase from one measured layout of
 * the final text: no recomposition and no relayout per frame, and tabular figures keep the width steady. Snaps when
 * motion is reduced. Use for figures that update while the user looks at them: hero totals, stat tiles.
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
    LaunchedEffect(target) {
        if (shownTarget != target || progress.value < 1f) {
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
        modifier.drawWithContent {
            val p = progress.value
            if (p >= 1f) {
                drawContent()
            } else {
                val value = lerp(from, shownTarget, p)
                drawText(measurer.measure(format(value), resolved, softWrap = false, maxLines = 1))
            }
        },
        style = style,
        color = color,
        maxLines = 1,
        softWrap = false,
        overflow = TextOverflow.Visible,
    )
}

private fun lerp(a: Long, b: Long, t: Float): Long = a + ((b - a) * t.toDouble()).roundToLong()

/**
 * The hero figure of a screen: a label, the amount, and one supporting line (ui-design.md "Amount display").
 * At most one per screen. [caption] carries provenance ("Observed 2 h ago") or the count behind the total.
 */
@Composable
fun MoneyHeadline(
    label: String,
    amount: String,
    modifier: Modifier = Modifier,
    caption: String? = null,
    estimated: Boolean = false,
    tag: (@Composable () -> Unit)? = null,
) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
        Text(label, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(Spacing.xxs))
        AnimatedMoneyText(amount, style = CcTheme.numbers.hero, estimated = estimated, countUp = true)
        if (caption != null || tag != null) {
            Spacer(Modifier.height(Spacing.xxs))
            Row(horizontalArrangement = Arrangement.spacedBy(Spacing.sm), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                tag?.invoke()
                caption?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = CcTheme.colors.inkFaint) }
            }
        }
    }
}
