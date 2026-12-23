package app.cccompare.android.theme

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.FiniteAnimationSpec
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
    val navBar: Dp = 64.dp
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

/** Corner radii (ui-design.md section 5). */
object Radii {
    /** Code blocks, small tags. */
    val sm: Dp = 8.dp
    /** Leading icon tiles, inputs, banners. */
    val md: Dp = 12.dp
    /** Cards and grouped lists. */
    val lg: Dp = 20.dp
    /** Bottom sheet top corners, dialogs. */
    val xl: Dp = 28.dp
}

internal val CcShapes = Shapes(
    extraSmall = RoundedCornerShape(Radii.sm),
    small = RoundedCornerShape(Radii.sm),
    medium = RoundedCornerShape(Radii.md),
    large = RoundedCornerShape(Radii.lg),
    extraLarge = RoundedCornerShape(Radii.xl),
)

/**
 * Motion tokens (ui-design.md section 7). Durations are short; content enters on a decelerating curve and leaves on an
 * accelerating one. Everything respects [LocalReduceMotion].
 */
object Motion {
    /** Press feedback, chip selection, icon tint. */
    const val SHORT = 120
    /** Content swaps inside a screen, fades, banner in or out. */
    const val MEDIUM = 220
    /** Destination transitions, sheets. */
    const val LONG = 320
    /** Rolling digits and progress fills. */
    const val EMPHASIS = 500

    /** Default curve for anything that moves and stays on screen. */
    val Standard: Easing = CubicBezierEasing(0.2f, 0f, 0f, 1f)
    /** Entering content. */
    val Decelerate: Easing = CubicBezierEasing(0.05f, 0.7f, 0.1f, 1f)
    /** Leaving content. */
    val Accelerate: Easing = CubicBezierEasing(0.3f, 0f, 0.8f, 0.15f)

    fun <T> standard(duration: Int = MEDIUM): FiniteAnimationSpec<T> = tween(duration, easing = Standard)
    fun <T> enter(duration: Int = MEDIUM, delay: Int = 0): FiniteAnimationSpec<T> = tween(duration, delay, Decelerate)
    fun <T> exit(duration: Int = SHORT): FiniteAnimationSpec<T> = tween(duration, easing = Accelerate)
}

/**
 * True when the user turned animations off (animator duration scale 0) or when rendering screenshots. Components then
 * skip shimmer and number rolls and snap to their end state.
 */
val LocalReduceMotion = staticCompositionLocalOf { false }
