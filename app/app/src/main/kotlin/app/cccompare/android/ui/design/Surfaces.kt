package app.cccompare.android.ui.design

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.cccompare.android.theme.CcTheme
import app.cccompare.android.theme.Radii
import app.cccompare.android.theme.Sizes
import app.cccompare.android.theme.Spacing

/** Shape of every card and grouped list. */
val CardShape = RoundedCornerShape(Radii.lg)

/**
 * A raised content block (ui-design.md "Surfaces"): card colour, 20dp corners, 1dp hairline border, no shadow.
 * Callers add the gutter (`Modifier.gutter()`). With [onClick] the whole card is one touch target with a ripple.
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
    val clickModifier = if (onClick != null) Modifier.clip(CardShape).clickable(onClickLabel = onClickLabel, onClick = onClick) else Modifier
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = CardShape,
        color = CcTheme.colors.card,
        border = BorderStroke(Sizes.hairline, CcTheme.colors.hairline),
    ) {
        Column(Modifier.fillMaxWidth().then(clickModifier).padding(contentPadding), verticalArrangement = Arrangement.spacedBy(spacing), content = content)
    }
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
 * Section header (ui-design.md "Section header"): 16sp semibold title at the gutter, 24dp above, 8dp below, optional
 * trailing text action ("See all"). Marked as a heading for TalkBack navigation.
 */
@Composable
fun SectionTitle(
    title: String,
    modifier: Modifier = Modifier,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
) {
    Row(
        modifier.fillMaxWidth().heightIn(min = 40.dp).padding(start = Spacing.gutter, end = Spacing.gutter - Spacing.sm, top = Spacing.md),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            title,
            Modifier.weight(1f).semantics { heading() }.padding(end = Spacing.sm),
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onBackground,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        if (actionLabel != null && onAction != null) TextAction(actionLabel, onAction)
    }
}
