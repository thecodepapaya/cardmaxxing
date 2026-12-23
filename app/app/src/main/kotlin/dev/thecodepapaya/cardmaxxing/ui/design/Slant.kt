package dev.thecodepapaya.cardmaxxing.ui.design

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.thecodepapaya.cardmaxxing.R
import dev.thecodepapaya.cardmaxxing.theme.CcTheme
import dev.thecodepapaya.cardmaxxing.theme.LocalReduceMotion
import dev.thecodepapaya.cardmaxxing.theme.Motion
import kotlin.math.abs

// =====================================================================================================================
// The slant motif (ui-design.md section 6, "Slant", D80): the app's mark is four italic bars stepping up like a level
// meter at max, the last one lit in iris. The same lean appears, with restraint, on progress bars, the split bar,
// the selection indicators and the level meter below. Everything here is drawn in the draw phase.
// =====================================================================================================================

/** The lean of the brand bars: tan 13°, horizontal offset per unit of height for tall bars (the level meter). */
const val SLANT = 0.23f

/**
 * The lean of a thin horizontal bar (progress, split), as a fraction of its height. A true 13° lean is invisible on
 * a 6dp bar, so flat bars cut their ends at a steeper, still clearly italic angle.
 */
const val FLAT_SLANT = 0.8f

/**
 * Fills the parallelogram whose bottom edge runs from [left] to [right] at [bottom] and whose top edge is the same
 * width shifted right by [lean] at [top]: a slanted bar. Reuses [path].
 */
fun DrawScope.drawSlantBar(path: Path, color: Color, left: Float, right: Float, top: Float, bottom: Float, lean: Float, alpha: Float = 1f) {
    if (right <= left) return
    path.reset()
    path.moveTo(left + lean, top)
    path.lineTo(right + lean, top)
    path.lineTo(right, bottom)
    path.lineTo(left, bottom)
    path.close()
    drawPath(path, color, alpha = alpha)
}

/**
 * A level meter (ui-design.md "Level meter"): [of] slanted bars stepping up in height, lit up to [level]. Lit bars
 * step from grey to ink and the top lit bar is iris, exactly like the brand mark; unlit bars are the track colour.
 * For "x of y" counts (visits left, onboarding steps). Bars light one by one: on a change the lit edge travels bar
 * by bar (60ms a bar, linear, so each bar visibly takes its turn), and during an entrance burst it counts up from
 * empty. Snaps when animations are off. More than [MAX_BARS] steps are drawn as [MAX_BARS] bars, lit in proportion.
 * One TalkBack stop ([description], with the range).
 */
@Composable
fun LevelMeter(
    level: Int,
    of: Int,
    modifier: Modifier = Modifier,
    height: Dp = 24.dp,
    barWidth: Dp = 5.dp,
    gap: Dp = 3.dp,
    description: String? = null,
) {
    val bars = of.coerceIn(1, MAX_BARS)
    val lit = if (of <= MAX_BARS) level.coerceIn(0, bars).toFloat() else (level.toFloat() / of * bars).coerceIn(0f, bars.toFloat())
    val reduce = LocalReduceMotion.current
    val entrance = LocalEntrance.current
    val shown = remember { Animatable(if (!reduce && entrance?.isOpen() == true) 0f else lit) }
    LaunchedEffect(lit, reduce) {
        if (reduce) shown.snapTo(lit)
        else {
            val steps = abs(lit - shown.value)
            val delay = if (shown.value == 0f && lit > 0f) Motion.STAGGER * 3 else 0
            shown.animateTo(lit, tween((steps * BAR_MS).toInt().coerceAtLeast(1), delayMillis = delay, easing = LinearEasing))
        }
    }
    val track = CcTheme.colors.track
    val low = MaterialTheme.colorScheme.outline
    val ink = MaterialTheme.colorScheme.onSurface
    val accent = MaterialTheme.colorScheme.primary
    val path = remember { Path() }
    val totalW = barWidth * bars + gap * (bars - 1) + height * SLANT
    Canvas(
        modifier.width(totalW).height(height).clearAndSetSemantics {
            description?.let { contentDescription = it }
            progressBarRangeInfo = ProgressBarRangeInfo(level.toFloat().coerceIn(0f, of.toFloat()), 0f..of.toFloat().coerceAtLeast(1f), steps = (of - 1).coerceAtLeast(0))
        },
    ) {
        val w = barWidth.toPx()
        val g = gap.toPx()
        val v = shown.value
        val litBars = kotlin.math.ceil(lit).toInt().coerceAtLeast(1)
        for (i in 0 until bars) {
            val h = size.height * (0.3f + 0.7f * (i + 1) / bars)
            val top = size.height - h
            val left = i * (w + g)
            drawSlantBar(path, track, left, left + w, top, size.height, h * SLANT)
            val on = (v - i).coerceIn(0f, 1f)
            if (on > 0f) {
                // The top lit bar is iris; those under it step from grey up to ink, as in the mark.
                val color = when {
                    i >= litBars - 1 -> accent
                    litBars <= 2 -> ink
                    else -> lerp(low, ink, i / (litBars - 2).toFloat())
                }
                drawSlantBar(path, color, left, left + w, top, size.height, h * SLANT, alpha = on)
            }
        }
    }
}

/** The most bars a [LevelMeter] draws; longer scales are shown in proportion. */
const val MAX_BARS = 8

/** How long the lit edge of a [LevelMeter] takes per bar. */
private const val BAR_MS = 60f

/**
 * The brand mark (ui-design.md "Brand mark", D79): the four Slant Meter bars from `res/drawable/ic_brand_mark.xml`
 * at [height] (its 52:42 proportions kept). Decorative: the app name beside it carries the meaning.
 */
@Composable
fun BrandMark(modifier: Modifier = Modifier, height: Dp = 28.dp) {
    Image(
        painterResource(R.drawable.ic_brand_mark),
        contentDescription = null,
        modifier = modifier.height(height).width(height * (52f / 42f)),
    )
}

/** Draws a thin slanted tick at [x] across the height (a marker on a slanted bar). */
internal fun DrawScope.drawSlantTick(color: Color, x: Float, width: Float) {
    val lean = size.height * FLAT_SLANT
    drawLine(color, Offset(x + lean / 2, 0f), Offset(x - lean / 2, size.height), strokeWidth = width)
}
