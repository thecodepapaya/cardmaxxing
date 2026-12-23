package dev.thecodepapaya.cardmaxxing.ui.design

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.foundation.border
import androidx.compose.runtime.remember
import dev.thecodepapaya.cardmaxxing.theme.Overline
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.thecodepapaya.cardmaxxing.theme.CcTheme
import dev.thecodepapaya.cardmaxxing.theme.Radii
import dev.thecodepapaya.cardmaxxing.theme.Sizes
import dev.thecodepapaya.cardmaxxing.theme.Spacing

/** Shape of every card and grouped list. */
val CardShape = RoundedCornerShape(Radii.lg)

/**
 * The look of every raised surface (ui-design.md section 6): surface-1 fill, and a 1dp edge that catches light at the
 * top and fades out towards the bottom in dark (a plain hairline in light). No shadow. With [onClick] the whole
 * surface is one target and gets the press feedback: it is clipped first, then made clickable, then filled, so the
 * fill sinks with the content.
 */
@Composable
fun Modifier.raisedSurface(
    shape: Shape = CardShape,
    color: Color = CcTheme.colors.card,
    onClick: (() -> Unit)? = null,
    onClickLabel: String? = null,
    role: Role? = null,
): Modifier {
    val c = CcTheme.colors
    val edge = remember(c.edgeTop, c.edgeBottom) { Brush.verticalGradient(listOf(c.edgeTop, c.edgeBottom)) }
    val haptics = rememberHaptics()
    return this
        .clip(shape)
        .then(if (onClick != null) Modifier.clickable(onClickLabel = onClickLabel, role = role) { haptics.tap(); onClick() } else Modifier)
        .background(color, shape)
        .border(Sizes.hairline, edge, shape)
}

/**
 * A raised content block (ui-design.md "Card"): surface 1, 24dp corners, the light-catching edge, no shadow. Callers
 * add the gutter (`Modifier.gutter()`). With [onClick] the whole card is one touch target that sinks when pressed.
 */
@Composable
fun CcCard(
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    onClickLabel: String? = null,
    contentPadding: PaddingValues = PaddingValues(Spacing.lg),
    spacing: Dp = Spacing.md,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        modifier.fillMaxWidth().raisedSurface(onClick = onClick, onClickLabel = onClickLabel).padding(contentPadding),
        verticalArrangement = Arrangement.spacedBy(spacing),
        content = content,
    )
}

/**
 * Rows grouped in one card, separated by inset hairlines (ui-design.md "List row"). Rows inside must not add their own
 * horizontal margin. Use for any list of 2 to ~8 short rows; longer lists put rows straight into the LazyColumn.
 */
@Composable
fun <T> CardGroup(
    items: List<T>,
    modifier: Modifier = Modifier,
    dividerInset: Dp = Spacing.lg,
    row: @Composable (T) -> Unit,
) {
    CcCard(modifier, contentPadding = PaddingValues(vertical = Spacing.xs), spacing = 0.dp) {
        items.forEachIndexed { i, item ->
            if (i > 0) Hairline(Modifier.padding(start = dividerInset, end = Spacing.lg))
            row(item)
        }
    }
}

/** 1dp separator in the hairline colour. */
/** Divider inset in a [CardGroup] whose rows lead with a 40dp tile: dividers start under the text. */
val TileRowInset = Spacing.lg + Sizes.leading + Spacing.md

/** Divider inset in a [CardGroup] whose rows lead with a `CardGlyph`. */
val GlyphRowInset = Spacing.lg + Sizes.cardGlyph + Spacing.md

@Composable
fun Hairline(modifier: Modifier = Modifier) {
    Box(modifier.fillMaxWidth().height(Sizes.hairline).background(CcTheme.colors.hairline))
}

/**
 * Section header (ui-design.md "Section header"): a small overline in tracked capitals, muted, 28dp above and 10dp
 * below, with an optional trailing text action ("See all"). The capitals are drawn only: semantics keep the sentence-
 * case title, so TalkBack reads "Upcoming dues" (as a heading) and tests find it by its text.
 */
@Composable
fun SectionTitle(
    title: String,
    modifier: Modifier = Modifier,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
) {
    Row(
        modifier.fillMaxWidth().heightIn(min = 40.dp).padding(start = Spacing.gutter, end = Spacing.gutter - Spacing.sm, top = Spacing.xl - Spacing.xs),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // The brand's slanted tick leads every section (the signature, D84); decorative.
        SlantTick(height = Sizes.tick - Spacing.xxs)
        Spacer(Modifier.width(Spacing.sm))
        Text(
            title.uppercase(),
            Modifier.weight(1f).clearAndSetSemantics { heading(); text = AnnotatedString(title) }.padding(end = Spacing.sm),
            style = Overline,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        if (actionLabel != null && onAction != null) TextAction(actionLabel, onAction)
    }
}
