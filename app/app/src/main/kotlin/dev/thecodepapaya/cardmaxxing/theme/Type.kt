package dev.thecodepapaya.cardmaxxing.theme

import androidx.compose.material3.Typography
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import dev.thecodepapaya.cardmaxxing.R

/**
 * Type system (ui-design.md section 3). Two bundled SIL OFL families, subset to Latin plus `₹ − ≈` (licences in
 * `assets/licenses/fonts/`):
 *
 * - [DisplayFace] (Manrope, a geometric grotesk): every headline, title and figure. Wide, confident numerals; tight
 *   negative tracking at large sizes.
 * - [TextFace] (Inter): body copy, labels and captions, where small-size legibility matters most.
 *
 * Every number style sets tabular, lining figures (`tnum, lnum`) so money lines up in columns and does not jitter
 * while it counts.
 */
val DisplayFace = FontFamily(
    Font(R.font.manrope_medium, FontWeight.Medium),
    Font(R.font.manrope_semibold, FontWeight.SemiBold),
    Font(R.font.manrope_bold, FontWeight.Bold),
    Font(R.font.manrope_extrabold, FontWeight.ExtraBold),
)

val TextFace = FontFamily(
    Font(R.font.inter_regular, FontWeight.Normal),
    Font(R.font.inter_medium, FontWeight.Medium),
    Font(R.font.inter_semibold, FontWeight.SemiBold),
)

private val Trim = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.None)

private const val NUM = "tnum, lnum"

private fun style(family: FontFamily, size: Int, line: Int, weight: FontWeight, tracking: Double = 0.0, features: String? = null) = TextStyle(
    fontFamily = family,
    fontSize = size.sp,
    lineHeight = line.sp,
    fontWeight = weight,
    letterSpacing = tracking.em,
    fontFeatureSettings = features,
    platformStyle = PlatformTextStyle(includeFontPadding = false),
    lineHeightStyle = Trim,
)

internal val CcTypography = Typography(
    displayLarge = style(DisplayFace, 52, 56, FontWeight.ExtraBold, -0.04, NUM),
    displayMedium = style(DisplayFace, 44, 48, FontWeight.Bold, -0.035, NUM),
    displaySmall = style(DisplayFace, 36, 40, FontWeight.Bold, -0.03, NUM),
    headlineLarge = style(DisplayFace, 32, 36, FontWeight.ExtraBold, -0.04),
    headlineMedium = style(DisplayFace, 26, 30, FontWeight.ExtraBold, -0.035),
    headlineSmall = style(DisplayFace, 22, 26, FontWeight.ExtraBold, -0.03),
    titleLarge = style(DisplayFace, 18, 24, FontWeight.ExtraBold, -0.02),
    titleMedium = style(DisplayFace, 16, 22, FontWeight.Bold, -0.015),
    titleSmall = style(TextFace, 14, 20, FontWeight.SemiBold, -0.006),
    bodyLarge = style(TextFace, 16, 24, FontWeight.Normal, -0.011),
    bodyMedium = style(TextFace, 14, 20, FontWeight.Normal, -0.006),
    bodySmall = style(TextFace, 12, 16, FontWeight.Normal, 0.0),
    labelLarge = style(TextFace, 14, 20, FontWeight.Medium, -0.006),
    labelMedium = style(TextFace, 12, 16, FontWeight.Medium, 0.0),
    labelSmall = style(TextFace, 11, 14, FontWeight.SemiBold, 0.06),
)

/** Styles for money and counts. Read through `CcTheme.numbers`. All Manrope, all tabular. */
@Immutable
data class CcNumberStyles(
    /** The one hero figure of a screen (total dues, a balance on its detail screen). */
    val hero: TextStyle,
    /** Figure in a stat tile or a card headline. */
    val large: TextStyle,
    /** Trailing amount in a list row. */
    val row: TextStyle,
    /** Amounts inside sentences or secondary positions. */
    val small: TextStyle,
)

internal val CcNumbers = CcNumberStyles(
    hero = style(DisplayFace, 52, 56, FontWeight.ExtraBold, -0.055, NUM),
    large = style(DisplayFace, 28, 32, FontWeight.ExtraBold, -0.04, NUM),
    row = style(DisplayFace, 16, 22, FontWeight.Bold, -0.02, NUM),
    small = style(DisplayFace, 13, 18, FontWeight.SemiBold, 0.0, NUM),
)

/**
 * The section overline (ui-design.md "Section header"): small, tracked-out capitals in the muted ink. Uppercasing is
 * done when drawing; the semantics keep the sentence-case text for TalkBack and tests.
 */
internal val Overline = style(TextFace, 11, 14, FontWeight.SemiBold, 0.14)

val LocalCcNumbers = staticCompositionLocalOf { CcNumbers }
