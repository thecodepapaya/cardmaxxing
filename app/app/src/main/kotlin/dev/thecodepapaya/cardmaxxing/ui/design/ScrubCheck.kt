package dev.thecodepapaya.cardmaxxing.ui.design

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withStyle
import dev.thecodepapaya.cardmaxxing.theme.Radii
import dev.thecodepapaya.cardmaxxing.theme.Spacing

private val PlaceholderPattern = Regex("""\{[A-Z0-9_]+(?::[^}]*)?\}""")

/**
 * [ScrubbedText] that also flags what should not be there (ui-design.md "Bottom sheet", D42): placeholders such as
 * `{AMT}` in the accent container as usual, and every match of [flagged] (for example a run of four or more digits
 * that survived scrubbing) in the error container, underlined, so the user sees exactly why sending is blocked.
 * Use it wherever the scrub preview can be refused; with nothing flagged it looks the same as [ScrubbedText].
 */
@Composable
fun CheckedScrubbedText(text: String, flagged: Regex, modifier: Modifier = Modifier) {
    val s = MaterialTheme.colorScheme
    val accentBg = s.primaryContainer
    val accentFg = s.onPrimaryContainer
    val errorBg = s.errorContainer
    val errorFg = s.onErrorContainer
    val annotated = remember(text, flagged, accentBg, accentFg, errorBg, errorFg) {
        val marks = (PlaceholderPattern.findAll(text).map { it.range to false } + flagged.findAll(text).map { it.range to true })
            .sortedBy { it.first.first }
        buildAnnotatedString {
            var i = 0
            marks.forEach { (range, bad) ->
                if (range.first < i) return@forEach // overlapping match: the earlier one wins
                append(text.substring(i, range.first))
                val style = if (bad) {
                    SpanStyle(background = errorBg, color = errorFg, fontWeight = FontWeight.Medium, textDecoration = TextDecoration.Underline)
                } else {
                    SpanStyle(background = accentBg, color = accentFg, fontWeight = FontWeight.Medium)
                }
                withStyle(style) { append(text.substring(range)) }
                i = range.last + 1
            }
            append(text.substring(i))
        }
    }
    SelectionContainer(modifier.fillMaxWidth().clip(RoundedCornerShape(Radii.md)).background(s.surfaceContainer)) {
        Text(
            annotated,
            Modifier.padding(Spacing.lg),
            style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace, lineHeight = MaterialTheme.typography.bodyMedium.lineHeight * 1.1f),
            color = s.onSurface,
        )
    }
}
