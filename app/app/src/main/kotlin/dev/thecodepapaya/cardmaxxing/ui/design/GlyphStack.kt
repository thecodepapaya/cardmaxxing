package dev.thecodepapaya.cardmaxxing.ui.design

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.dp
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentId
import dev.thecodepapaya.cardmaxxing.theme.CcTheme
import dev.thecodepapaya.cardmaxxing.theme.Sizes
import dev.thecodepapaya.cardmaxxing.theme.Spacing

/** One face in a [CardGlyphStack]: the digits and the id that colours it (as [CardGlyph] takes them). */
@Immutable
data class GlyphFace(val last4: String, val id: InstrumentId)

/**
 * A few [CardGlyph]s fanned from the left, each overlapping the one before by a little over half its width, for a
 * compact "these cards" summary (ui-design.md "Card glyph stack"): Home's benefit headline shows which cards add to
 * the count before the per-card rows are opened. Each face sits in a ring of [ring] (the surface it is drawn on, by
 * default the card colour) so overlapping faces stay separate. At most [max] faces; the rest become a faint `+2`.
 * One TalkBack stop that reads [spoken] (defaults to "3 cards").
 */
@Composable
fun CardGlyphStack(
    faces: List<GlyphFace>,
    modifier: Modifier = Modifier,
    max: Int = 4,
    ring: Color = CcTheme.colors.card,
    spoken: String = if (faces.size == 1) "1 card" else "${faces.size} cards",
) {
    val shown = faces.take(max)
    val rest = faces.size - shown.size
    Row(modifier.clearAndSetSemantics { contentDescription = spoken }, verticalAlignment = Alignment.CenterVertically) {
        val ringed = Sizes.cardGlyph + StackRing * 2
        Box(Modifier.width(ringed + StackStep * (shown.size - 1).coerceAtLeast(0))) {
            shown.forEachIndexed { i, f ->
                Box(
                    Modifier
                        .offset(x = StackStep * i)
                        .background(ring, RoundedCornerShape(GlyphCorner + StackRing))
                        .padding(StackRing),
                ) { CardGlyph(f.last4, f.id) }
            }
        }
        if (rest > 0) {
            Spacer(Modifier.width(Spacing.sm))
            Text("+$rest", style = CcTheme.numbers.small, color = CcTheme.colors.inkFaint)
        }
    }
}

/** How far each face in a [CardGlyphStack] sits right of the one before. */
private val StackStep = 22.dp

/** The cut-out ring around each stacked face. */
private val StackRing = 2.dp

/** [CardGlyph]'s corner radius. */
private val GlyphCorner = 7.dp
