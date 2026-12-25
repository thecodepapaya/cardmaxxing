package dev.thecodepapaya.cardmaxxing.ui.design

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListLayoutInfo
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.thecodepapaya.cardmaxxing.theme.CcTheme
import dev.thecodepapaya.cardmaxxing.theme.LocalReduceMotion
import dev.thecodepapaya.cardmaxxing.theme.Motion
import dev.thecodepapaya.cardmaxxing.theme.Radii
import dev.thecodepapaya.cardmaxxing.theme.Sizes
import dev.thecodepapaya.cardmaxxing.theme.Spacing
import dev.thecodepapaya.cardmaxxing.theme.ccPressIndication

/**
 * A sheet that picks one item from a list that may be long (a catalog of hundreds of cards). Like [SheetContent] —
 * title, supporting text, actions pinned at the bottom — but the body is a lazy list, so it never composes rows that
 * are off screen and never nests a scrolling container in a scrolling one. [header] sits above the list and does not
 * scroll (a [SearchField], a notice). [about] is what is being asked about (a card's face and name), above [header]; with
 * large text or a short window it scrolls with the list instead, and steps aside during a search ([holdHeight]), so the
 * list always has room for its rows. [footer] sits under the list and does not scroll either: the way on from
 * this list to another ("Show all banks"), in view however long the list is, set off by a hairline. A row cut off at the bottom fades out. Put [ChoiceRow]s and [pickerGroupLabel]s in [content] with stable keys.
 *
 * [listState] lets the caller keep or reset the scroll position. [holdHeight] keeps the sheet at its full height, the list taking the space left: set it while a search is active
 * so the sheet does not shrink and grow under the user's fingers as results narrow.
 */
@Composable
fun PickerSheetContent(
    title: String,
    modifier: Modifier = Modifier,
    supporting: String? = null,
    holdHeight: Boolean = false,
    about: (@Composable () -> Unit)? = null,
    header: (@Composable ColumnScope.() -> Unit)? = null,
    footer: (@Composable ColumnScope.() -> Unit)? = null,
    actions: (@Composable ColumnScope.() -> Unit)? = null,
    listState: LazyListState = rememberLazyListState(),
    content: LazyListScope.() -> Unit,
) {
    val tight = isTight()
    val pinnedAbout = about.takeUnless { tight }
    // No animateContentSize here: with a search field in the header it swallowed the sheet's first draw.
    Column(
        modifier
            .fillMaxWidth()
            .then(if (holdHeight) Modifier.fillMaxHeight() else Modifier),
    ) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = Spacing.xl).padding(top = Spacing.xs, bottom = Spacing.md),
            verticalArrangement = Arrangement.spacedBy(Spacing.sm),
        ) {
            Column(Modifier.entrance(), verticalArrangement = Arrangement.spacedBy(Spacing.sm)) { SheetTitle(title, supporting) }
            if (pinnedAbout != null || header != null) {
                Spacer(Modifier.size(Spacing.xs))
                Column(Modifier.entrance(), verticalArrangement = Arrangement.spacedBy(Spacing.lg)) {
                    pinnedAbout?.invoke()
                    header?.invoke(this)
                }
            }
        }
        LazyColumn(
            state = listState,
            modifier = Modifier.weight(1f, fill = holdHeight).fillMaxWidth().entrance().fadeBottom(listState).selectableGroup(),
            contentPadding = PaddingValues(start = Spacing.lg, top = Spacing.xs, end = Spacing.lg, bottom = if (footer != null) Spacing.sm else Spacing.xs),
            verticalArrangement = Arrangement.spacedBy(Spacing.xs),
        ) {
            if (about != null && tight && !holdHeight) {
                item(key = "about", contentType = "about") { Box(reflowItem().fillMaxWidth().padding(start = Spacing.sm, end = Spacing.sm, bottom = Spacing.sm)) { about() } }
            }
            content()
        }
        if (footer != null) {
            Column(Modifier.fillMaxWidth().padding(horizontal = Spacing.lg)) {
                Hairline(Modifier.padding(horizontal = Spacing.sm))
                footer()
            }
        }
        if (actions != null) {
            Column(
                Modifier.fillMaxWidth().padding(horizontal = Spacing.xl, vertical = Spacing.md),
                verticalArrangement = Arrangement.spacedBy(Spacing.xs),
                horizontalAlignment = Alignment.CenterHorizontally,
                content = actions,
            )
        } else {
            Spacer(Modifier.size(Spacing.xl))
        }
    }
}

/** Large text or a short window (a phone on its side): fixed parts of a sheet would leave its list no room. */
@Composable
internal fun isTight(): Boolean {
    val density = LocalDensity.current
    val height = with(density) { LocalWindowInfo.current.containerSize.height.toDp() }
    return density.fontScale >= TIGHT_FONT_SCALE || height < TIGHT_HEIGHT
}

private const val TIGHT_FONT_SCALE = 1.5f
private val TIGHT_HEIGHT = 560.dp

/**
 * Fades the last [FADE] of a list into whatever is behind it while there is more to scroll to, so a row cut by the
 * footer or the edge of the sheet reads as "more below" and not as a mistake. The fade shrinks away over the last bit
 * of scrolling. Draw phase only.
 */
private fun Modifier.fadeBottom(list: LazyListState): Modifier =
    graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }.drawWithContent {
        drawContent()
        val fade = minOf(FADE.toPx(), hiddenBelow(list.layoutInfo))
        if (fade > 0f) {
            drawRect(
                Brush.verticalGradient(listOf(Color.Black, Color.Transparent), startY = size.height - fade, endY = size.height),
                topLeft = Offset(0f, size.height - fade),
                size = Size(size.width, fade),
                blendMode = BlendMode.DstIn,
            )
        }
    }

/** How much of the list is still below its bottom edge, as far as the rows on screen can tell. */
private fun hiddenBelow(info: LazyListLayoutInfo): Float {
    val last = info.visibleItemsInfo.lastOrNull() ?: return 0f
    if (last.index < info.totalItemsCount - 1) return Float.MAX_VALUE
    return (last.offset + last.size + info.afterContentPadding - info.viewportEndOffset).toFloat().coerceAtLeast(0f)
}

private val FADE = 32.dp

/** Small muted label above a group of [ChoiceRow]s ("From Northwind", "Other credit cards"). A heading for TalkBack. */
fun LazyListScope.pickerGroupLabel(key: String, text: String) {
    item(key = "group-$key", contentType = "picker-group") {
        Text(
            text,
            reflowItem().fillMaxWidth().semantics { heading() }.padding(start = Spacing.sm, end = Spacing.sm, top = Spacing.md, bottom = Spacing.xs),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/**
 * One choice of a single-choice list: a radio mark, a title and one supporting line. Selected rows get a tinted,
 * outlined container so the choice is visible at a glance, not only by the small mark. The whole row is one target
 * with the radio-button role.
 */
@Composable
fun ChoiceRow(
    title: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    supporting: String? = null,
) {
    val s = MaterialTheme.colorScheme
    val haptics = rememberHaptics()
    val shape = RoundedCornerShape(Radii.md)
    val spec: AnimationSpec<Color> = if (LocalReduceMotion.current) snap() else Motion.standard(Motion.SHORT)
    val bg by animateColorAsState(if (selected) s.primaryContainer.copy(alpha = if (CcTheme.colors.isDark) 0.55f else 0.7f) else Color.Transparent, spec, label = "choiceBg")
    val border by animateColorAsState(if (selected) s.primary.copy(alpha = 0.55f) else Color.Transparent, spec, label = "choiceBorder")
    Row(
        modifier
            .fillMaxWidth()
            // Clickable before the fill, so the tinted box sinks together with its text.
            .clip(shape)
            .selectable(selected = selected, interactionSource = null, indication = ccPressIndication(shape), role = Role.RadioButton) { if (!selected) haptics.tick(); onClick() }
            .background(bg)
            .border(Sizes.hairline, border, shape)
            .heightIn(min = if (supporting == null) Sizes.rowMin else Sizes.rowTwoLine)
            .padding(horizontal = Spacing.md, vertical = Spacing.md),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioMark(selected)
        Spacer(Modifier.width(Spacing.md))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Spacing.xxs)) {
            // Three lines: long card names often differ only at their end.
            Text(title, style = MaterialTheme.typography.bodyLarge, color = s.onSurface, maxLines = 3, overflow = TextOverflow.Ellipsis)
            supporting?.let {
                Text(it, style = MaterialTheme.typography.bodyMedium, color = s.onSurfaceVariant, maxLines = 3, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/** 22dp radio mark: an outline ring, or a filled accent disc with a check when selected. Decorative for TalkBack. */
@Composable
private fun RadioMark(selected: Boolean) {
    val s = MaterialTheme.colorScheme
    val reduce = LocalReduceMotion.current
    val ring by animateColorAsState(if (selected) s.primary else s.outline, if (reduce) snap() else Motion.standard(Motion.SHORT), label = "radioRing")
    val fill by animateColorAsState(if (selected) s.primary else Color.Transparent, if (reduce) snap() else Motion.standard(Motion.SHORT), label = "radioFill")
    val stroke by animateDpAsState(if (selected) 0.dp else 1.5.dp, if (reduce) snap() else Motion.standard(Motion.SHORT), label = "radioStroke")
    Box(
        Modifier.size(Sizes.icon).clip(CircleShape).background(fill).border(stroke, ring, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        if (selected) Icon(CcIcons.Check, contentDescription = null, Modifier.size(14.dp), tint = s.onPrimary)
    }
}
