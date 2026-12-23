package dev.thecodepapaya.cardmaxxing.ui.design

import dev.thecodepapaya.cardmaxxing.theme.TileShape
import dev.thecodepapaya.cardmaxxing.theme.Radii
import dev.thecodepapaya.cardmaxxing.theme.ControlShape
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.snap
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.sp
import dev.thecodepapaya.cardmaxxing.theme.LocalReduceMotion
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
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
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
import dev.thecodepapaya.cardmaxxing.theme.CcTheme
import dev.thecodepapaya.cardmaxxing.theme.Motion
import dev.thecodepapaya.cardmaxxing.theme.Sizes
import dev.thecodepapaya.cardmaxxing.theme.Spacing

private val PillShape = ControlShape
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
            .background(container.copy(alpha = container.alpha * alpha), PillShape)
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

/** Icon-only action (top bar, row trailing). Always 48dp with a content description; a small square sinks when pressed. */
@Composable
fun IconAction(icon: ImageVector, contentDescription: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    Box(
        modifier
            .size(Sizes.touch)
            .clip(TileShape)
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
 * is solid ink, unselected is a quiet surface-2 pill. Colours cross-fade in the draw phase; the pill sinks when
 * pressed and selecting gives a haptic tick. Use inside [ChipRow].
 */
@Composable
fun SelectChip(label: String, selected: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val source = remember { MutableInteractionSource() }
    val haptics = rememberHaptics()
    Box(
        modifier
            .heightIn(min = Sizes.touch)
            .selectable(selected = selected, onClick = { if (!selected) haptics.tick(); onClick() }, role = Role.Tab, indication = null, interactionSource = source),
        contentAlignment = Alignment.Center,
    ) {
        ChipPill(selected, source, end = ChipPadEnd) { fg -> ChipLabel(label, fg) }
    }
}

/**
 * A filter that opens a choice sheet (ui-design.md "Chip", picker variant), such as Spend's card filter: the current
 * choice and a down chevron, in the same pill as [SelectChip]. [active] (a non-default choice, one card instead of
 * all) draws it solid ink; otherwise it is the quiet pill. Long labels ellipsize at [maxLabelWidth].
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
    val source = remember { MutableInteractionSource() }
    val haptics = rememberHaptics()
    Box(
        modifier
            .heightIn(min = Sizes.touch)
            .clickable(onClickLabel = "Change", role = Role.DropdownList, indication = null, interactionSource = source) { haptics.tap(); onClick() }
            .semantics { stateDescription = if (active) "$description filter: $label" else "$description: $label" },
        contentAlignment = Alignment.Center,
    ) {
        ChipPill(active, source, end = ChipPadEndIcon) { fg ->
            ChipLabel(label, fg, Modifier.widthIn(max = maxLabelWidth))
            Spacer(Modifier.width(Spacing.xs))
            Icon(CcIcons.ChevronDown, contentDescription = null, Modifier.size(Sizes.iconSmall).drawWithContent { drawContent() }, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** Chip text whose colour comes from an animated state, read in the draw phase. */
@Composable
private fun ChipLabel(label: String, fg: State<Color>, modifier: Modifier = Modifier) {
    BasicText(
        label,
        modifier,
        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
        color = { fg.value },
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}

private val ChipPadStart = 16.dp
private val ChipPadEnd = 16.dp
private val ChipPadEndIcon = 12.dp

/**
 * The pill shared by [SelectChip] and [PickerChip]: [Sizes.chip] tall, solid ink when [on], a quiet surface-2 pill
 * otherwise (with a hairline in light). Colours cross-fade in the draw phase; [source] drives the press feedback on
 * the pill itself (not the larger touch target). [content] gets the animated text colour.
 */
@Composable
private fun ChipPill(on: Boolean, source: MutableInteractionSource, end: Dp, content: @Composable RowScope.(fg: State<Color>) -> Unit) {
    val s = MaterialTheme.colorScheme
    val dark = CcTheme.colors.isDark
    val reduce = LocalReduceMotion.current
    val spec: AnimationSpec<Color> = if (reduce) snap() else Motion.standard(Motion.SHORT)
    val bg = animateColorAsState(if (on) s.onSurface else if (dark) s.surfaceContainer else CcTheme.colors.card, spec, label = "chipBg")
    val fg = animateColorAsState(if (on) s.surface else s.onSurface, spec, label = "chipFg")
    val border = animateColorAsState(if (on || dark) Color.Transparent else s.outline.copy(alpha = 0.35f), spec, label = "chipBorder")
    Row(
        Modifier.height(Sizes.chip).clip(PillShape).indication(source, LocalIndication.current)
            .drawBehind {
                val r = CornerRadius(size.height / 2)
                drawRoundRect(bg.value, cornerRadius = r)
                val b = border.value
                if (b.alpha > 0f) {
                    val w = Sizes.hairline.toPx()
                    drawRoundRect(b, topLeft = Offset(w / 2, w / 2), size = Size(size.width - w, size.height - w), cornerRadius = CornerRadius(size.height / 2 - w / 2), style = Stroke(w))
                }
            }
            .padding(start = ChipPadStart, end = end),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        content(fg)
    }
}

/**
 * A segmented control (ui-design.md "Segmented control"): two to four mutually exclusive options in one surface-2
 * track, the selected one marked by a raised pill that slides to it on a [Motion.snappy] spring (draw phase only),
 * with a haptic tick. For a setting with a few named values (Settings → Theme). Each segment is a 48dp tab.
 */
@Composable
fun SegmentedControl(
    options: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    description: String? = null,
) {
    val s = MaterialTheme.colorScheme
    val c = CcTheme.colors
    val reduce = LocalReduceMotion.current
    val haptics = rememberHaptics()
    val position = remember { Animatable(selectedIndex.toFloat()) }
    LaunchedEffect(selectedIndex, reduce) {
        if (reduce) position.snapTo(selectedIndex.toFloat()) else position.animateTo(selectedIndex.toFloat(), Motion.snappy())
    }
    val pill = if (c.isDark) s.surfaceContainerHighest else c.card
    val edgeTop = c.edgeTop
    Row(
        modifier
            .fillMaxWidth()
            .heightIn(min = Sizes.touch)
            .clip(PillShape)
            .background(s.surfaceContainer)
            .drawBehind {
                val inset = 3.dp.toPx()
                val w = (size.width - inset * 2) / options.size
                val x = inset + w * position.value
                val r = CornerRadius(Radii.xs.toPx())
                drawRoundRect(pill, topLeft = Offset(x, inset), size = Size(w, size.height - inset * 2), cornerRadius = r)
                drawRoundRect(edgeTop, topLeft = Offset(x, inset), size = Size(w, size.height - inset * 2), cornerRadius = r, style = Stroke(Sizes.hairline.toPx()))
            }
            .selectableGroup()
            .then(if (description != null) Modifier.semantics { contentDescription = description } else Modifier),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        options.forEachIndexed { i, label ->
            val selected = i == selectedIndex
            val fg = animateColorAsState(if (selected) s.onSurface else s.onSurfaceVariant, if (reduce) snap() else Motion.standard(Motion.SHORT), label = "segFg")
            Box(
                Modifier
                    .weight(1f)
                    .heightIn(min = Sizes.touch)
                    .clip(PillShape)
                    .selectable(selected = selected, role = Role.Tab) { if (!selected) { haptics.tick(); onSelect(i) } },
                contentAlignment = Alignment.Center,
            ) {
                BasicText(
                    label,
                    Modifier.padding(horizontal = Spacing.sm),
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center),
                    color = { fg.value },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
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
    val haptics = rememberHaptics()
    Row(
        modifier
            .fillMaxWidth()
            .heightIn(min = if (supporting == null) Sizes.rowMin else Sizes.rowTwoLine)
            .toggleable(value = checked, role = Role.Switch) { haptics.toggle(it); onCheckedChange(it) }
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
                checkedThumbColor = MaterialTheme.colorScheme.onPrimary,
                checkedBorderColor = Color.Transparent,
                uncheckedTrackColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                uncheckedBorderColor = Color.Transparent,
                uncheckedThumbColor = MaterialTheme.colorScheme.onSurfaceVariant,
            ),
        )
    }
}

/** Rounded-square tile holding a glyph, the leading element of rows and empty states. */
@Composable
fun IconTile(icon: ImageVector, modifier: Modifier = Modifier, tone: Tone = Tone.Neutral, size: androidx.compose.ui.unit.Dp = Sizes.leading) {
    val c = tone.colors()
    Box(
        modifier.size(size).clip(TileShape).background(c.container),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = null, Modifier.size(size * 0.5f), tint = if (tone == Tone.Neutral) MaterialTheme.colorScheme.onSurface else c.content)
    }
}

/**
 * Makes a row one touch target when [onClick] is set; [label] is what TalkBack announces as the action. Inside a
 * [GroupSlice] the presses are shared with the slice, so its fill sinks with the row.
 */
@Composable
internal fun Modifier.rowClick(onClick: (() -> Unit)?, label: String?): Modifier {
    if (onClick == null) return this
    val slice = LocalSlicePress.current
    return if (slice == null) clickable(onClickLabel = label, onClick = onClick)
    else clickable(interactionSource = slice, indication = LocalIndication.current, onClickLabel = label, onClick = onClick)
}

/**
 * Small working indicator, only inside a button that is busy or a running step; never centred on a screen (use a
 * skeleton). Static when motion is reduced, so previews and screenshots settle.
 */
@Composable
fun Spinner(modifier: Modifier = Modifier, color: androidx.compose.ui.graphics.Color = MaterialTheme.colorScheme.primary) {
    if (dev.thecodepapaya.cardmaxxing.theme.LocalReduceMotion.current) {
        CircularProgressIndicator(progress = { 0.3f }, modifier = modifier, strokeWidth = 2.dp, color = color, trackColor = CcTheme.colors.track)
    } else {
        CircularProgressIndicator(modifier, strokeWidth = 2.dp, color = color, trackColor = CcTheme.colors.track)
    }
}
