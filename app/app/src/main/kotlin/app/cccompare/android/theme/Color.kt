package app.cccompare.android.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

/**
 * Fixed palette (docs/specs/ui-design.md section 2). Neutral, slightly cool greys carry almost everything; one indigo
 * accent marks what is interactive or selected; green, amber and red are reserved for meaning (money in or a goal met,
 * something needing attention, something wrong). Every text pair here passes WCAG AA (4.5:1) on its background.
 */
internal object Palette {
    // Light
    val LBackground = Color(0xFFF5F6F8)
    val LCard = Color(0xFFFFFFFF)
    val LContainerLow = Color(0xFFF9FAFB)
    val LContainer = Color(0xFFEEF0F3)
    val LContainerHigh = Color(0xFFE6E9ED)
    val LContainerHighest = Color(0xFFDDE1E6)
    val LInk = Color(0xFF13161B)
    val LInkMuted = Color(0xFF575E69)
    val LInkFaint = Color(0xFF676E79)
    val LOutline = Color(0xFF8A919C)
    val LHairline = Color(0xFFE4E7EB)
    val LPrimary = Color(0xFF2E47C7)
    val LOnPrimary = Color(0xFFFFFFFF)
    val LPrimaryContainer = Color(0xFFE4E8FC)
    val LOnPrimaryContainer = Color(0xFF15246B)
    val LPositive = Color(0xFF0B7A4F)
    val LPositiveContainer = Color(0xFFDDF2E7)
    val LOnPositiveContainer = Color(0xFF053D27)
    val LWarning = Color(0xFF8C5600)
    val LWarningContainer = Color(0xFFFBEFD7)
    val LOnWarningContainer = Color(0xFF4A2E00)
    val LError = Color(0xFFBE3127)
    val LErrorContainer = Color(0xFFFCE5E2)
    val LOnErrorContainer = Color(0xFF6B140E)
    val LSkeleton = Color(0xFFE8EBEF)
    val LSkeletonHighlight = Color(0xFFF4F6F8)

    // Dark
    val DBackground = Color(0xFF0C0E11)
    val DCard = Color(0xFF16191D)
    val DContainerLow = Color(0xFF121418)
    val DContainer = Color(0xFF1D2025)
    val DContainerHigh = Color(0xFF25292F)
    val DContainerHighest = Color(0xFF2D3238)
    val DInk = Color(0xFFEDEFF2)
    val DInkMuted = Color(0xFFA4AAB4)
    val DInkFaint = Color(0xFF858C97)
    val DOutline = Color(0xFF6E7580)
    val DHairline = Color(0xFF262A30)
    val DPrimary = Color(0xFFAAB8FF)
    val DOnPrimary = Color(0xFF0E1C69)
    val DPrimaryContainer = Color(0xFF243378)
    val DOnPrimaryContainer = Color(0xFFDFE4FF)
    val DPositive = Color(0xFF5CD39C)
    val DPositiveContainer = Color(0xFF0F3826)
    val DOnPositiveContainer = Color(0xFFC0F1D8)
    val DWarning = Color(0xFFF2BA5E)
    val DWarningContainer = Color(0xFF3B2908)
    val DOnWarningContainer = Color(0xFFFCE4BA)
    val DError = Color(0xFFFF8E82)
    val DErrorContainer = Color(0xFF4A1612)
    val DOnErrorContainer = Color(0xFFFFDAD5)
    val DSkeleton = Color(0xFF1F2328)
    val DSkeletonHighlight = Color(0xFF2A2E34)

    /** Categorical series for breakdown bars, in order. Distinguishable in both themes; never the only signal. */
    val LSeries = listOf(Color(0xFF2E47C7), Color(0xFF0E8A7E), Color(0xFFC2620A), Color(0xFF8A3FB5), Color(0xFF3C7BD9), Color(0xFFB8336A))
    val DSeries = listOf(Color(0xFFAAB8FF), Color(0xFF5BCFC2), Color(0xFFF2A65E), Color(0xFFD3A0F0), Color(0xFF8DB9F7), Color(0xFFF59AC0))
}

internal val LightColorScheme: ColorScheme = lightColorScheme(
    primary = Palette.LPrimary,
    onPrimary = Palette.LOnPrimary,
    primaryContainer = Palette.LPrimaryContainer,
    onPrimaryContainer = Palette.LOnPrimaryContainer,
    inversePrimary = Palette.DPrimary,
    secondary = Palette.LInkMuted,
    onSecondary = Color.White,
    secondaryContainer = Palette.LContainer,
    onSecondaryContainer = Palette.LInk,
    tertiary = Palette.LPositive,
    onTertiary = Color.White,
    tertiaryContainer = Palette.LPositiveContainer,
    onTertiaryContainer = Palette.LOnPositiveContainer,
    background = Palette.LBackground,
    onBackground = Palette.LInk,
    surface = Palette.LBackground,
    onSurface = Palette.LInk,
    surfaceVariant = Palette.LContainer,
    onSurfaceVariant = Palette.LInkMuted,
    surfaceTint = Color.Transparent,
    inverseSurface = Palette.DCard,
    inverseOnSurface = Palette.DInk,
    error = Palette.LError,
    onError = Color.White,
    errorContainer = Palette.LErrorContainer,
    onErrorContainer = Palette.LOnErrorContainer,
    outline = Palette.LOutline,
    outlineVariant = Palette.LHairline,
    scrim = Color(0xFF000000),
    surfaceBright = Palette.LCard,
    surfaceDim = Palette.LContainerHigh,
    surfaceContainerLowest = Palette.LCard,
    surfaceContainerLow = Palette.LContainerLow,
    surfaceContainer = Palette.LContainer,
    surfaceContainerHigh = Palette.LContainerHigh,
    surfaceContainerHighest = Palette.LContainerHighest,
)

internal val DarkColorScheme: ColorScheme = darkColorScheme(
    primary = Palette.DPrimary,
    onPrimary = Palette.DOnPrimary,
    primaryContainer = Palette.DPrimaryContainer,
    onPrimaryContainer = Palette.DOnPrimaryContainer,
    inversePrimary = Palette.LPrimary,
    secondary = Palette.DInkMuted,
    onSecondary = Palette.DBackground,
    secondaryContainer = Palette.DContainerHigh,
    onSecondaryContainer = Palette.DInk,
    tertiary = Palette.DPositive,
    onTertiary = Color(0xFF00391F),
    tertiaryContainer = Palette.DPositiveContainer,
    onTertiaryContainer = Palette.DOnPositiveContainer,
    background = Palette.DBackground,
    onBackground = Palette.DInk,
    surface = Palette.DBackground,
    onSurface = Palette.DInk,
    surfaceVariant = Palette.DContainer,
    onSurfaceVariant = Palette.DInkMuted,
    surfaceTint = Color.Transparent,
    inverseSurface = Palette.LCard,
    inverseOnSurface = Palette.LInk,
    error = Palette.DError,
    onError = Color(0xFF5C0F09),
    errorContainer = Palette.DErrorContainer,
    onErrorContainer = Palette.DOnErrorContainer,
    outline = Palette.DOutline,
    outlineVariant = Palette.DHairline,
    scrim = Color(0xFF000000),
    surfaceBright = Palette.DContainerHighest,
    surfaceDim = Palette.DBackground,
    surfaceContainerLowest = Palette.DContainerLow,
    surfaceContainerLow = Palette.DContainerLow,
    surfaceContainer = Palette.DContainer,
    surfaceContainerHigh = Palette.DContainerHigh,
    surfaceContainerHighest = Palette.DContainerHighest,
)

/**
 * Colour roles Material 3 has no slot for. Read them through `CcTheme.colors`. The semantic roles are fixed even if
 * dynamic colour is ever switched on, because green must keep meaning "money in / goal met".
 */
@Immutable
data class CcColors(
    /** Raised content surface: cards, grouped lists, sheets. Sits on `colorScheme.background`. */
    val card: Color,
    /** 1dp separators inside cards and under a scrolled top bar. */
    val hairline: Color,
    /** Third level of text: timestamps, provenance lines. Only for text 12sp and up; passes AA on card and background. */
    val inkFaint: Color,
    val positive: Color,
    val positiveContainer: Color,
    val onPositiveContainer: Color,
    val warning: Color,
    val warningContainer: Color,
    val onWarningContainer: Color,
    val skeleton: Color,
    val skeletonHighlight: Color,
    /** Progress track behind a filled bar. */
    val track: Color,
    /** Ordered categorical colours for breakdown bars. */
    val series: List<Color>,
    val isDark: Boolean,
)

internal val LightCcColors = CcColors(
    card = Palette.LCard,
    hairline = Palette.LHairline,
    inkFaint = Palette.LInkFaint,
    positive = Palette.LPositive,
    positiveContainer = Palette.LPositiveContainer,
    onPositiveContainer = Palette.LOnPositiveContainer,
    warning = Palette.LWarning,
    warningContainer = Palette.LWarningContainer,
    onWarningContainer = Palette.LOnWarningContainer,
    skeleton = Palette.LSkeleton,
    skeletonHighlight = Palette.LSkeletonHighlight,
    track = Palette.LContainer,
    series = Palette.LSeries,
    isDark = false,
)

internal val DarkCcColors = CcColors(
    card = Palette.DCard,
    hairline = Palette.DHairline,
    inkFaint = Palette.DInkFaint,
    positive = Palette.DPositive,
    positiveContainer = Palette.DPositiveContainer,
    onPositiveContainer = Palette.DOnPositiveContainer,
    warning = Palette.DWarning,
    warningContainer = Palette.DWarningContainer,
    onWarningContainer = Palette.DOnWarningContainer,
    skeleton = Palette.DSkeleton,
    skeletonHighlight = Palette.DSkeletonHighlight,
    track = Palette.DContainerHigh,
    series = Palette.DSeries,
    isDark = true,
)

val LocalCcColors = staticCompositionLocalOf { LightCcColors }
