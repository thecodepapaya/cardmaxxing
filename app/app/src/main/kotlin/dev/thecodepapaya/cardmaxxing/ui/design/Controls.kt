package dev.thecodepapaya.cardmaxxing.ui.design

import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.onClick
import dev.thecodepapaya.cardmaxxing.theme.TileShape
import dev.thecodepapaya.cardmaxxing.theme.Radii
import dev.thecodepapaya.cardmaxxing.theme.ControlShape
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.snap
import android.os.SystemClock
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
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
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.sizeIn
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
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.thecodepapaya.cardmaxxing.theme.CcFocusIndication
import dev.thecodepapaya.cardmaxxing.theme.CcTheme
import dev.thecodepapaya.cardmaxxing.theme.Motion
import dev.thecodepapaya.cardmaxxing.theme.Sizes
import dev.thecodepapaya.cardmaxxing.theme.Spacing
import dev.thecodepapaya.cardmaxxing.theme.ccPressIndication

private val PillShape = ControlShape
private val ButtonPadding = PaddingValues(horizontal = Spacing.xl, vertical = Spacing.sm)

/** Opacity of a disabled row's or icon's content, and of a disabled secondary button's fill and edge. */
internal const val DISABLED_ALPHA = 0.38f

/** Opacity of a disabled primary button's ink fill: a quiet grey, so its muted label reads (4.5:1) in both themes. */
private const val DISABLED_INK_ALPHA = 0.12f

/** Opacity of a disabled text action, which has no fill to show that it is off: dimmed, still over 3:1. */
private const val DISABLED_TEXT_ALPHA = 0.7f

// ----- Interaction rules (ui-design.md section 7) ---------------------------------------------------------------------
// Press: a surface of its own sinks with its tint; something resting on a surface that stays put is only tinted
// (theme/Press.kt). The shape passed is always the shape on screen, so the pressed state never shows a second outline.
// Haptics: a light one when a tap commits or changes something (buttons, action rows, switches, chips, segments), none
// when it only opens, closes or goes somewhere (rows, cards, text and icon actions, picker chips, tabs).
// Repeats: a button that starts work ignores the second tap of a double tap, and is off while it is loading.

private val PillPress = ccPressIndication(PillShape)
private val TilePress = ccPressIndication(TileShape)
private val RowPress = ccPressIndication(RectangleShape, sink = false)

/** Taps on one button closer together than this count as one. */
private const val REPEAT_TAP_MS = 500L

private class RepeatTaps {
    private var last: Long? = null

    /** Whether a tap now is a new one, not the second half of a double tap. */
    fun accept(): Boolean {
        val now = SystemClock.uptimeMillis()
        if (last?.let { now - it < REPEAT_TAP_MS } == true) return false
        last = now
        return true
    }
}

/**
 * [onClick] that ignores the second tap of a double tap, so an action is not submitted twice before its loading state
 * shows. Built into [PrimaryButton], [SecondaryButton], [TextAction] and [ActionRow]; use it for a hand-made control.
 * It covers only the first half second: also pass `loading`, and ignore calls in the view model while one is running.
 * A new [key] (the button's label) starts afresh.
 */
@Composable
fun rememberSingleTap(key: Any? = null, onClick: () -> Unit): () -> Unit {
    val latest by rememberUpdatedState(onClick)
    return remember(key) {
        val taps = RepeatTaps()
        val guarded: () -> Unit = { if (taps.accept()) latest() }
        guarded
    }
}

/**
 * The one main action of a screen or sheet (ui-design.md "Buttons"): an inverted-ink button (white on the dark canvas,
 * black on light), 52dp tall, the brightest thing on the screen. Sinks when pressed, with a light haptic tap. While
 * [loading] a spinner replaces the icon, the label stays and taps are ignored. A double tap counts as one tap.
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
    PillButton(text, onClick, modifier, enabled, loading, icon, container = c.primaryAction, content = c.onPrimaryAction, border = null, height = Sizes.primaryButton, disabledFill = DISABLED_INK_ALPHA)
}

/** A secondary action next to a primary one, or the main action where a filled button would shout: surface-3 fill. */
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
    disabledFill: Float = DISABLED_ALPHA,
) {
    val haptics = rememberHaptics()
    val active = enabled && !loading
    val alpha = if (enabled) 1f else disabledFill
    // The fill fades when the button is off; its words turn muted instead of see-through, so they can still be read.
    val ink = if (enabled) content else MaterialTheme.colorScheme.onSurfaceVariant
    val click = rememberSingleTap(text) { haptics.tap(); onClick() }
    Row(
        modifier
            .heightIn(min = height)
            .clip(PillShape)
            .clickable(interactionSource = null, indication = PillPress, enabled = active, role = Role.Button, onClick = click)
            .background(container.copy(alpha = container.alpha * alpha), PillShape)
            .then(if (border != null) Modifier.border(Sizes.hairline, border.copy(alpha = border.alpha * alpha), PillShape) else Modifier)
            .padding(ButtonPadding),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CompositionLocalProvider(androidx.compose.material3.LocalContentColor provides ink) {
            ButtonContent(text, icon, loading)
        }
    }
}

/**
 * Low-emphasis action: "Dismiss", "See all", "Use estimate". Accent text, 48dp touch target. While [loading] a spinner
 * stands in for the text at the same width and taps are ignored. A double tap counts as one tap unless [allowRepeat].
 */
@Composable
fun TextAction(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    tone: Tone = Tone.Accent,
    loading: Boolean = false,
    allowRepeat: Boolean = false,
) {
    val color = tone.colors().content
    val single = rememberSingleTap(text, onClick)
    Box(
        modifier
            .sizeIn(minWidth = Sizes.touch, minHeight = Sizes.touch)
            .clip(PillShape)
            .clickable(interactionSource = null, indication = PillPress, enabled = enabled && !loading, role = Role.Button, onClick = if (allowRepeat) onClick else single)
            .padding(horizontal = Spacing.md),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text,
            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
            // While loading the words stay (invisible), so the width and what TalkBack reads do not change.
            color = if (loading) Color.Transparent else if (enabled) color else color.copy(alpha = DISABLED_TEXT_ALPHA),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        if (loading) Spinner(Modifier.size(18.dp), color = color)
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
    // Two lines at large font sizes, so a long label never loses its end; the button grows with it.
    Text(
        text,
        Modifier.weight(1f, fill = false),
        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold, fontSize = 15.sp, textAlign = TextAlign.Center),
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
    )
}

/**
 * Icon-only action (top bar, row trailing). Always 48dp with a content description; a small square sinks when pressed.
 * While [loading] a spinner replaces the icon and taps are ignored. [badge] is drawn over the icon and sinks with it (an
 * unread dot); say what it means in [contentDescription].
 */
@Composable
fun IconAction(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    loading: Boolean = false,
    badge: (@Composable BoxScope.() -> Unit)? = null,
) {
    Box(
        modifier
            .size(Sizes.touch)
            .clip(TileShape)
            .clickable(interactionSource = null, indication = TilePress, enabled = enabled && !loading, role = Role.Button, onClick = onClick)
            .semantics { this.contentDescription = contentDescription },
        contentAlignment = Alignment.Center,
    ) {
        val color = androidx.compose.material3.LocalContentColor.current
        if (loading) Spinner(Modifier.size(18.dp), color = color)
        else Icon(icon, contentDescription = null, Modifier.size(Sizes.icon), tint = color.copy(alpha = if (enabled) 1f else DISABLED_ALPHA))
        badge?.invoke(this)
    }
}

/**
 * Non-interactive status label (ui-design.md "Chip"): "Available", "Estimated", "Met". 24dp label tinted by [tone].
 * Never use it as a button.
 */
@Composable
fun StatusChip(label: String, modifier: Modifier = Modifier, tone: Tone = Tone.Neutral, icon: ImageVector? = null) {
    val c = tone.colors()
    Row(
        modifier.clip(PillShape).background(c.container).heightIn(min = 24.dp).padding(horizontal = Spacing.sm, vertical = Spacing.xxs),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            Icon(icon, contentDescription = null, Modifier.size(14.dp), tint = c.onContainer)
            Spacer(Modifier.width(Spacing.xs))
        }
        Text(label, style = MaterialTheme.typography.labelMedium, color = c.onContainer, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/**
 * A single choice among a few (ui-design.md "Chip"), such as a period. 36dp chip inside a 48dp touch target; selected
 * is solid ink, unselected is a quiet surface-2 chip. Colours cross-fade in the draw phase; the chip sinks when
 * pressed and selecting gives a haptic tick. Use inside [ChipRow].
 */
@Composable
fun SelectChip(label: String, selected: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val source = remember { MutableInteractionSource() }
    val haptics = rememberHaptics()
    Box(
        modifier
            .sizeIn(minWidth = Sizes.touch, minHeight = Sizes.touch)
            .selectable(selected = selected, onClick = { if (!selected) haptics.tick(); onClick() }, role = Role.Tab, indication = null, interactionSource = source),
        contentAlignment = Alignment.Center,
    ) {
        ChipPill(selected, source, end = ChipPadEnd) { fg -> ChipLabel(label, fg) }
    }
}

/**
 * A filter that opens a choice sheet (ui-design.md "Chip", picker variant), such as Spend's card filter: the current
 * choice and a down chevron, in the same chip shape as [SelectChip]. [active] (a non-default choice, one card instead of
 * all) draws it solid ink; otherwise it is the quiet chip. Long labels ellipsize at [maxLabelWidth].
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
    val chevron = rememberVectorPainter(CcIcons.ChevronDown)
    Box(
        modifier
            .sizeIn(minWidth = Sizes.touch, minHeight = Sizes.touch)
            .clickable(onClickLabel = "Change", role = Role.DropdownList, indication = null, interactionSource = source, onClick = onClick)
            .semantics { stateDescription = if (active) "$description filter: $label" else "$description: $label" },
        contentAlignment = Alignment.Center,
    ) {
        ChipPill(active, source, end = ChipPadEndIcon) { fg ->
            ChipLabel(label, fg, Modifier.widthIn(max = maxLabelWidth))
            Spacer(Modifier.width(Spacing.xs))
            // The label's colour, read in the draw phase like the label's, so it stays visible on the solid chip.
            Box(Modifier.size(Sizes.chevron).drawBehind { with(chevron) { draw(size, colorFilter = ColorFilter.tint(fg.value)) } })
        }
    }
}

/**
 * A filter that is on and can be taken away (ui-design.md "Chip"), such as "only this card's lounges": solid ink, with a
 * cross; the whole chip removes it. [description] is what TalkBack reads.
 */
@Composable
fun RemovableChip(label: String, description: String, onRemove: () -> Unit, modifier: Modifier = Modifier, leading: (@Composable () -> Unit)? = null) {
    val source = remember { MutableInteractionSource() }
    val haptics = rememberHaptics()
    val cross = rememberVectorPainter(CcIcons.Close)
    Box(
        modifier
            .sizeIn(minWidth = Sizes.touch, minHeight = Sizes.touch)
            .clickable(onClickLabel = "Remove", role = Role.Button, indication = null, interactionSource = source, onClick = { haptics.tick(); onRemove() })
            .clearAndSetSemantics { contentDescription = description; role = Role.Button; onClick("Remove") { onRemove(); true } },
        contentAlignment = Alignment.Center,
    ) {
        ChipPill(true, source, end = ChipPadEndIcon) { fg ->
            if (leading != null) {
                leading()
                Spacer(Modifier.width(Spacing.sm))
            }
            ChipLabel(label, fg)
            Spacer(Modifier.width(Spacing.xs))
            Box(Modifier.size(Sizes.chevron).drawBehind { with(cross) { draw(size, colorFilter = ColorFilter.tint(fg.value)) } })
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
 * The chip body shared by [SelectChip] and [PickerChip]: [Sizes.chip] tall (more at large font sizes), solid ink when [on], a quiet surface-2 chip
 * otherwise (with a hairline in light). Colours cross-fade in the draw phase; [source] drives the press feedback on
 * the chip itself (not the larger touch target). [content] gets the animated text colour.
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
        Modifier.heightIn(min = Sizes.chip).clip(PillShape).indication(source, PillPress)
            .drawBehind {
                val r = CornerRadius(Radii.sm.toPx())
                drawRoundRect(bg.value, cornerRadius = r)
                val b = border.value
                if (b.alpha > 0f) {
                    val w = Sizes.hairline.toPx()
                    drawRoundRect(b, topLeft = Offset(w / 2, w / 2), size = Size(size.width - w, size.height - w), cornerRadius = CornerRadius(Radii.sm.toPx() - w / 2), style = Stroke(w))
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
 * track, the selected one marked by a raised block that slides to it on a [Motion.snappy] spring (draw phase only),
 * with a haptic tick. For a setting with a few named values (Settings → Theme). Each segment is a 48dp tab; a press
 * tints exactly the block the block would fill. [description] ("Theme") is read before each option by TalkBack.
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
        // Nothing chosen yet (-1): there is no block, and the first one appears where it belongs.
        if (reduce || position.value < 0f) position.snapTo(selectedIndex.toFloat()) else position.animateTo(selectedIndex.toFloat(), Motion.snappy())
    }
    val pill = if (c.isDark) s.surfaceContainerHighest else c.card
    val edgeTop = c.edgeTop
    Row(
        modifier
            .fillMaxWidth()
            .heightIn(min = Sizes.touch)
            .height(IntrinsicSize.Min)
            .clip(PillShape)
            .background(s.surfaceContainer)
            .drawBehind {
                if (selectedIndex < 0) return@drawBehind
                val inset = SegmentInset.toPx()
                val w = (size.width - inset * 2) / options.size
                val x = inset + w * position.value
                val r = CornerRadius(Radii.xs.toPx())
                drawRoundRect(pill, topLeft = Offset(x, inset), size = Size(w, size.height - inset * 2), cornerRadius = r)
                drawRoundRect(edgeTop, topLeft = Offset(x, inset), size = Size(w, size.height - inset * 2), cornerRadius = r, style = Stroke(Sizes.hairline.toPx()))
            }
            .selectableGroup()
            .padding(horizontal = SegmentInset),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        options.forEachIndexed { i, label ->
            val selected = i == selectedIndex
            val fg = animateColorAsState(if (selected) s.onSurface else s.onSurfaceVariant, if (reduce) snap() else Motion.standard(Motion.SHORT), label = "segFg")
            val source = remember { MutableInteractionSource() }
            Box(
                Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .selectable(selected = selected, interactionSource = source, indication = null, role = Role.Tab) { if (!selected) { haptics.tick(); onSelect(i) } }
                    .then(if (description != null) Modifier.semantics { contentDescription = "$description: $label" } else Modifier),
                contentAlignment = Alignment.Center,
            ) {
                // The same shape as the sliding block (inset, corners); it does not sink because that block does not.
                Box(Modifier.matchParentSize().padding(vertical = SegmentInset).clip(SegmentShape).indication(source, SegmentPress))
                BasicText(
                    label,
                    Modifier.padding(horizontal = Spacing.sm),
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center),
                    color = { fg.value },
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/** Gap between a segmented control's track and its raised block. */
private val SegmentInset = 3.dp
private val SegmentShape = RoundedCornerShape(Radii.xs)
private val SegmentPress = ccPressIndication(SegmentShape, sink = false)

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

/**
 * Search input (ui-design.md "Inputs"): 48dp field on the container colour with a leading search glyph and clear. All of
 * it takes the tap that starts typing; an accent edge shows focus; the keyboard's Search key puts the keyboard away
 * (results follow every keystroke). TalkBack reads [placeholder] as the field's name.
 */
@Composable
fun SearchField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
) {
    val s = MaterialTheme.colorScheme
    val keyboard = LocalSoftwareKeyboardController.current
    val focus = LocalFocusManager.current
    val source = remember { MutableInteractionSource() }
    val focused by source.collectIsFocusedAsState()
    val edge = when {
        focused -> s.primary
        CcTheme.colors.isDark -> Color.Transparent
        else -> s.outline.copy(alpha = 0.35f)
    }
    BasicTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier.fillMaxWidth().semantics { contentDescription = placeholder },
        singleLine = true,
        textStyle = MaterialTheme.typography.bodyLarge.copy(color = s.onSurface),
        cursorBrush = SolidColor(s.primary),
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { keyboard?.hide(); focus.clearFocus() }),
        interactionSource = source,
        decorationBox = { innerTextField ->
            Row(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = Sizes.touch)
                    .clip(PillShape)
                    .background(s.surfaceContainer)
                    .border(Sizes.hairline, edge, PillShape)
                    .padding(start = Spacing.lg, end = Spacing.xs),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(CcIcons.Search, contentDescription = null, Modifier.size(20.dp), tint = s.onSurfaceVariant)
                Spacer(Modifier.width(Spacing.md))
                Box(Modifier.weight(1f).padding(vertical = Spacing.md)) {
                    if (value.isEmpty()) {
                        Text(
                            placeholder,
                            Modifier.clearAndSetSemantics {},
                            style = MaterialTheme.typography.bodyLarge,
                            color = s.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    innerTextField()
                }
                if (value.isNotEmpty()) IconAction(CcIcons.Close, "Clear search", onClick = { onValueChange("") })
            }
        },
    )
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
    enabled: Boolean = true,
) {
    val haptics = rememberHaptics()
    val alpha = if (enabled) 1f else DISABLED_ALPHA
    Row(
        modifier
            .fillMaxWidth()
            .heightIn(min = if (supporting == null) Sizes.rowMin else Sizes.rowTwoLine)
            .toggleable(value = checked, interactionSource = null, indication = RowPress, enabled = enabled, role = Role.Switch) { haptics.toggle(it); onCheckedChange(it) }
            .padding(horizontal = Spacing.lg, vertical = Spacing.md),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(end = Spacing.lg), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface.copy(alpha = alpha))
            supporting?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = alpha)) }
        }
        Switch(
            checked = checked,
            onCheckedChange = null,
            enabled = enabled,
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

/** Rounded-square tile holding a glyph, the leading element of rows and empty states. [container] is for one that sits on a surface-2 tile, where the neutral colour would not show. */
@Composable
fun IconTile(icon: ImageVector, modifier: Modifier = Modifier, tone: Tone = Tone.Neutral, size: androidx.compose.ui.unit.Dp = Sizes.leading, container: Color = tone.colors().container) {
    val c = tone.colors()
    Box(
        modifier.size(size).clip(TileShape).background(container),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = null, Modifier.size(size * 0.5f), tint = if (tone == Tone.Neutral) MaterialTheme.colorScheme.onSurface else c.content)
    }
}

/**
 * Makes a row one touch target when [onClick] is set; [label] is what TalkBack announces as the action, [role] what the
 * row is. A pressed row is tinted, not shrunk, because the card it rests on stays put. Inside a [GroupSlice] the press
 * goes to the slice, which draws it in its own shape; the row keeps only the focus outline.
 *
 * [enabled] false keeps the row a disabled control for TalkBack (a null [onClick] makes it plain content). No haptic:
 * rows navigate or open things. A row that commits something is an [ActionRow], which has one.
 */
@Composable
internal fun Modifier.rowClick(
    onClick: (() -> Unit)?,
    label: String?,
    enabled: Boolean = true,
    role: Role = Role.Button,
): Modifier {
    if (onClick == null) return this
    val slice = LocalSlicePress.current
    return clickable(
        interactionSource = slice,
        indication = if (slice == null) RowPress else CcFocusIndication,
        enabled = enabled,
        onClickLabel = label,
        role = role,
        onClick = onClick,
    )
}

/**
 * Small working indicator, only inside a button that is busy or a running step; never centred on a screen (use a
 * skeleton). Static when motion is reduced, so previews and screenshots settle; TalkBack still hears "in progress".
 */
@Composable
fun Spinner(modifier: Modifier = Modifier, color: androidx.compose.ui.graphics.Color = MaterialTheme.colorScheme.primary) {
    if (dev.thecodepapaya.cardmaxxing.theme.LocalReduceMotion.current) {
        CircularProgressIndicator(
            progress = { 0.3f },
            modifier = modifier.clearAndSetSemantics { progressBarRangeInfo = ProgressBarRangeInfo.Indeterminate },
            strokeWidth = 2.dp,
            color = color,
            trackColor = CcTheme.colors.track,
        )
    } else {
        CircularProgressIndicator(modifier, strokeWidth = 2.dp, color = color, trackColor = CcTheme.colors.track)
    }
}
