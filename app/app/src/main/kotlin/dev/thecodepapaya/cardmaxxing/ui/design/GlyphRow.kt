package dev.thecodepapaya.cardmaxxing.ui.design

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentId
import dev.thecodepapaya.cardmaxxing.theme.CcTheme
import dev.thecodepapaya.cardmaxxing.theme.Spacing

/** One face in a [CardGlyphRow]: the digits and the id that colours it (as [CardGlyph] takes them). */
@Immutable
data class GlyphFace(val last4: String, val id: InstrumentId)

/**
 * A few [CardGlyph]s side by side, 4dp apart, as a compact "these cards" summary (ui-design.md "Card glyph row"):
 * Home's benefit headline shows which cards add to its count before the per-card rows are opened. At most [max]
 * faces; the rest become a faint `+2`. Faces never overlap, so every card's digits stay readable. One TalkBack stop
 * that reads [spoken] (defaults to "3 cards"; the rows it summarises carry the detail).
 */
@Composable
fun CardGlyphRow(
    faces: List<GlyphFace>,
    modifier: Modifier = Modifier,
    max: Int = 3,
    spoken: String = if (faces.size == 1) "1 card" else "${faces.size} cards",
) {
    val shown = faces.take(max)
    val rest = faces.size - shown.size
    Row(
        modifier.clearAndSetSemantics { contentDescription = spoken },
        horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        shown.forEach { CardGlyph(it.last4, it.id) }
        if (rest > 0) Text("+$rest", Modifier, style = CcTheme.numbers.small, color = CcTheme.colors.inkFaint)
    }
}
