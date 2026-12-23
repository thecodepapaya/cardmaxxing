package app.cccompare.android.ui.design

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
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
import app.cccompare.android.theme.CcTheme
import app.cccompare.android.theme.LocalReduceMotion
import app.cccompare.android.theme.Motion
import app.cccompare.android.theme.Spacing
import app.cccompare.android.ui.format.MoneyParts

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
 * An amount whose digits roll when the value changes (ui-design.md motion: "number change"). Use for figures that
 * update while the user looks at them: hero totals, stat tiles. Snaps when motion is reduced.
 */
@Composable
fun AnimatedMoneyText(
    text: String,
    modifier: Modifier = Modifier,
    style: TextStyle = CcTheme.numbers.hero,
    tone: AmountTone = AmountTone.Default,
    estimated: Boolean = false,
) {
    val full = if (estimated && !text.startsWith("≈")) "≈ $text" else text
    if (LocalReduceMotion.current || MoneyParts.parse(full) == null) {
        MoneyText(full, modifier, style, tone)
        return
    }
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val annotated = remember(full, style, muted, tone) { moneyAnnotated(full, style, muted, addPlus = tone == AmountTone.Credit) }
    val color = tone.color()
    Row(modifier.clearAndSetSemantics { contentDescription = spoken(full, tone) }) {
        // Keyed from the right so units stay units when the number grows a digit.
        val n = annotated.length
        for (i in 0 until n) {
            key(n - i) {
                val ch = annotated.text[i]
                val span = annotated.spanStyles.firstOrNull { i >= it.start && i < it.end }?.item
                AnimatedContent(
                    targetState = ch,
                    transitionSpec = {
                        val up = digitValue(targetState) >= digitValue(initialState)
                        (slideInVertically(Motion.enter(Motion.EMPHASIS)) { if (up) it else -it } + fadeIn(Motion.enter(Motion.MEDIUM)))
                            .togetherWith(slideOutVertically(Motion.exit(Motion.MEDIUM)) { if (up) -it else it } + fadeOut(Motion.exit()))
                            .using(SizeTransform(clip = true))
                    },
                    label = "digit",
                ) { c ->
                    Text(
                        buildAnnotatedString { if (span != null) withStyle(span) { append(c) } else append(c) },
                        style = style,
                        color = color,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

private fun digitValue(c: Char): Int = if (c.isDigit()) c.digitToInt() else -1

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
        AnimatedMoneyText(amount, style = CcTheme.numbers.hero, estimated = estimated)
        if (caption != null || tag != null) {
            Spacer(Modifier.height(Spacing.xxs))
            Row(horizontalArrangement = Arrangement.spacedBy(Spacing.sm), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                tag?.invoke()
                caption?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = CcTheme.colors.inkFaint) }
            }
        }
    }
}
