package dev.thecodepapaya.cardmaxxing.ui.design

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.foundation.shape.GenericShape
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Dp
import dev.thecodepapaya.cardmaxxing.theme.CcTheme
import dev.thecodepapaya.cardmaxxing.theme.LocalReduceMotion
import dev.thecodepapaya.cardmaxxing.theme.Motion
import dev.thecodepapaya.cardmaxxing.theme.Sizes
import dev.thecodepapaya.cardmaxxing.theme.Spacing
import kotlin.math.abs
import kotlin.math.ceil

// =====================================================================================================================
// The slant motif (ui-design.md section 6, "Slant", D80/D84): the app's mark is four italic bars stepping up like a
// level meter at max, the last one lit in iris. It is the app's signature and appears in exactly these forms:
//
//   SlantTick      the small iris tick that leads every section header and hero label
//   LevelMeter     "x of y" counts as stepped bars, at least four (benefit quotas, the Benefits hero, Home's headline)
//   segmented bar  progress toward a threshold or cap as a row of slanted segments, lit grey → ink → iris tip
//   MeterGlyph     empty (dim bars), error (last bar red) and done (the full mark) states
//   BrandMark      the mark itself, drawn from theme tokens so it holds up in both themes
//
// Everything here is drawn in the draw phase from theme tokens.
// =====================================================================================================================

/** The lean of the brand bars: tan 13°, horizontal offset per unit of height for tall bars (the level meter). */
const val SLANT = 0.23f

/**
 * The lean of a thin horizontal bar (progress, split), as a fraction of its height. A true 13° lean is invisible on
 * a 6dp bar, so flat bars cut their ends at a steeper, still clearly italic angle.
 */
const val FLAT_SLANT = 0.8f

/** Bar width and gap of a meter as fractions of its height: the brand mark's proportions. */
private const val BAR_W = 0.2f
private const val BAR_GAP_F = 0.11f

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
 * Height of bar [i] of [bars] as a fraction of the meter. Steps up linearly to full height in the mark's steps (each
 * bar 23% of the height taller than the one before, so two bars read as the mark's top two, not a dot and a bar),
 * starting no lower than 30% when there are more than four bars.
 */
internal fun meterBarHeight(i: Int, bars: Int): Float {
    if (bars <= 1) return 1f
    val first = maxOf(0.3f, 1f - MARK_STEP * (bars - 1))
    return first + (1f - first) * i / (bars - 1)
}

/** The mark's step between bars, as a fraction of the tallest. */
private const val MARK_STEP = 0.233f

/** The colours a meter is drawn with, read from the theme once per composition. */
@Immutable
internal class MeterColors(val track: Color, val low: Color, val ink: Color, val accent: Color)

@Composable
internal fun meterColors(): MeterColors = MeterColors(
    track = CcTheme.colors.track,
    low = MaterialTheme.colorScheme.outline,
    ink = MaterialTheme.colorScheme.onSurface,
    accent = MaterialTheme.colorScheme.primary,
)

/** Colour of lit bar [i] when [litBars] are lit: grey stepping up to ink, the top one iris (or [top]). */
internal fun MeterColors.lit(i: Int, litBars: Int, top: Color = accent): Color = when {
    i >= litBars - 1 -> top
    litBars <= 2 -> ink
    else -> lerp(low, ink, i / (litBars - 2).toFloat())
}

/**
 * Draws a stepped meter of [bars] bars filling the canvas height, [shown] of them lit (fractional: the partly lit bar
 * fades in). [litBars] decides the colour steps; [top] colours the top lit bar.
 */
internal fun DrawScope.drawMeter(path: Path, c: MeterColors, bars: Int, shown: Float, litBars: Int, barWidth: Float, gap: Float, top: Color = c.accent) {
    for (i in 0 until bars) {
        val h = size.height * meterBarHeight(i, bars)
        val barTop = size.height - h
        val left = i * (barWidth + gap)
        drawSlantBar(path, c.track, left, left + barWidth, barTop, size.height, h * SLANT)
        val on = (shown - i).coerceIn(0f, 1f)
        if (on > 0f) drawSlantBar(path, c.lit(i, litBars, top), left, left + barWidth, barTop, size.height, h * SLANT, alpha = on)
    }
}

/** Width of a meter of [bars] bars at [height]. */
internal fun meterWidth(bars: Int, height: Dp): Dp = height * (BAR_W * bars + BAR_GAP_F * (bars - 1) + SLANT)

/**
 * The shape of a level meter: how many bars it draws and how many are lit (ui-design.md "Level meter"). The meter
 * always has at least [minBars] bars, so it reads as the mark and never as a slash: a quota from [minBars] to
 * [MAX_BARS] gets one bar per step, lit exactly; a smaller or larger quota is mapped onto the bars in proportion,
 * rounded to whole bars, but never all lit while some are left to use and never none lit while one is left. An unknown
 * or zero quota ([of] ≤ 0) is [minBars] dim bars.
 */
internal fun meterShape(level: Int, of: Int, minBars: Int = METER_MIN_BARS): MeterShape {
    if (of <= 0) return MeterShape(minBars, 0)
    val bars = of.coerceIn(minBars, MAX_BARS)
    val left = level.coerceIn(0, of)
    if (bars == of) return MeterShape(bars, left)
    val lit = when (left) {
        0 -> 0
        of -> bars
        else -> Math.round(left.toFloat() * bars / of).coerceIn(1, bars - 1)
    }
    return MeterShape(bars, lit)
}

/** [bars] drawn, [lit] of them lit. */
internal data class MeterShape(val bars: Int, val lit: Int)

/** The fewest bars a [LevelMeter] draws: the mark's own four, so one or two steps never read as punctuation. */
const val METER_MIN_BARS = 4

/**
 * A level meter (ui-design.md "Level meter"): slanted bars stepping up in height, lit for [level] of [of]. Lit bars
 * step from grey to ink and the top lit bar is iris, exactly like the brand mark; unlit bars are the track colour.
 * Bar width and gap follow the mark's proportions at any [height]. For "x of y" counts (visits left). The quota is
 * mapped onto at least [minBars] bars ([meterShape]): 1 of 1 lights all four, 1 of 2 two, 0 none, an unknown quota
 * ([of] ≤ 0) is four dim bars; more than [MAX_BARS] steps are lit in proportion. Pass a smaller [minBars] where the
 * steps themselves are the point (the onboarding page meter). Bars light one by one: on a change the lit edge travels
 * bar by bar (60ms a bar, linear, so each bar visibly takes its turn), and during an entrance burst it counts up from
 * empty. Snaps when animations are off. One TalkBack stop ([description], with the exact range).
 */
@Composable
fun LevelMeter(
    level: Int,
    of: Int,
    modifier: Modifier = Modifier,
    height: Dp = Sizes.meter,
    description: String? = null,
    minBars: Int = METER_MIN_BARS,
) {
    val shape = meterShape(level, of, minBars)
    val bars = shape.bars
    val shown = rememberLitEdge(shape.lit.toFloat())
    val colors = meterColors()
    val path = remember { Path() }
    Canvas(
        modifier.width(meterWidth(bars, height)).height(height).clearAndSetSemantics {
            description?.let { contentDescription = it }
            if (of > 0) progressBarRangeInfo = ProgressBarRangeInfo(level.toFloat().coerceIn(0f, of.toFloat()), 0f..of.toFloat(), steps = (of - 1).coerceAtLeast(0))
        },
    ) {
        // The iris head travels with the lit edge: whichever bar is lighting (or going out) is the top one.
        val v = shown.value
        drawMeter(path, colors, bars, v, ceil(v - EDGE_EPS).toInt().coerceAtLeast(1), size.height * BAR_W, size.height * BAR_GAP_F)
    }
}

/** Width of a [LevelMeter] for [of] at [height], for placeholders shaped like one. */
fun levelMeterWidth(of: Int, height: Dp, minBars: Int = METER_MIN_BARS): Dp = meterWidth(meterShape(0, of, minBars).bars, height)

/**
 * The outline of a [bars]-bar level meter as a clip shape, for loading states: `Modifier.skeleton(meterSkeletonShape())`
 * on a box sized by [levelMeterWidth] gives a shimmering meter in the mark's silhouette.
 */
fun meterSkeletonShape(bars: Int = METER_MIN_BARS): Shape = GenericShape { size, _ ->
    val w = size.height * BAR_W
    val g = size.height * BAR_GAP_F
    for (i in 0 until bars) {
        val h = size.height * meterBarHeight(i, bars)
        val left = i * (w + g)
        val top = size.height - h
        val lean = h * SLANT
        moveTo(left + lean, top)
        lineTo(left + w + lean, top)
        lineTo(left + w, size.height)
        lineTo(left, size.height)
        close()
    }
}

/**
 * The lit edge of a meter as an animated value: travels bar by bar ([BAR_MS] a bar, linear) on a change and counts up
 * from empty during an entrance burst, after the card it sits in has started to rise. Read it only in the draw phase.
 */
@Composable
internal fun rememberLitEdge(lit: Float): Animatable<Float, *> {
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
    return shown
}

/** The most bars a [LevelMeter] draws; longer scales are shown in proportion. */
const val MAX_BARS = 8

/** Float slack when deciding which bar the lit edge is on (2.0000001 is still on bar 2). */
internal const val EDGE_EPS = 0.001f

/** How long the lit edge of a meter takes per bar. */
internal const val BAR_MS = 60f

/** What a [MeterGlyph] says. */
enum class MeterMood {
    /** Nothing yet: four dim bars. */
    Empty,
    /** Something failed: dim bars, the last one red. */
    Error,
    /** All done: the full mark, lit bar by bar. */
    Done,
}

/**
 * The brand bars standing in for an empty, error or done state (ui-design.md "Empty state", "Error state"): four
 * slanted bars stepping up. Empty: all track. Error: track with the top bar in the danger colour. Done: the full mark,
 * lit bar by bar as it appears. Decorative: the title beside it carries the meaning.
 */
@Composable
fun MeterGlyph(mood: MeterMood, modifier: Modifier = Modifier, height: Dp = Sizes.meterGlyph) {
    // Standing alone on the canvas, the dim bars use the outline at low strength rather than the progress track,
    // which all but vanishes on the light canvas.
    val base = meterColors()
    val colors = MeterColors(MaterialTheme.colorScheme.outline.copy(alpha = GLYPH_DIM), base.low, base.ink, base.accent)
    val danger = MaterialTheme.colorScheme.error
    val target = when (mood) {
        MeterMood.Empty -> 0f
        MeterMood.Error -> 1f
        MeterMood.Done -> GLYPH_BARS.toFloat()
    }
    val shown = rememberLitEdge(target)
    val path = remember { Path() }
    Canvas(modifier.width(meterWidth(GLYPH_BARS, height)).height(height)) {
        val w = size.height * BAR_W
        val g = size.height * BAR_GAP_F
        if (mood == MeterMood.Error) {
            // Only the top bar lights, in red: the meter that stopped short.
            drawMeter(path, colors, GLYPH_BARS, 0f, 1, w, g)
            val i = GLYPH_BARS - 1
            val left = i * (w + g)
            drawSlantBar(path, danger, left, left + w, 0f, size.height, size.height * SLANT, alpha = shown.value.coerceIn(0f, 1f))
        } else {
            val v = shown.value
            drawMeter(path, colors, GLYPH_BARS, v, ceil(v - EDGE_EPS).toInt().coerceAtLeast(1), w, g)
        }
    }
}

private const val GLYPH_BARS = 4

/** Strength of the unlit bars of a [MeterGlyph]. */
private const val GLYPH_DIM = 0.4f

/**
 * The brand mark (ui-design.md "Brand mark", D79): the four Slant Meter bars at [height], drawn from theme tokens
 * (outline, faint ink, ink, iris) so the short bars stay visible on the light canvas too. Decorative: the app name
 * beside it carries the meaning.
 */
@Composable
fun BrandMark(modifier: Modifier = Modifier, height: Dp = Sizes.icon) {
    val low = MaterialTheme.colorScheme.outline
    val mid = CcTheme.colors.inkFaint
    val ink = MaterialTheme.colorScheme.onSurface
    val accent = MaterialTheme.colorScheme.primary
    val path = remember { Path() }
    Canvas(modifier.width(meterWidth(GLYPH_BARS, height)).height(height)) {
        val w = size.height * BAR_W
        val g = size.height * BAR_GAP_F
        val fills = arrayOf(low, mid, ink, accent)
        for (i in 0 until GLYPH_BARS) {
            val h = size.height * meterBarHeight(i, GLYPH_BARS)
            val left = i * (w + g)
            drawSlantBar(path, fills[i], left, left + w, size.height - h, size.height, h * SLANT)
        }
    }
}

/**
 * The small slanted tick that leads a section header or a hero label (ui-design.md "Section header"): one iris bar
 * at the brand lean, [height] tall. Decorative.
 */
@Composable
fun SlantTick(modifier: Modifier = Modifier, height: Dp = Sizes.tick, color: Color = MaterialTheme.colorScheme.primary) {
    val path = remember { Path() }
    // Grows with the text it leads (up to font scale 1.3), so it never shrinks to a stray "I" beside large text.
    val h = height * LocalDensity.current.fontScale.coerceIn(1f, 1.3f)
    Canvas(modifier.width(h * (TICK_W + SLANT)).height(h)) {
        drawSlantBar(path, color, 0f, size.height * TICK_W, 0f, size.height, size.height * SLANT)
    }
}

/** Width of a [SlantTick] as a fraction of its height: wide enough to read as a bar, not a letter. */
private const val TICK_W = 0.36f

/**
 * The label over a screen's hero figure, led by the [SlantTick] (ui-design.md "Amount display"): every hero on every
 * screen opens the same way.
 */
@Composable
fun HeroLabel(text: String, modifier: Modifier = Modifier, style: TextStyle = MaterialTheme.typography.labelLarge) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        SlantTick()
        Spacer(Modifier.width(Spacing.sm))
        Text(text, style = style, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** Draws a thin slanted tick at [x] across the height (a marker on a slanted bar). */
internal fun DrawScope.drawSlantTick(color: Color, x: Float, width: Float) {
    val lean = size.height * FLAT_SLANT
    drawLine(color, Offset(x + lean / 2, 0f), Offset(x - lean / 2, size.height), strokeWidth = width)
}

/**
 * The slant on a card face (ui-design.md "Card face"): two bands of light at the brand lean across the right half of
 * the face, the wider one fainter, like the mark's bars seen through the plastic. Drawn behind the face's content,
 * in the draw phase; no bitmaps.
 */
fun Modifier.faceBands(): Modifier = drawWithCache {
    val path = Path()
    val h = size.height
    val lean = h * SLANT
    onDrawBehind {
        drawSlantBar(path, FaceBand, size.width * 0.52f - lean, size.width * 0.70f - lean, 0f, h, lean, alpha = 0.06f)
        drawSlantBar(path, FaceBand, size.width * 0.76f - lean, size.width * 0.84f - lean, 0f, h, lean, alpha = 0.09f)
    }
}

/** Light on a card face: the face's own white (faces are jewel tones in both themes). */
private val FaceBand = Color.White

/** The pressed-in look of a card face's digits: a one-pixel dark edge under each glyph. */
internal val EmbossShadow = Shadow(Color.Black.copy(alpha = 0.35f), Offset(0f, 1.5f), 0f)

/**
 * The mark as printed on a large card face (a [CardPlate], a [CardFace] from 88dp): the four bars in the face's own
 * white, stepping up in strength. Decorative.
 */
@Composable
internal fun FaceMark(modifier: Modifier = Modifier, height: Dp = Sizes.tick) {
    val path = remember { Path() }
    Canvas(modifier.width(meterWidth(GLYPH_BARS, height)).height(height)) {
        val w = size.height * BAR_W
        val g = size.height * BAR_GAP_F
        for (i in 0 until GLYPH_BARS) {
            val h = size.height * meterBarHeight(i, GLYPH_BARS)
            val left = i * (w + g)
            drawSlantBar(path, FaceBand, left, left + w, size.height - h, size.height, h * SLANT, alpha = FACE_MARK_ALPHA[i])
        }
    }
}

private val FACE_MARK_ALPHA = floatArrayOf(0.3f, 0.45f, 0.65f, 0.9f)
