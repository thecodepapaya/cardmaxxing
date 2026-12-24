package dev.thecodepapaya.cardmaxxing.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

/**
 * Fixed palette (docs/specs/ui-design.md section 2). Dark is the primary theme: a near-black canvas, four surface
 * levels that step up in lightness (depth comes from tone, not from borders or shadows), three text levels, one
 * signature accent (iris) used sparingly against monochrome, and semantic tones (positive, warning, danger) tuned for
 * black. Light is derived from the same roles. Every text pair here passes WCAG AA (4.5:1) on the surfaces it is used
 * on; contrast figures are in the spec.
 */
internal object Palette {
    // ----- Dark (primary) -----
    /** Canvas: the screen. Near-black with a hint of cool, so pure-black OLED smear is avoided and surfaces read. */
    val DCanvas = Color(0xFF060708)
    /** Surface 1: cards, grouped lists, sheets, the bottom bar's pill. */
    val DS1 = Color(0xFF101114)
    /** Surface 2: inputs, tiles and chips inside a card; skeleton base. */
    val DS2 = Color(0xFF17181C)
    /** Surface 3: pressed and selected fills, switch track off, navigation indicator. */
    val DS3 = Color(0xFF1F2025)
    /** Surface 4: the highest level (snackbar, tooltips). */
    val DS4 = Color(0xFF292A30)
    val DInk = Color(0xFFF3F4F6)
    val DMuted = Color(0xFFA3A6AE)
    val DFaint = Color(0xFF8E919A)
    val DOutline = Color(0xFF5E616A)
    val DHairline = Color(0xFF1D1E23)
    val DAccent = Color(0xFFA39DFF)
    val DOnAccent = Color(0xFF120D5C)
    val DAccentContainer = Color(0xFF1F1D4D)
    val DOnAccentContainer = Color(0xFFE1DEFF)
    val DPositive = Color(0xFF4ADE9B)
    val DPositiveContainer = Color(0xFF0C2119)
    val DOnPositiveContainer = Color(0xFFBDF5D9)
    val DWarning = Color(0xFFFFB84D)
    val DWarningContainer = Color(0xFF221A0E)
    val DOnWarningContainer = Color(0xFFFFE2B3)
    val DError = Color(0xFFFF7A70)
    val DErrorContainer = Color(0xFF281316)
    val DOnErrorContainer = Color(0xFFFFD3CE)

    // ----- Light (derived from the same roles) -----
    val LCanvas = Color(0xFFF3F3F5)
    val LS1 = Color(0xFFFFFFFF)
    val LS2 = Color(0xFFECECEF)
    val LS3 = Color(0xFFE3E3E7)
    val LS4 = Color(0xFFD8D8DD)
    val LInk = Color(0xFF0A0B0D)
    val LMuted = Color(0xFF55585F)
    val LFaint = Color(0xFF60636A)
    val LOutline = Color(0xFF85888F)
    val LHairline = Color(0xFFE4E4E8)
    val LAccent = Color(0xFF4B3FD6)
    val LOnAccent = Color(0xFFFFFFFF)
    val LAccentContainer = Color(0xFFE7E4FC)
    val LOnAccentContainer = Color(0xFF1C1470)
    val LPositive = Color(0xFF086C41)
    val LPositiveContainer = Color(0xFFDDF3E8)
    val LOnPositiveContainer = Color(0xFF05402A)
    val LWarning = Color(0xFF895200)
    val LWarningContainer = Color(0xFFFAEED6)
    val LOnWarningContainer = Color(0xFF4A2E00)
    val LError = Color(0xFFB22C25)
    val LErrorContainer = Color(0xFFFBE3E0)
    val LOnErrorContainer = Color(0xFF6E140E)

    /** Categorical series (breakdown bars, monograms, swatches), in order. Same hues as [CardFaces]. */
    val DSeries = listOf(Color(0xFF8E98FF), Color(0xFF45CDBE), Color(0xFFF0A25A), Color(0xFFC89AF5), Color(0xFF74B4F7), Color(0xFFF28AB3))
    val LSeries = listOf(Color(0xFF4B53D9), Color(0xFF0C8A7D), Color(0xFFB8610C), Color(0xFF8840C2), Color(0xFF2F72CF), Color(0xFFB83570))

    /**
     * Card faces for `CardGlyph`: deep jewel tones with a lighter top-left, so a card looks like a physical card on
     * black. Index-aligned with the series, so a card's glyph, bar and swatch share one hue. Same in both themes.
     */
    val CardFaces = listOf(
        CardFace(Color(0xFF6A71F0), Color(0xFF262A92)),
        CardFace(Color(0xFF22B3A4), Color(0xFF0A524C)),
        CardFace(Color(0xFFE08A38), Color(0xFF73390C)),
        CardFace(Color(0xFFA567E6), Color(0xFF462284)),
        CardFace(Color(0xFF4991EC), Color(0xFF15397F)),
        CardFace(Color(0xFFE05C93), Color(0xFF6F1B3F)),
    )
}

/** A card face: [light] at the top-left corner, [deep] at the bottom-right. */
@Immutable
data class CardFace(val light: Color, val deep: Color)

internal val LightColorScheme: ColorScheme = lightColorScheme(
    primary = Palette.LAccent,
    onPrimary = Palette.LOnAccent,
    primaryContainer = Palette.LAccentContainer,
    onPrimaryContainer = Palette.LOnAccentContainer,
    inversePrimary = Palette.DAccent,
    secondary = Palette.LMuted,
    onSecondary = Color.White,
    secondaryContainer = Palette.LS2,
    onSecondaryContainer = Palette.LInk,
    tertiary = Palette.LPositive,
    onTertiary = Color.White,
    tertiaryContainer = Palette.LPositiveContainer,
    onTertiaryContainer = Palette.LOnPositiveContainer,
    background = Palette.LCanvas,
    onBackground = Palette.LInk,
    surface = Palette.LCanvas,
    onSurface = Palette.LInk,
    surfaceVariant = Palette.LS2,
    onSurfaceVariant = Palette.LMuted,
    surfaceTint = Color.Transparent,
    inverseSurface = Palette.DS3,
    inverseOnSurface = Palette.DInk,
    error = Palette.LError,
    onError = Color.White,
    errorContainer = Palette.LErrorContainer,
    onErrorContainer = Palette.LOnErrorContainer,
    outline = Palette.LOutline,
    outlineVariant = Palette.LHairline,
    scrim = Color(0xFF000000),
    surfaceBright = Palette.LS1,
    surfaceDim = Palette.LS3,
    surfaceContainerLowest = Palette.LS1,
    surfaceContainerLow = Palette.LS1,
    surfaceContainer = Palette.LS2,
    surfaceContainerHigh = Palette.LS3,
    surfaceContainerHighest = Palette.LS4,
)

internal val DarkColorScheme: ColorScheme = darkColorScheme(
    primary = Palette.DAccent,
    onPrimary = Palette.DOnAccent,
    primaryContainer = Palette.DAccentContainer,
    onPrimaryContainer = Palette.DOnAccentContainer,
    inversePrimary = Palette.LAccent,
    secondary = Palette.DMuted,
    onSecondary = Palette.DCanvas,
    secondaryContainer = Palette.DS3,
    onSecondaryContainer = Palette.DInk,
    tertiary = Palette.DPositive,
    onTertiary = Color(0xFF00391F),
    tertiaryContainer = Palette.DPositiveContainer,
    onTertiaryContainer = Palette.DOnPositiveContainer,
    background = Palette.DCanvas,
    onBackground = Palette.DInk,
    surface = Palette.DCanvas,
    onSurface = Palette.DInk,
    surfaceVariant = Palette.DS2,
    onSurfaceVariant = Palette.DMuted,
    surfaceTint = Color.Transparent,
    inverseSurface = Palette.DS4,
    inverseOnSurface = Palette.DInk,
    error = Palette.DError,
    onError = Color(0xFF4A0B07),
    errorContainer = Palette.DErrorContainer,
    onErrorContainer = Palette.DOnErrorContainer,
    outline = Palette.DOutline,
    outlineVariant = Palette.DHairline,
    scrim = Color(0xFF000000),
    surfaceBright = Palette.DS4,
    surfaceDim = Palette.DCanvas,
    surfaceContainerLowest = Palette.DCanvas,
    surfaceContainerLow = Palette.DS1,
    surfaceContainer = Palette.DS2,
    surfaceContainerHigh = Palette.DS3,
    surfaceContainerHighest = Palette.DS4,
)

/**
 * Colour roles Material 3 has no slot for. Read them through `CcTheme.colors`. The semantic roles are fixed even if
 * dynamic colour is ever switched on, because green must keep meaning "money in / goal met".
 */
@Immutable
data class CcColors(
    /** Surface 1: cards, grouped lists, sheets. Sits on `colorScheme.background` (the canvas). */
    val card: Color,
    /** 1dp separators inside a group (between rows), never around a card in dark. */
    val hairline: Color,
    /** Third level of text: timestamps, provenance lines. Only for text 12sp and up; never on surface 4 in light. */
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
    /** Card faces for `CardGlyph`, index-aligned with [series]. */
    val cardFaces: List<CardFace>,
    /**
     * The raised-surface edge (ui-design.md section 6): a 1dp stroke whose colour fades from [edgeTop] at the top to
     * [edgeBottom] at the bottom. In dark it is a faint light catch on the top edge; in light it is a plain hairline.
     */
    val edgeTop: Color,
    val edgeBottom: Color,
    /** Drawn over a surface while it is pressed (with the press scale). */
    val pressOverlay: Color,
    /** The primary button: inverted ink, so the one main action is the brightest thing on a dark screen. */
    val primaryAction: Color,
    val onPrimaryAction: Color,
    /** Alpha of the black scrim behind sheets. */
    val scrimAlpha: Float,
    val isDark: Boolean,
)

internal val LightCcColors = CcColors(
    card = Palette.LS1,
    hairline = Palette.LHairline,
    inkFaint = Palette.LFaint,
    positive = Palette.LPositive,
    positiveContainer = Palette.LPositiveContainer,
    onPositiveContainer = Palette.LOnPositiveContainer,
    warning = Palette.LWarning,
    warningContainer = Palette.LWarningContainer,
    onWarningContainer = Palette.LOnWarningContainer,
    // One level darker than the dark theme's: placeholders also sit straight on the light canvas, where surface 2 vanishes.
    skeleton = Palette.LS3,
    skeletonHighlight = Palette.LS2,
    track = Palette.LS2,
    series = Palette.LSeries,
    cardFaces = Palette.CardFaces,
    edgeTop = Palette.LHairline,
    edgeBottom = Palette.LHairline,
    pressOverlay = Color(0x0F0A0B0D),
    primaryAction = Palette.LInk,
    onPrimaryAction = Palette.LCanvas,
    scrimAlpha = 0.36f,
    isDark = false,
)

internal val DarkCcColors = CcColors(
    card = Palette.DS1,
    hairline = Palette.DHairline,
    inkFaint = Palette.DFaint,
    positive = Palette.DPositive,
    positiveContainer = Palette.DPositiveContainer,
    onPositiveContainer = Palette.DOnPositiveContainer,
    warning = Palette.DWarning,
    warningContainer = Palette.DWarningContainer,
    onWarningContainer = Palette.DOnWarningContainer,
    skeleton = Palette.DS2,
    skeletonHighlight = Color(0xFF24252B),
    track = Palette.DS3,
    series = Palette.DSeries,
    cardFaces = Palette.CardFaces,
    edgeTop = Color(0x17FFFFFF),
    edgeBottom = Color(0x05FFFFFF),
    pressOverlay = Color(0x0FFFFFFF),
    primaryAction = Palette.DInk,
    onPrimaryAction = Palette.DCanvas,
    scrimAlpha = 0.7f,
    isDark = true,
)

val LocalCcColors = staticCompositionLocalOf { DarkCcColors }
