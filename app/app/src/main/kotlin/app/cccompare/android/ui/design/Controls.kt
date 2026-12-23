package app.cccompare.android.ui.design

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.cccompare.android.theme.CcTheme
import app.cccompare.android.theme.Motion
import app.cccompare.android.theme.Sizes
import app.cccompare.android.theme.Spacing

private val PillShape = RoundedCornerShape(percent = 50)
private val ButtonPadding = PaddingValues(horizontal = 20.dp)

/** The one main action of a screen or sheet (ui-design.md "Buttons"). Filled accent pill, 48dp tall. */
@Composable
fun PrimaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    loading: Boolean = false,
    icon: ImageVector? = null,
) {
    Button(
        onClick = onClick,
        modifier = modifier.heightIn(min = Sizes.touch),
        enabled = enabled && !loading,
        shape = PillShape,
        contentPadding = ButtonPadding,
        colors = ButtonDefaults.buttonColors(
            containerColor = MaterialTheme.colorScheme.primary,
            contentColor = MaterialTheme.colorScheme.onPrimary,
        ),
    ) { ButtonContent(text, icon, loading) }
}

/** A secondary action next to a primary one, or the main action where a filled button would shout. Outlined pill. */
@Composable
fun SecondaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    loading: Boolean = false,
    icon: ImageVector? = null,
) {
    OutlinedButton(
        onClick = onClick,
        modifier = modifier.heightIn(min = Sizes.touch),
        enabled = enabled && !loading,
        shape = PillShape,
        contentPadding = ButtonPadding,
        border = BorderStroke(Sizes.hairline, MaterialTheme.colorScheme.outline.copy(alpha = if (enabled) 0.6f else 0.3f)),
        colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.onSurface),
    ) { ButtonContent(text, icon, loading) }
}

/** Low-emphasis action: "Dismiss", "See all", "Use estimate". Accent text, 48dp touch target. */
@Composable
fun TextAction(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, tone: Tone = Tone.Accent) {
    TextButton(
        onClick = onClick,
        modifier = modifier.heightIn(min = Sizes.touch),
        enabled = enabled,
        shape = PillShape,
        contentPadding = PaddingValues(horizontal = Spacing.md),
        colors = ButtonDefaults.textButtonColors(contentColor = tone.colors().content),
    ) { Text(text, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis) }
}

@Composable
private fun RowScope.ButtonContent(text: String, icon: ImageVector?, loading: Boolean) {
    if (loading) {
        Spinner(Modifier.size(18.dp), color = androidx.compose.material3.LocalContentColor.current)
        Spacer(Modifier.width(Spacing.sm))
    } else if (icon != null) {
        Icon(icon, contentDescription = null, Modifier.size(18.dp))
        Spacer(Modifier.width(Spacing.sm))
    }
    Text(text, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
}

/** Icon-only action (top bar, row trailing). Always 48dp with a content description. */
@Composable
fun IconAction(icon: ImageVector, contentDescription: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    IconButton(onClick = onClick, modifier = modifier.size(Sizes.touch), enabled = enabled) {
        Icon(icon, contentDescription = contentDescription, Modifier.size(Sizes.icon))
    }
}

/**
 * Non-interactive status label (ui-design.md "Chip"): "Available", "Estimated", "Met". 24dp pill tinted by [tone].
 * Never use it as a button.
 */
@Composable
fun StatusChip(label: String, modifier: Modifier = Modifier, tone: Tone = Tone.Neutral, icon: ImageVector? = null) {
    val c = tone.colors()
    Row(
        modifier.clip(PillShape).background(c.container).heightIn(min = 24.dp).padding(horizontal = 10.dp, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            Icon(icon, contentDescription = null, Modifier.size(14.dp), tint = c.onContainer)
            Spacer(Modifier.width(Spacing.xs))
        }
        Text(label, style = MaterialTheme.typography.labelMedium, color = c.onContainer, maxLines = 1)
    }
}

/**
 * A filter or single choice (ui-design.md "Chip"). 36dp pill inside a 48dp touch target; selected is solid ink with a
 * check, unselected is outlined. Use inside [ChipRow].
 */
@Composable
fun SelectChip(label: String, selected: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val s = MaterialTheme.colorScheme
    val bg by animateColorAsState(if (selected) s.onSurface else CcTheme.colors.card, Motion.standard(Motion.SHORT), label = "chipBg")
    val fg by animateColorAsState(if (selected) s.surface else s.onSurface, Motion.standard(Motion.SHORT), label = "chipFg")
    val border by animateColorAsState(if (selected) s.onSurface else s.outline.copy(alpha = 0.45f), Motion.standard(Motion.SHORT), label = "chipBorder")
    Box(
        modifier
            .heightIn(min = Sizes.touch)
            .selectable(selected = selected, onClick = onClick, role = Role.Tab, indication = null, interactionSource = null),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            Modifier.height(36.dp).clip(PillShape).background(bg).border(Sizes.hairline, border, PillShape).padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (selected) {
                Icon(CcIcons.Check, contentDescription = null, Modifier.size(14.dp), tint = fg)
                Spacer(Modifier.width(6.dp))
            }
            Text(label, style = MaterialTheme.typography.labelLarge, color = fg, maxLines = 1)
        }
    }
}

/** Horizontally scrolling row of [SelectChip]s, aligned to the gutter. */
@Composable
fun ChipRow(modifier: Modifier = Modifier, content: @Composable RowScope.() -> Unit) {
    Row(
        modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = Spacing.gutter),
        horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
        verticalAlignment = Alignment.CenterVertically,
        content = content,
    )
}

/** Search input (ui-design.md "Inputs"): 48dp pill on the container colour with a leading search glyph and clear. */
@Composable
fun SearchField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
) {
    val s = MaterialTheme.colorScheme
    Row(
        modifier.fillMaxWidth().heightIn(min = Sizes.touch).clip(PillShape).background(s.surfaceContainer).padding(start = Spacing.lg, end = Spacing.xs),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(CcIcons.Search, contentDescription = null, Modifier.size(20.dp), tint = s.onSurfaceVariant)
        Spacer(Modifier.width(Spacing.md))
        Box(Modifier.weight(1f).padding(vertical = Spacing.md)) {
            if (value.isEmpty()) {
                Text(placeholder, style = MaterialTheme.typography.bodyLarge, color = s.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                singleLine = true,
                textStyle = MaterialTheme.typography.bodyLarge.copy(color = s.onSurface),
                cursorBrush = SolidColor(s.primary),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions.Default,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        if (value.isNotEmpty()) IconAction(CcIcons.Close, "Clear search", onClick = { onValueChange("") })
    }
}

/**
 * A setting that is on or off (ui-design.md "List row"). The whole row toggles; the switch is decorative for
 * TalkBack so the row reads as one control.
 */
@Composable
fun SwitchRow(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    supporting: String? = null,
) {
    Row(
        modifier
            .fillMaxWidth()
            .heightIn(min = if (supporting == null) Sizes.rowMin else Sizes.rowTwoLine)
            .toggleable(value = checked, onValueChange = onCheckedChange, role = Role.Switch)
            .padding(horizontal = Spacing.lg, vertical = Spacing.md),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(end = Spacing.lg), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface)
            supporting?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
        Switch(
            checked = checked,
            onCheckedChange = null,
            colors = SwitchDefaults.colors(
                checkedTrackColor = MaterialTheme.colorScheme.primary,
                uncheckedTrackColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                uncheckedBorderColor = MaterialTheme.colorScheme.outline.copy(alpha = 0.5f),
                uncheckedThumbColor = MaterialTheme.colorScheme.outline,
            ),
        )
    }
}

/** Rounded-square tile holding a glyph, the leading element of rows and empty states. */
@Composable
fun IconTile(icon: ImageVector, modifier: Modifier = Modifier, tone: Tone = Tone.Neutral, size: androidx.compose.ui.unit.Dp = Sizes.leading) {
    val c = tone.colors()
    Box(
        modifier.size(size).clip(RoundedCornerShape(size * 0.3f)).background(c.container),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = null, Modifier.size(size * 0.5f), tint = if (tone == Tone.Neutral) MaterialTheme.colorScheme.onSurface else c.content)
    }
}

/** Makes a row one touch target when [onClick] is set; [label] is what TalkBack announces as the action. */
internal fun Modifier.rowClick(onClick: (() -> Unit)?, label: String?): Modifier =
    if (onClick == null) this else clickable(onClickLabel = label, onClick = onClick)

/**
 * Small working indicator, only inside a button that is busy or a running step; never centred on a screen (use a
 * skeleton). Static when motion is reduced, so previews and screenshots settle.
 */
@Composable
fun Spinner(modifier: Modifier = Modifier, color: androidx.compose.ui.graphics.Color = MaterialTheme.colorScheme.primary) {
    if (app.cccompare.android.theme.LocalReduceMotion.current) {
        CircularProgressIndicator(progress = { 0.3f }, modifier = modifier, strokeWidth = 2.dp, color = color, trackColor = CcTheme.colors.track)
    } else {
        CircularProgressIndicator(modifier, strokeWidth = 2.dp, color = color, trackColor = CcTheme.colors.track)
    }
}
