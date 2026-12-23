package app.cccompare.android.theme

import androidx.compose.material3.Typography
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp

/**
 * Type scale (ui-design.md section 3). One family, the platform sans (Roboto / Google Sans Text on Pixel), so text
 * matches the system and costs nothing to load. Hierarchy comes from size and weight, never from colour alone.
 * Figures in every amount style are tabular and lining ("tnum", "lnum") so columns of money line up.
 */
private val Sans = FontFamily.Default

private val Trim = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.None)

private fun style(size: Int, line: Int, weight: FontWeight, tracking: Double = 0.0, features: String? = null) = TextStyle(
    fontFamily = Sans,
    fontSize = size.sp,
    lineHeight = line.sp,
    fontWeight = weight,
    letterSpacing = tracking.em,
    fontFeatureSettings = features,
    platformStyle = PlatformTextStyle(includeFontPadding = false),
    lineHeightStyle = Trim,
)

private const val NUM = "tnum, lnum"

internal val CcTypography = Typography(
    displayLarge = style(44, 52, FontWeight.SemiBold, -0.02, NUM),
    displayMedium = style(36, 44, FontWeight.SemiBold, -0.02, NUM),
    displaySmall = style(30, 38, FontWeight.SemiBold, -0.015, NUM),
    headlineLarge = style(28, 34, FontWeight.SemiBold, -0.01),
    headlineMedium = style(24, 30, FontWeight.SemiBold, -0.01),
    headlineSmall = style(20, 26, FontWeight.SemiBold, -0.005),
    titleLarge = style(18, 24, FontWeight.SemiBold),
    titleMedium = style(16, 22, FontWeight.SemiBold),
    titleSmall = style(14, 20, FontWeight.SemiBold),
    bodyLarge = style(16, 24, FontWeight.Normal),
    bodyMedium = style(14, 20, FontWeight.Normal),
    bodySmall = style(12, 16, FontWeight.Normal, 0.005),
    labelLarge = style(14, 20, FontWeight.Medium, 0.005),
    labelMedium = style(12, 16, FontWeight.Medium, 0.01),
    labelSmall = style(11, 14, FontWeight.Medium, 0.02),
)

/** Styles for money and counts. Read through `CcTheme.numbers`. All tabular. */
@Immutable
data class CcNumberStyles(
    /** The one hero figure of a screen (total spend, a balance on its detail screen). */
    val hero: TextStyle,
    /** Figure in a stat tile or a card headline. */
    val large: TextStyle,
    /** Trailing amount in a list row. */
    val row: TextStyle,
    /** Amounts inside sentences or secondary positions. */
    val small: TextStyle,
)

internal val CcNumbers = CcNumberStyles(
    hero = style(40, 46, FontWeight.SemiBold, -0.025, NUM),
    large = style(24, 30, FontWeight.SemiBold, -0.015, NUM),
    row = style(16, 22, FontWeight.Medium, -0.005, NUM),
    small = style(13, 18, FontWeight.Medium, 0.0, NUM),
)

val LocalCcNumbers = staticCompositionLocalOf { CcNumbers }
