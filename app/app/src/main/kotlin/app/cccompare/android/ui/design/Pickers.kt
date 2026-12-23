package app.cccompare.android.ui.design

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.cccompare.android.theme.CcTheme
import app.cccompare.android.theme.Motion
import app.cccompare.android.theme.Sizes
import app.cccompare.android.theme.Spacing

private val Pill = RoundedCornerShape(percent = 50)

/**
 * A filter that opens a choice sheet (ui-design.md "Chip", picker variant): a 36dp pill in a 48dp target showing the
 * current choice and a down chevron. [active] (a non-default choice, such as one card instead of all) draws it solid
 * ink like a selected [SelectChip]; otherwise it is outlined. Long labels ellipsize at [maxLabelWidth].
 * [description] is what TalkBack reads before the value ("Card filter").
 */
@Composable
fun PickerChip(
    label: String,
    description: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    active: Boolean = false,
    maxLabelWidth: androidx.compose.ui.unit.Dp = 168.dp,
) {
    val s = MaterialTheme.colorScheme
    val bg by animateColorAsState(if (active) s.onSurface else CcTheme.colors.card, Motion.standard(Motion.SHORT), label = "pickerBg")
    val fg by animateColorAsState(if (active) s.surface else s.onSurface, Motion.standard(Motion.SHORT), label = "pickerFg")
    val border by animateColorAsState(if (active) s.onSurface else s.outline.copy(alpha = 0.45f), Motion.standard(Motion.SHORT), label = "pickerBorder")
    Box(
        modifier
            .heightIn(min = Sizes.touch)
            .clickable(onClickLabel = "Change", role = Role.DropdownList, indication = null, interactionSource = null, onClick = onClick)
            .semantics { stateDescription = "$description: $label" },
        contentAlignment = Alignment.Center,
    ) {
        Row(
            Modifier.height(36.dp).clip(Pill).background(bg).border(Sizes.hairline, border, Pill).padding(start = 14.dp, end = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                label,
                Modifier.widthIn(max = maxLabelWidth),
                style = MaterialTheme.typography.labelLarge,
                color = fg,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.width(Spacing.xs))
            Icon(CcIcons.ChevronDown, contentDescription = null, Modifier.size(16.dp), tint = fg.copy(alpha = 0.8f))
        }
    }
}

/**
 * One option in a choice sheet: optional leading tile, label, optional supporting line, and a check when [selected].
 * The whole row is one radio-button target; TalkBack hears "selected" or "not selected".
 */
@Composable
fun ChoiceRow(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    supporting: String? = null,
    leading: (@Composable () -> Unit)? = null,
) {
    Row(
        modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .selectable(selected = selected, onClick = onClick, role = Role.RadioButton)
            .heightIn(min = Sizes.rowMin)
            .padding(horizontal = Spacing.md, vertical = Spacing.sm),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (leading != null) {
            leading()
            Spacer(Modifier.width(Spacing.md))
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                label,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            supporting?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = CcTheme.colors.inkFaint, maxLines = 1, overflow = TextOverflow.Ellipsis) }
        }
        Spacer(Modifier.width(Spacing.md))
        Box(Modifier.size(24.dp), contentAlignment = Alignment.Center) {
            if (selected) Icon(CcIcons.Check, contentDescription = null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.primary)
        }
    }
}
