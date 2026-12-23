package dev.thecodepapaya.cardmaxxing.theme

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Shapes
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** Spacing scale (ui-design.md section 4). Use these names, never raw numbers, for padding and gaps. */
object Spacing {
    /** 2dp: hairline gaps, e.g. between an amount and its tag. */
    val xxs: Dp = 2.dp
    /** 4dp: label to value inside one element. */
    val xs: Dp = 4.dp
    /** 8dp: between related lines; chip gap. */
    val sm: Dp = 8.dp
    /** 12dp: between elements inside a card. */
    val md: Dp = 12.dp
    /** 16dp: card padding; list row horizontal padding. */
    val lg: Dp = 16.dp
    /** 20dp: screen gutter (left and right edge of every screen). */
    val gutter: Dp = 20.dp
    /** 24dp: between a section's last card and the next section header. */
    val xl: Dp = 24.dp
    /** 32dp: around empty and error states. */
    val xxl: Dp = 32.dp
    /** 48dp: top of a full-screen empty state. */
    val xxxl: Dp = 48.dp
}

/** Fixed sizes. */
object Sizes {
    /** Minimum touch target for anything tappable. */
    val touch: Dp = 48.dp
    /** One-line list row. */
    val rowMin: Dp = 56.dp
    /** Two-line list row. */
    val rowTwoLine: Dp = 64.dp
    /** Visible height of an interactive chip (inside its [touch] target). */
    val chip: Dp = 36.dp
    /** Pinned top bar, below the status bar. */
    val topBar: Dp = 56.dp
    /** Bottom navigation bar, above the gesture inset. */
    val navBar: Dp = 68.dp
    /** The primary button: taller than the 48dp minimum, so the one main action has weight. */
    val primaryButton: Dp = 52.dp
    val iconSmall: Dp = 16.dp
    val icon: Dp = 22.dp
    /** Leading tile of a list row (icon in a rounded square). */
    val leading: Dp = 40.dp
    /** A `CardGlyph` (card face) leading a row; 44dp wide so card and account rows line up. */
    val cardGlyph: Dp = 44.dp
    /** Progress bar thickness. */
    val progress: Dp = 6.dp
    val hairline: Dp = 1.dp
}

/** Corner radii (ui-design.md section 5). Bigger surfaces get bigger corners. */
object Radii {
    /** Code blocks, small tags, card-glyph faces. */
    val sm: Dp = 8.dp
    /** Leading icon tiles, inputs, banners, choice rows. */
    val md: Dp = 14.dp
    /** Cards and grouped lists. */
    val lg: Dp = 24.dp
    /** Bottom sheet top corners, hero surfaces. */
    val xl: Dp = 32.dp
}

internal val CcShapes = Shapes(
    extraSmall = RoundedCornerShape(Radii.sm),
    small = RoundedCornerShape(Radii.sm),
    medium = RoundedCornerShape(Radii.md),
    large = RoundedCornerShape(Radii.lg),
    extraLarge = RoundedCornerShape(Radii.xl),
)

/**
 * Motion tokens (ui-design.md section 7). Two families:
 *
 * - **Springs** for anything the finger drives or that should feel physical (press, indicator, sheet, chips,
 *   counts). Springs are interruptible and carry velocity, so a second tap mid-animation never jumps.
 * - **Tweens** with the emphasized curves for choreographed, time-boxed changes (screen transitions, entrances,
 *   fades), so sequences stay in step.
 *
 * Choreography: what matters most moves first. Entrances rise [ENTER_RISE_DP] and fade in over [ENTER] ms on
 * [EmphasizedDecelerate], each list item [STAGGER] ms after the one above, capped at [STAGGER_MAX] items so the last
 * one lands within ~0.7s. Leaving is always faster than entering. Everything snaps when [LocalReduceMotion] is set
 * (system "Remove animations", previews, screenshots).
 */
object Motion {
    /** Colour and tint changes, press release fades. */
    const val SHORT = 150
    /** Content swaps inside a screen, fades, banner in or out. */
    const val MEDIUM = 250
    /** Destination transitions. */
    const val LONG = 400
    /** Number counts and progress fills. */
    const val EMPHASIS = 700
    /** One item's entrance. */
    const val ENTER = 420
    /** Delay between consecutive items of a staggered entrance. */
    const val STAGGER = 45
    /** Items after this index enter together with it. */
    const val STAGGER_MAX = 8
    /** How far an entering item rises, in dp. */
    const val ENTER_RISE_DP = 18

    /** Default curve for anything that moves and stays on screen. */
    val Standard: Easing = CubicBezierEasing(0.2f, 0f, 0f, 1f)
    /** Entering content: fast start, long gentle landing. */
    val EmphasizedDecelerate: Easing = CubicBezierEasing(0.05f, 0.7f, 0.1f, 1f)
    /** Leaving content: slow start, quick exit. */
    val EmphasizedAccelerate: Easing = CubicBezierEasing(0.3f, 0f, 0.8f, 0.15f)
    /** Kept for existing callers: same as [EmphasizedDecelerate]. */
    val Decelerate: Easing = EmphasizedDecelerate
    /** Kept for existing callers: same as [EmphasizedAccelerate]. */
    val Accelerate: Easing = EmphasizedAccelerate

    fun <T> standard(duration: Int = MEDIUM): FiniteAnimationSpec<T> = tween(duration, easing = Standard)
    fun <T> enter(duration: Int = MEDIUM, delay: Int = 0): FiniteAnimationSpec<T> = tween(duration, delay, EmphasizedDecelerate)
    fun <T> exit(duration: Int = SHORT): FiniteAnimationSpec<T> = tween(duration, easing = EmphasizedAccelerate)

    /** Press down: quick and firm, no overshoot. */
    fun <T> pressIn(): SpringSpec<T> = spring(dampingRatio = 1f, stiffness = 2400f)
    /** Press release: springs back with a small, physical overshoot. */
    fun <T> pressOut(): SpringSpec<T> = spring(dampingRatio = 0.5f, stiffness = 900f)
    /** Indicators, chips, toggles, segmented controls: snappy with a hint of give. */
    fun <T> snappy(): SpringSpec<T> = spring(dampingRatio = 0.78f, stiffness = 700f)
    /** Larger surfaces (sheets, expanding sections): smooth, settles without bounce. */
    fun <T> gentle(): SpringSpec<T> = spring(dampingRatio = 0.92f, stiffness = 320f)
    /** Confirmations and pop-ins (a check appearing, an empty-state glyph): visible bounce. */
    fun <T> bouncy(): SpringSpec<T> = spring(dampingRatio = 0.55f, stiffness = 500f)
}

/**
 * True when the user turned animations off (animator duration scale 0) or when rendering screenshots. Components then
 * skip shimmer, entrances and counts and snap to their end state.
 */
val LocalReduceMotion = staticCompositionLocalOf { false }
