package app.cccompare.android.ui.design

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ScrollState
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
import androidx.compose.foundation.layout.widthIn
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
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.cccompare.android.theme.CcTheme
import app.cccompare.android.theme.Motion
import app.cccompare.android.theme.Sizes
import app.cccompare.android.theme.Spacing

private val PillShape = RoundedCornerShape(percent = 50)
private val ButtonPadding = PaddingValues(horizontal = 24.dp)

/**
 * The one main action of a screen or sheet (ui-design.md "Buttons"): an inverted-ink pill (white on the dark canvas,
 * black on light), 52dp tall, the brightest thing on the screen. Sinks when pressed, with a light haptic tap. While
 * [loading] a spinner replaces the icon and the label stays, so the button never changes width.
 */
@Composable
fun PrimaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    loading: Boolean = false,
    icon: ImageVector? = null,
) {
    val c = CcTheme.colors
    PillButton(text, onClick, modifier, enabled, loading, icon, container = c.primaryAction, content = c.onPrimaryAction, border = null, height = Sizes.primaryButton)
}

/** A secondary action next to a primary one, or the main action where a filled button would shout: surface-3 pill. */
@Composable
fun SecondaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    loading: Boolean = false,
    icon: ImageVector? = null,
) {
    val s = MaterialTheme.colorScheme
    val dark = CcTheme.colors.isDark
    PillButton(
        text, onClick, modifier, enabled, loading, icon,
        container = if (dark) s.surfaceContainerHigh else s.surfaceContainerLowest,
        content = s.onSurface,
        border = if (dark) null else s.outline.copy(alpha = 0.35f),
        height = Sizes.touch,
    )
}

@Composable
private fun PillButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier,
    enabled: Boolean,
    loading: Boolean,
    icon: ImageVector?,
    container: Color,
    content: Color,
    border: Color?,
    height: Dp,
) {
    val haptics = rememberHaptics()
    val active = enabled && !loading
    val alpha = if (enabled) 1f else 0.38f
    Row(
        modifier
            .heightIn(min = height)
            .clip(PillShape)
            .clickable(enabled = active, role = Role.Button) { haptics.tap(); onClick() }
            .background(container.copy(alpha = container.alpha * alpha))
            .then(if (border != null) Modifier.border(Sizes.hairline, border, PillShape) else Modifier)
            .padding(ButtonPadding),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CompositionLocalProvider(androidx.compose.material3.LocalContentColor provides content.copy(alpha = alpha)) {
            ButtonContent(text, icon, loading)
        }
    }
}

/** Low-emphasis action: "Dismiss", "See all", "Use estimate". Accent text, 48dp touch target. */
@Composable
fun TextAction(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, tone: Tone = Tone.Accent) {
    val color = tone.colors().content
    Box(
        modifier
            .heightIn(min = Sizes.touch)
            .clip(PillShape)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = Spacing.md),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold), color = if (enabled) color else color.copy(alpha = 0.38f), maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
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
    Text(text, style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold, fontSize = 15.sp), maxLines = 1, overflow = TextOverflow.Ellipsis)
}

/** Icon-only action (top bar, row trailing). Always 48dp with a content description; a circle sinks when pressed. */
@Composable
fun IconAction(icon: ImageVector, contentDescription: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    Box(
        modifier
            .size(Sizes.touch)
            .clip(CircleShape)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .semantics { this.contentDescription = contentDescription },
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = null, Modifier.size(Sizes.icon), tint = androidx.compose.material3.LocalContentColor.current.copy(alpha = if (enabled) 1f else 0.38f))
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
 * A single choice among a few (ui-design.md "Chip"), such as a period. 36dp pill inside a 48dp touch target; selected
 * is solid ink with a check, unselected is outlined. Use inside [ChipRow].
 */
@Composable
fun SelectChip(label: String, selected: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Box(
        modifier
            .heightIn(min = Sizes.touch)
            .selectable(selected = selected, onClick = onClick, role = Role.Tab, indication = null, interactionSource = null),
        contentAlignment = Alignment.Center,
    ) {
        ChipPill(selected, end = ChipPadEnd) { fg -> Text(label, style = MaterialTheme.typography.labelLarge, color = fg, maxLines = 1) }
    }
}

/**
 * A filter that opens a choice sheet (ui-design.md "Chip", picker variant), such as Spend's card filter: the current
 * choice and a down chevron, in the same pill as [SelectChip]. [active] (a non-default choice, one card instead of
 * all) draws it solid ink with a check; otherwise it is outlined. Long labels ellipsize at [maxLabelWidth].
 * [description] is what TalkBack reads before the value ("Card filter: Aurora Credit").
 */
@Composable
fun PickerChip(
    label: String,
    description: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    active: Boolean = false,
    maxLabelWidth: Dp = 168.dp,
) {
    Box(
        modifier
            .heightIn(min = Sizes.touch)
            .clickable(onClickLabel = "Change", role = Role.DropdownList, indication = null, interactionSource = null, onClick = onClick)
            .semantics { stateDescription = if (active) "$description filter: $label" else "$description: $label" },
        contentAlignment = Alignment.Center,
    ) {
        ChipPill(active, end = ChipPadEndIcon) { fg ->
            Text(label, Modifier.widthIn(max = maxLabelWidth), style = MaterialTheme.typography.labelLarge, color = fg, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.width(Spacing.xs))
            Icon(CcIcons.ChevronDown, contentDescription = null, Modifier.size(Sizes.iconSmall), tint = fg.copy(alpha = 0.8f))
        }
    }
}

private val ChipPadStart = 14.dp
private val ChipPadStartChecked = Spacing.md
private val ChipPadEnd = 14.dp
private val ChipPadEndIcon = 10.dp
private val ChipCheck = 14.dp
private val ChipCheckGap = 6.dp

/**
 * The pill shared by [SelectChip] and [PickerChip]: [Sizes.chip] tall, solid ink with a leading check when [on],
 * outlined card colour otherwise; colours cross-fade. [content] gets the text colour to use.
 */
@Composable
private fun ChipPill(on: Boolean, end: Dp, content: @Composable RowScope.(fg: Color) -> Unit) {
    val s = MaterialTheme.colorScheme
    val bg by animateColorAsState(if (on) s.onSurface else CcTheme.colors.card, Motion.standard(Motion.SHORT), label = "chipBg")
    val fg by animateColorAsState(if (on) s.surface else s.onSurface, Motion.standard(Motion.SHORT), label = "chipFg")
    val border by animateColorAsState(if (on) s.onSurface else s.outline.copy(alpha = 0.45f), Motion.standard(Motion.SHORT), label = "chipBorder")
    Row(
        Modifier.height(Sizes.chip).clip(PillShape).background(bg).border(Sizes.hairline, border, PillShape)
            .padding(start = if (on) ChipPadStartChecked else ChipPadStart, end = end),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (on) {
            Icon(CcIcons.Check, contentDescription = null, Modifier.size(ChipCheck), tint = fg)
            Spacer(Modifier.width(ChipCheckGap))
        }
        content(fg)
    }
}

/**
 * Horizontally scrolling row of chips ([SelectChip], [PickerChip]), aligned to the gutter. At large font sizes it
 * scrolls, and its edges fade where more chips hide, so it reads as scrollable.
 */
@Composable
fun ChipRow(modifier: Modifier = Modifier, content: @Composable RowScope.() -> Unit) {
    val scroll = rememberScrollState()
    Row(
        modifier.fillMaxWidth().edgeFade(scroll).horizontalScroll(scroll).padding(horizontal = Spacing.gutter),
        horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
        verticalAlignment = Alignment.CenterVertically,
        content = content,
    )
}

/**
 * Fades the content out over [width] at an edge with more to scroll to. The scroll position is read in the draw
 * phase, so scrolling redraws without recomposing.
 */
private fun Modifier.edgeFade(scroll: ScrollState, width: Dp = Spacing.xxl): Modifier = this
    .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
    .drawWithContent {
        drawContent()
        val w = width.toPx().coerceAtMost(size.width / 2)
        if (scroll.canScrollBackward) {
            drawRect(
                Brush.horizontalGradient(listOf(Color.Transparent, Color.Black), startX = 0f, endX = w),
                size = Size(w, size.height),
                blendMode = BlendMode.DstIn,
            )
        }
        if (scroll.canScrollForward) {
            drawRect(
                Brush.horizontalGradient(listOf(Color.Black, Color.Transparent), startX = size.width - w, endX = size.width),
                topLeft = Offset(size.width - w, 0f),
                size = Size(w, size.height),
                blendMode = BlendMode.DstIn,
            )
        }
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
