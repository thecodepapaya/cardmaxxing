package dev.thecodepapaya.cardmaxxing.ui.design

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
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
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.thecodepapaya.cardmaxxing.theme.CcTheme
import dev.thecodepapaya.cardmaxxing.theme.Motion
import dev.thecodepapaya.cardmaxxing.theme.Radii
import dev.thecodepapaya.cardmaxxing.theme.Sizes
import dev.thecodepapaya.cardmaxxing.theme.Spacing

/**
 * A sheet that picks one item from a list that may be long (a catalog of hundreds of cards). Like [SheetContent] —
 * title, supporting text, actions pinned at the bottom — but the body is a lazy list, so it never composes rows that
 * are off screen and never nests a scrolling container in a scrolling one. [header] sits above the list and does not
 * scroll (a [SearchField], a notice). Put [ChoiceRow]s and [pickerGroupLabel]s in [content] with stable keys.
 *
 * [holdHeight] keeps the sheet at its full height, the list taking the space left: set it while a search is active
 * so the sheet does not shrink and grow under the user's fingers as results narrow.
 */
@Composable
fun PickerSheetContent(
    title: String,
    modifier: Modifier = Modifier,
    supporting: String? = null,
    holdHeight: Boolean = false,
    header: (@Composable ColumnScope.() -> Unit)? = null,
    actions: (@Composable ColumnScope.() -> Unit)? = null,
    content: LazyListScope.() -> Unit,
) {
    Column(
        modifier
            .fillMaxWidth()
            .then(if (holdHeight) Modifier.fillMaxHeight() else Modifier)
            .animateContentSize(Motion.standard())
            .windowInsetsPadding(WindowInsets.navigationBars),
    ) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = Spacing.xl).padding(top = Spacing.xs, bottom = Spacing.md),
            verticalArrangement = Arrangement.spacedBy(Spacing.sm),
        ) {
            Column(Modifier.entrance(), verticalArrangement = Arrangement.spacedBy(Spacing.sm)) { SheetTitle(title, supporting) }
            if (header != null) {
                Spacer(Modifier.size(Spacing.xs))
                Column(Modifier.entrance(), verticalArrangement = Arrangement.spacedBy(Spacing.sm)) { header() }
            }
        }
        LazyColumn(
            Modifier.weight(1f, fill = holdHeight).fillMaxWidth().entrance().selectableGroup(),
            contentPadding = PaddingValues(horizontal = Spacing.lg, vertical = Spacing.xs),
            verticalArrangement = Arrangement.spacedBy(Spacing.xs),
            content = content,
        )
        if (actions != null) {
            Hairline()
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

/** Small muted label above a group of [ChoiceRow]s ("From Northwind", "Other credit cards"). A heading for TalkBack. */
fun LazyListScope.pickerGroupLabel(key: String, text: String) {
    item(key = "group-$key", contentType = "picker-group") {
        Text(
            text,
            Modifier.fillMaxWidth().animateItem().semantics { heading() }.padding(start = Spacing.sm, end = Spacing.sm, top = Spacing.md, bottom = Spacing.xs),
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
    val shape = RoundedCornerShape(Radii.md + 2.dp)
    val bg by animateColorAsState(if (selected) s.primaryContainer.copy(alpha = if (CcTheme.colors.isDark) 0.55f else 0.7f) else Color.Transparent, Motion.standard(Motion.SHORT), label = "choiceBg")
    val border by animateColorAsState(if (selected) s.primary.copy(alpha = 0.55f) else Color.Transparent, Motion.standard(Motion.SHORT), label = "choiceBorder")
    Row(
        modifier
            .fillMaxWidth()
            .clip(shape)
            .background(bg)
            .border(Sizes.hairline, border, shape)
            .selectable(selected = selected, role = Role.RadioButton) { if (!selected) haptics.tick(); onClick() }
            .heightIn(min = if (supporting == null) Sizes.rowMin else Sizes.rowTwoLine)
            .padding(horizontal = Spacing.md, vertical = Spacing.md),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioMark(selected)
        Spacer(Modifier.width(Spacing.md))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Spacing.xxs)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, color = s.onSurface, maxLines = 2, overflow = TextOverflow.Ellipsis)
            supporting?.let {
                Text(it, style = MaterialTheme.typography.bodyMedium, color = s.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/** 22dp radio mark: an outline ring, or a filled accent disc with a check when selected. Decorative for TalkBack. */
@Composable
private fun RadioMark(selected: Boolean) {
    val s = MaterialTheme.colorScheme
    val ring by animateColorAsState(if (selected) s.primary else s.outline, Motion.standard(Motion.SHORT), label = "radioRing")
    val fill by animateColorAsState(if (selected) s.primary else Color.Transparent, Motion.standard(Motion.SHORT), label = "radioFill")
    val stroke by animateDpAsState(if (selected) 0.dp else 1.5.dp, Motion.standard(Motion.SHORT), label = "radioStroke")
    Box(
        Modifier.size(Sizes.icon).clip(CircleShape).background(fill).border(stroke, ring, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        if (selected) Icon(CcIcons.Check, contentDescription = null, Modifier.size(14.dp), tint = s.onPrimary)
    }
}
