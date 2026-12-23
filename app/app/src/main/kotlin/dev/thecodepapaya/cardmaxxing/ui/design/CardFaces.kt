package dev.thecodepapaya.cardmaxxing.ui.design

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentId
import dev.thecodepapaya.cardmaxxing.theme.CcTheme
import dev.thecodepapaya.cardmaxxing.theme.LocalReduceMotion
import dev.thecodepapaya.cardmaxxing.theme.Motion
import dev.thecodepapaya.cardmaxxing.theme.Sizes
import dev.thecodepapaya.cardmaxxing.theme.Spacing
import kotlinx.coroutines.delay

// =====================================================================================================================
// Card faces at any size (ui-design.md "Card face"). `CardGlyph` is the fixed 44dp face for dense rows; `CardFace`
// scales the same face (same seed, same jewel gradient, same edge catch) up for screens where a card should read as an
// object: Cards rows, the "new card found" hero, the mapping sheet.
// =====================================================================================================================

/** Width of the face in a [CardBalanceRow] (and any row that leads with a [CardFace]). */
val CardFaceRow: Dp = 56.dp

/** Divider inset in a group of rows led by a [CardFaceRow] face: dividers start under the text. */
val CardFaceRowInset: Dp = Spacing.lg + CardFaceRow + Spacing.md

/** ID-1 card proportions (85.6 x 54 mm). */
private const val CARD_RATIO = 1.586f

/**
 * A card face [width] wide in ID-1 proportions, coloured by the instrument id like [CardGlyph] (`cardFace(id)`), so a
 * card keeps one hue on every screen at every size. A faint contact-chip mark sits top-left from 56dp up; the digits
 * sit bottom-right, prefixed with `••••` from 88dp up. [blank] draws the uncoloured outline of a hidden card.
 *
 * [sheen] sweeps one soft band of light across the face once, shortly after it appears during an entrance burst (a
 * newly found card); draw phase only, never when motion is reduced. TalkBack hears "ending 4 4 0 1"; the digits keep
 * their size at large font scales because they are part of the picture.
 */
@Composable
fun CardFace(
    last4: String,
    id: InstrumentId,
    modifier: Modifier = Modifier,
    width: Dp = CardFaceRow,
    blank: Boolean = false,
    sheen: Boolean = false,
) {
    val height = width / CARD_RATIO
    val shape = RoundedCornerShape(width * 0.12f)
    val face = cardFace(id)
    val brush = remember(face) { Brush.linearGradient(listOf(face.light, face.deep), start = Offset.Zero, end = Offset.Infinite) }
    val surface = if (blank) {
        Modifier.background(MaterialTheme.colorScheme.surfaceContainer).border(Sizes.hairline, MaterialTheme.colorScheme.outline.copy(alpha = 0.45f), shape)
    } else {
        Modifier.background(brush).border(Sizes.hairline, FaceEdge, shape)
    }
    val large = width >= 88.dp
    val digits = when {
        last4.isEmpty() -> "••••"
        large -> "••••  $last4"
        else -> last4
    }
    val fontSize = when {
        width >= 88.dp -> 14.sp
        width >= 56.dp -> 12.sp
        else -> MaterialTheme.typography.labelSmall.fontSize
    }
    val density = LocalDensity.current
    Box(
        modifier
            .clearAndSetSemantics { if (last4.isNotEmpty()) contentDescription = "ending " + last4.toCharArray().joinToString(" ") }
            .size(width = width, height = height)
            .clip(shape)
            .then(surface)
            .then(if (sheen && !blank) Modifier.sheen() else Modifier),
    ) {
        if (width >= 56.dp) {
            // A contact-chip mark: a quiet white tile, so the face reads as a card and not a colour swatch.
            val chipW = width * 0.17f
            Box(
                Modifier
                    .align(Alignment.TopStart)
                    .offset(x = width * 0.11f, y = height * 0.2f)
                    .size(width = chipW, height = chipW * 0.76f)
                    .clip(RoundedCornerShape(chipW * 0.2f))
                    .background(if (blank) MaterialTheme.colorScheme.outline.copy(alpha = 0.25f) else Color.White.copy(alpha = 0.22f)),
            )
        }
        CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 1f)) {
            Text(
                digits,
                Modifier.align(Alignment.BottomEnd).padding(end = width * 0.09f, bottom = height * 0.12f),
                style = CcTheme.numbers.small.copy(fontSize = fontSize, lineHeight = fontSize, letterSpacing = if (large) 0.06.em else 0.02.em),
                color = if (blank) MaterialTheme.colorScheme.onSurfaceVariant else Color.White.copy(alpha = 0.92f),
                maxLines = 1,
                overflow = TextOverflow.Clip,
            )
        }
    }
}

/** The light catch along a card face's edge (as [CardGlyph]). */
private val FaceEdge = Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.28f), Color.White.copy(alpha = 0.04f)))

/**
 * One diagonal band of light that crosses the content once, 260ms after it first appears during an entrance burst
 * (or right away outside one). Draw phase only.
 */
@Composable
private fun Modifier.sheen(): Modifier {
    val reduce = LocalReduceMotion.current
    val entrance = LocalEntrance.current
    // Decided once, when the face first composes: scrolled back into view later, it does not shine again.
    val play = remember { !reduce && (entrance == null || entrance.isOpen()) }
    val p = remember { Animatable(if (play) 0f else 1f) }
    LaunchedEffect(play) {
        if (!play) return@LaunchedEffect
        delay(260)
        p.animateTo(1f, tween(900, easing = Motion.Standard))
    }
    return drawWithContent {
        drawContent()
        val v = p.value
        if (v <= 0f || v >= 1f) return@drawWithContent
        val band = size.width * 0.45f
        val x = -band + (size.width + band * 2) * v
        drawRect(
            Brush.linearGradient(
                0f to Color.Transparent,
                0.5f to Color.White.copy(alpha = 0.26f),
                1f to Color.Transparent,
                start = Offset(x - band, 0f),
                end = Offset(x, size.height),
            ),
        )
    }
}

/**
 * A card or account as an object in a list (ui-design.md "Card balance row"): a [CardFaceRow] face (or a bank tile in
 * [leading]), the name as the headline, and the balance as the secondary line: kind on the left, amount on the right
 * (it counts when it changes), provenance under them across the full width. An estimate draws `≈` and puts the
 * "Estimated" chip at the end of the provenance line, which never repeats the word. Never alert-coloured, never a
 * "corrected" marker (D46, D47). Without a balance, [detail] (issuer and network) is the second line. One target.
 */
@Composable
fun CardBalanceRow(
    name: String,
    leading: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    label: String? = null,
    amount: String? = null,
    provenance: String? = null,
    estimated: Boolean = false,
    detail: String? = null,
    trailing: (@Composable () -> Unit)? = null,
    onClick: (() -> Unit)? = null,
    onClickLabel: String? = null,
    contentPadding: PaddingValues = PaddingValues(horizontal = Spacing.lg, vertical = Spacing.md + Spacing.xxs),
) {
    Row(
        modifier
            .fillMaxWidth()
            .rowClick(onClick, onClickLabel)
            .semantics(mergeDescendants = true) {}
            .heightIn(min = Sizes.rowTwoLine)
            .padding(contentPadding),
        verticalAlignment = if (amount != null) Alignment.Top else Alignment.CenterVertically,
    ) {
        Box(Modifier.width(CardFaceRow).padding(top = if (amount != null) Spacing.xxs else 0.dp), contentAlignment = Alignment.Center) { leading() }
        Spacer(Modifier.width(Spacing.md))
        val text: @Composable () -> Unit = {
            Column(verticalArrangement = Arrangement.spacedBy(Spacing.xxs)) {
                Text(name, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (amount != null) {
                    EndOrBelow(endAlign = Alignment.End) {
                        Text(label.orEmpty(), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        AnimatedMoneyText(amount, style = CcTheme.numbers.row, estimated = estimated)
                    }
                    if (provenance != null || estimated) {
                        EndOrBelow(endAlign = Alignment.Start) {
                            Text(provenance.orEmpty(), style = MaterialTheme.typography.bodySmall, color = CcTheme.colors.inkFaint)
                            if (estimated) StatusChip("Estimated") else Spacer(Modifier)
                        }
                    }
                } else if (!detail.isNullOrBlank()) {
                    Text(detail, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        if (trailing == null) {
            Box(Modifier.weight(1f)) { text() }
        } else {
            // "Restore" beside the name while that costs the text no extra line; else under it, label lined up with
            // the name (the text button's 12dp inner padding is pulled back).
            ActionBesideOrBelow(text = text, action = trailing, modifier = Modifier.weight(1f), gap = Spacing.sm, belowStartOffset = Spacing.md)
        }
    }
}

/**
 * Two pieces on one line, the second at the end, when both fit at their natural width; otherwise the second drops
 * under the first ([endAlign]: at the end or the start of its own line), so nothing wraps into a narrow column beside
 * it at large font sizes. Exactly two children.
 */
@Composable
private fun EndOrBelow(endAlign: Alignment.Horizontal, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val gap = Spacing.md
    val rowGap = Spacing.xxs
    androidx.compose.ui.layout.Layout(content, modifier.fillMaxWidth()) { measurables, constraints ->
        val (first, second) = measurables
        val w = constraints.maxWidth
        val gapPx = gap.roundToPx()
        val secondP = second.measure(constraints.copy(minWidth = 0, minHeight = 0))
        val fits = first.maxIntrinsicWidth(constraints.maxHeight) + gapPx + secondP.width <= w
        if (fits) {
            val firstP = first.measure(constraints.copy(minWidth = 0, minHeight = 0, maxWidth = (w - gapPx - secondP.width).coerceAtLeast(0)))
            val h = maxOf(firstP.height, secondP.height)
            layout(w, h) {
                firstP.placeRelative(0, (h - firstP.height) / 2)
                secondP.placeRelative(w - secondP.width, (h - secondP.height) / 2)
            }
        } else {
            val firstP = first.measure(constraints.copy(minWidth = 0, minHeight = 0))
            val gapY = if (secondP.height > 0) rowGap.roundToPx() else 0
            layout(w, firstP.height + gapY + secondP.height) {
                firstP.placeRelative(0, 0)
                val x = if (endAlign == Alignment.End) w - secondP.width else 0
                secondP.placeRelative(x, firstP.height + gapY)
            }
        }
    }
}
