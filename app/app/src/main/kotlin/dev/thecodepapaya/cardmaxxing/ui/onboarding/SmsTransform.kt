package dev.thecodepapaya.cardmaxxing.ui.onboarding

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.thecodepapaya.cardmaxxing.theme.CcTheme
import dev.thecodepapaya.cardmaxxing.theme.LocalReduceMotion
import dev.thecodepapaya.cardmaxxing.theme.Motion
import dev.thecodepapaya.cardmaxxing.theme.Sizes
import dev.thecodepapaya.cardmaxxing.theme.Spacing
import dev.thecodepapaya.cardmaxxing.ui.design.CardGroup
import dev.thecodepapaya.cardmaxxing.ui.design.CcIcons
import dev.thecodepapaya.cardmaxxing.ui.design.MarkedSmsBubble
import dev.thecodepapaya.cardmaxxing.ui.design.TransactionRow

// Timeline of the transformation, in ms after the hero has risen in (it starts once, on first draw).
private const val START_DELAY = 520
private const val MARKS_MS = 1_000f
private const val LINE_AT = 760f
private const val LINE_MS = 340f
private const val ROW_AT = 980f
private const val ROW_MS = 520f
private const val CAPTION_AT = 1_320f
private const val CAPTION_MS = 400f
private const val TOTAL = 1_720f

/** Where the connector meets the transaction row: the centre of the row's 40dp monogram (16dp row padding + 20dp). */
private val ConnectorX = Spacing.lg + Sizes.leading / 2

/**
 * The product's one trick, played once: a bank SMS, then the parts the app reads light up in turn (amount, card
 * digits, merchant, date), a line draws down from the message and the transaction it becomes rises in, then the
 * caption fades in. One master clock drives every step; each step eases on its own curve, and all
 * of it is drawn in the draw phase. With motion reduced (previews, screenshots, "Remove animations") it shows the
 * settled end state, as it does once [played]; [onPlayed] reports the end of the first run.
 */
@Composable
internal fun SmsTransform(
    example: ExampleUi,
    caption: String,
    modifier: Modifier = Modifier,
    played: Boolean = false,
    onPlayed: () -> Unit = {},
) {
    val reduce = LocalReduceMotion.current
    val clock = remember { Animatable(if (reduce || played) TOTAL else 0f) }
    LaunchedEffect(reduce) {
        if (reduce) clock.snapTo(TOTAL)
        else if (clock.value < TOTAL) {
            clock.animateTo(TOTAL, tween(TOTAL.toInt(), delayMillis = START_DELAY, easing = LinearEasing))
            onPlayed()
        }
    }
    fun step(at: Float, length: Float, easing: Easing): Float = easing.transform(((clock.value - at) / length).coerceIn(0f, 1f))

    Column(modifier.fillMaxWidth()) {
        MarkedSmsBubble(
            sender = example.sender,
            text = example.sms,
            marks = example.marks,
            modifier = Modifier.fillMaxWidth(0.92f),
            progress = { (clock.value / MARKS_MS).coerceIn(0f, 1f) },
        )
        val line = MaterialTheme.colorScheme.primary
        Box(
            Modifier
                .padding(start = ConnectorX - 1.dp)
                .width(2.dp)
                .height(Spacing.xxl)
                .clearAndSetSemantics { contentDescription = "becomes" }
                .drawBehind {
                    val p = step(LINE_AT, LINE_MS, Motion.EmphasizedDecelerate)
                    if (p > 0f) drawRoundRect(line, size = Size(size.width, size.height * p), cornerRadius = CornerRadius(size.width / 2))
                },
        )
        val rise = Motion.ENTER_RISE_DP.dp
        CardGroup(
            listOf(example),
            Modifier.graphicsLayer {
                val p = step(ROW_AT, ROW_MS, Motion.EmphasizedDecelerate)
                alpha = p
                translationY = (1f - p) * rise.toPx()
                val s = 0.96f + 0.04f * p
                scaleX = s
                scaleY = s
            },
        ) { e -> TransactionRow(e.merchant, e.detail, e.amount) }
        Row(
            Modifier
                .padding(top = Spacing.md, start = Spacing.xs)
                .graphicsLayer { alpha = step(CAPTION_AT, CAPTION_MS, Motion.Standard) }
                .semantics(mergeDescendants = true) {},
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(CcIcons.Lock, contentDescription = null, Modifier.size(Sizes.iconSmall), tint = CcTheme.colors.inkFaint)
            Spacer(Modifier.width(Spacing.sm))
            Text(caption, style = MaterialTheme.typography.bodySmall, color = CcTheme.colors.inkFaint)
        }
    }
}
