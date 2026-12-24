package dev.thecodepapaya.cardmaxxing.ui.design

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import dev.thecodepapaya.cardmaxxing.theme.CcTheme

/** Series slots: the six hues in [SERIES_HUES] times five groups. A slot is `hue + 6 * tone`. */
const val SERIES_HUES = 6
const val SERIES_TONES = 5
const val SERIES_SLOTS = SERIES_HUES * SERIES_TONES

/**
 * The colour of series slot [index] (0 until [SERIES_SLOTS], wrapping beyond): hue `index % 6`, group `index / 6`.
 * Group 0 is the six series colours; group 1 six in-between hues of the same weight (green, coral, yellow, cyan, magenta,
 * slate); groups 2 to 4 hand-set variants of the series hues. Past 30 slots the colours wrap (accepted: a catalog
 * that long is not expected).
 * All 30 differ, none is near pure ink or the canvas, and neighbouring slots differ in hue. A row keeps its slot, so its
 * colour does not move when the list reorders.
 */
@Composable
fun seriesColor(index: Int): Color {
    val series = CcTheme.colors.series
    val dark = CcTheme.colors.isDark
    val slot = Math.floorMod(index, SERIES_SLOTS)
    return remember(series, dark, slot) { seriesTone(series, slot % SERIES_HUES, slot / SERIES_HUES, dark) }
}

private fun hex(vararg v: Long) = v.map { Color(it) }

// Hand-set groups 1 to 3 (in-between hues; the series colours deepened or lifted; a softer second set), judged by eye on
// both canvases. The unit test holds every pair of slots at least 30 apart (RGB distance) and every slot away from pure
// ink and the canvas.
private val DarkGroups = listOf(
    hex(0xFFA7D66B, 0xFFF27F6B, 0xFFE5C84F, 0xFF4FC8E8, 0xFFE070D8, 0xFFA9B4C2),
    hex(0xFFB8C0FF, 0xFF7ED9CE, 0xFFF4BC8B, 0xFFDAB8F8, 0xFF8FC9E8, 0xFFF6AECB),
    hex(0xFF6B74D8, 0xFF2E9E92, 0xFFC8683A, 0xFF9467D0, 0xFF4F8FD0, 0xFFD0587F),
    hex(0xFF3FAA5A, 0xFFB04A3A, 0xFFB08A2A, 0xFF2A9AB8, 0xFFA844A0, 0xFF78869A),
)
private val LightGroups = listOf(
    hex(0xFF5E8F14, 0xFFD2482F, 0xFFA8860A, 0xFF0A8CAE, 0xFFB03DAA, 0xFF5E6B7C),
    hex(0xFF3A3FA0, 0xFF0A6359, 0xFF8A4509, 0xFF662E94, 0xFF1F5A8F, 0xFF8A2653),
    hex(0xFF9AA0F0, 0xFF4DB0A5, 0xFFD9894A, 0xFFA878D6, 0xFF6A9BE0, 0xFFD6709A),
    hex(0xFF7DBE5A, 0xFFE88A78, 0xFFD4B94A, 0xFF5FC0D8, 0xFFD88AD0, 0xFF9AA6B6),
)

internal fun seriesTone(series: List<Color>, hue: Int, tone: Int, dark: Boolean): Color =
    if (tone == 0) series[hue] else (if (dark) DarkGroups else LightGroups)[tone - 1][hue]
