package dev.thecodepapaya.cardmaxxing.ui.design

import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.ModalBottomSheetProperties
import androidx.compose.material3.SheetState
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.dismiss
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.SecureFlagPolicy
import dev.thecodepapaya.cardmaxxing.theme.CcTheme
import dev.thecodepapaya.cardmaxxing.theme.LocalReduceMotion
import dev.thecodepapaya.cardmaxxing.theme.Radii
import dev.thecodepapaya.cardmaxxing.theme.Sizes
import dev.thecodepapaya.cardmaxxing.theme.Spacing
import dev.thecodepapaya.cardmaxxing.theme.TileShape
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

private val SheetShape = RoundedCornerShape(topStart = Radii.xl, topEnd = Radii.xl)
private val HandleShape = RoundedCornerShape(Radii.xs)
private val HandleWidth = 40.dp
private val HandleHeight = 4.dp

/** On tablets, unfolded phones and in landscape a sheet stops growing here and stays centred. */
private val SheetMaxWidth = 640.dp

/** Space a sheet drawn in place ([SheetPreview]) leaves above it, as a modal sheet stops below the status bar. */
private val InPlaceTopGap = Spacing.xxxl

/** How long a dismissed sheet waits for its caller to drop it before it opens again (see [ModalSheet]). */
private const val REFUSED_DISMISS_MS = 400L

@OptIn(ExperimentalMaterial3Api::class)
private val SheetValues = setOf(SheetValue.Hidden, SheetValue.Expanded)

/** The scrim behind every sheet (ui-design.md "Surfaces"): 36% in light, 70% in dark. */
@Composable
private fun sheetScrim() = MaterialTheme.colorScheme.scrim.copy(alpha = CcTheme.colors.scrimAlpha)

/**
 * Modal bottom sheet (ui-design.md "Bottom sheet"): skips the half-expanded state; replaces dialogs for choices and
 * confirmations. The whole look (card colour, 16dp top corners, drag handle) comes from [SheetSurface], so a sheet on
 * a phone and one drawn in place by [SheetPreview] are identical. Put [SheetContent] or [PickerSheetContent] inside.
 *
 * This form is open for as long as it is composed. Dropping it from composition makes it vanish in one frame, so
 * content that closes it must call [LocalSheetClose]. When the caller's own state decides, use the forms that take
 * `visible` or `item`: they slide away by themselves.
 *
 * While [busy], a swipe, the scrim, the handle and Back do nothing.
 */
@Composable
fun CcBottomSheet(onDismiss: () -> Unit, busy: Boolean = false, content: @Composable ColumnScope.() -> Unit) {
    ModalSheet(open = true, onDismiss = onDismiss, onHidden = {}, busy = busy, content = content)
}

/**
 * A [CcBottomSheet] that opens and closes with [visible]. Compose it always, not inside an `if`: when [visible] turns
 * false the sheet keeps its last content while it slides away. [onDismiss] runs when the user closes it, and must
 * make [visible] false.
 */
@Composable
fun CcBottomSheet(visible: Boolean, onDismiss: () -> Unit, busy: Boolean = false, content: @Composable ColumnScope.() -> Unit) {
    CcBottomSheet(item = if (visible) Unit else null, onDismiss = onDismiss, busy = busy) { _ -> content() }
}

/**
 * A [CcBottomSheet] about [item]: open while it is not null. Compose it always, not inside a null check: when [item]
 * turns null the sheet keeps the last item and content while it slides away. [onDismiss] runs when the user closes it,
 * and must make [item] null. A new value while the sheet is open updates it in place.
 */
@Composable
fun <T : Any> CcBottomSheet(item: T?, onDismiss: () -> Unit, busy: Boolean = false, content: @Composable ColumnScope.(T) -> Unit) {
    // Written after each composition with an item and read only without one, so it never causes an extra pass.
    var last by remember { mutableStateOf<HeldSheet<T>?>(null) }
    val shown = if (item != null) HeldSheet(item, content) else last
    SideEffect { if (item != null) last = shown }
    if (shown != null) {
        ModalSheet(open = item != null, onDismiss = onDismiss, onHidden = { last = null }, busy = busy) {
            shown.content(this, shown.item)
        }
    }
}

/** What a sheet showed last, kept while it slides away. */
private class HeldSheet<T : Any>(val item: T, val content: @Composable ColumnScope.(T) -> Unit)

/** The part of a modal sheet's life that Material's `SheetState` does not track. */
@Stable
private class SheetRun {
    /** Closing on the app's request (not the user's swipe): the content no longer takes touches. */
    var closing by mutableStateOf(false)

    /** The caller has been told about this dismissal; Material can report one more than once. */
    var reported = false

    private var wasOpen = false
    private var openings = 0

    /** Counts openings, so a sheet reopened while it is still sliding away starts with fresh content. */
    fun opening(open: Boolean): Int {
        if (open && !wasOpen) openings++
        wasOpen = open
        return openings
    }

    fun reset() {
        closing = false
        reported = false
    }
}

/** The title of the open sheet, which TalkBack announces as the pane's name. */
@Stable
private class SheetPane {
    var title by mutableStateOf("Sheet")
}

private val LocalSheetPane = staticCompositionLocalOf<SheetPane?> { null }

/**
 * The one modal sheet behind every [CcBottomSheet]. When [open] turns false it slides away, then calls [onHidden].
 * [onDismiss] is called once, after the user or [LocalSheetClose] has closed it. A caller that keeps the sheet open
 * anyway gets it back after [REFUSED_DISMISS_MS]: a hidden sheet left in composition would block the whole screen.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ModalSheet(
    open: Boolean,
    onDismiss: () -> Unit,
    onHidden: () -> Unit,
    busy: Boolean,
    content: @Composable ColumnScope.() -> Unit,
) {
    val state = rememberBottomSheetState(initialValue = SheetValue.Hidden, enabledValues = SheetValues)
    val scope = rememberCoroutineScope()
    val run = remember { SheetRun() }
    val pane = remember { SheetPane() }
    val opening = run.opening(open)
    val currentOpen by rememberUpdatedState(open)
    val currentOnDismiss by rememberUpdatedState(onDismiss)
    val currentOnHidden by rememberUpdatedState(onHidden)

    val report: () -> Unit = remember(run) {
        {
            if (currentOpen && !run.reported) {
                run.reported = true
                currentOnDismiss()
            }
        }
    }
    val close: () -> Unit = remember(run, state, scope) {
        {
            if (!run.closing) {
                run.closing = true
                scope.launch {
                    state.hideFully()
                    report()
                }
            }
        }
    }

    LaunchedEffect(open, state) {
        val effect = this
        if (!open) {
            run.closing = true
            state.hideFully()
            currentOnHidden()
        } else {
            if (run.closing) {
                // Opened again while it was sliding away.
                run.reset()
                effect.launch { state.show() }
            }
            snapshotFlow { state.targetValue != SheetValue.Hidden }.first { it }
            snapshotFlow { state.currentValue == SheetValue.Hidden && state.targetValue == SheetValue.Hidden }.collectLatest { hidden ->
                if (hidden) {
                    delay(REFUSED_DISMISS_MS)
                    run.reset()
                    // Not in this block: showing changes the value collected here, which would cancel it.
                    effect.launch { state.show() }
                }
            }
        }
    }
    // Work that starts in the middle of a swipe brings the sheet back up.
    LaunchedEffect(busy, state) {
        if (busy && currentOpen && !run.closing && state.hasExpandedState) state.show()
    }

    val dismissible = open && !busy && !run.closing
    val surface = CcTheme.colors.card
    ModalBottomSheet(
        onDismissRequest = report,
        modifier = Modifier.semantics { paneTitle = pane.title },
        sheetState = state,
        sheetMaxWidth = SheetMaxWidth,
        sheetGesturesEnabled = dismissible,
        shape = SheetShape,
        // The Material container stays invisible: SheetSurface draws the colour, corners and handle.
        containerColor = Color.Transparent,
        contentColor = MaterialTheme.colorScheme.onSurface,
        tonalElevation = 0.dp,
        scrimColor = sheetScrim(),
        dragHandle = null,
        // The top only: Material pads outside our surface, so the bottom inset has to be padded inside it.
        contentWindowInsets = { WindowInsets.safeDrawing.only(WindowInsetsSides.Top) },
        properties = ModalBottomSheetProperties(
            securePolicy = SecureFlagPolicy.Inherit,
            shouldDismissOnBackPress = dismissible,
            shouldDismissOnClickOutside = dismissible,
        ),
    ) {
        val keyboard = LocalSoftwareKeyboardController.current
        val leaving by remember(state) { derivedStateOf { state.targetValue == SheetValue.Hidden } }
        LaunchedEffect(leaving) { if (leaving) keyboard?.hide() }
        CompositionLocalProvider(LocalSheetClose provides close, LocalSheetPane provides pane) {
            key(opening) {
                SheetSurface(
                    Modifier.fillBelow(surface).then(if (run.closing) SwallowTouches else Modifier),
                    onClose = if (dismissible) close else null,
                    content = content,
                )
            }
        }
    }
}

/** Hides the sheet to the end, also when a drag or another animation interrupts it on the way. */
@OptIn(ExperimentalMaterial3Api::class)
private suspend fun SheetState.hideFully() {
    while (isVisible || targetValue != SheetValue.Hidden || isAnimationRunning) {
        try {
            hide()
        } catch (_: CancellationException) {
            currentCoroutineContext().ensureActive() // the caller itself was cancelled: stop
        }
        withFrameNanos {}
    }
}

/**
 * Continues the sheet's colour under its bottom edge, where the opening spring's overshoot and the back gesture lift
 * the content off the edge of the screen. Material's container clips what is not needed.
 */
private fun Modifier.fillBelow(color: Color): Modifier =
    drawBehind { drawRect(color, topLeft = Offset(0f, size.height - 1f), size = size) }

/** Takes every touch before the content does: a second tap on a sliding sheet must not repeat its action. */
private val SwallowTouches = Modifier.pointerInput(Unit) {
    awaitPointerEventScope {
        while (true) {
            awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
        }
    }
}

/**
 * Closes the enclosing [CcBottomSheet] the animated way (it slides down, then its `onDismiss` runs), for content that
 * finishes on its own (a success view's "Done"). Null outside a modal sheet ([SheetPreview]); fall back to the
 * caller's own dismiss then.
 */
val LocalSheetClose = staticCompositionLocalOf<(() -> Unit)?> { null }

/**
 * The chrome every bottom sheet shares: a card-coloured panel with 16dp top corners and the one drag handle, centred
 * above [content]. The panel reaches the bottom edge of the screen; its content stays above the navigation bar and the
 * keyboard, so content needs no insets of its own. [CcBottomSheet] draws its sheets with it; previews and screenshots
 * use it through [SheetPreview], because a modal sheet's own window cannot be captured. [onClose] makes the handle a
 * "Close sheet" button.
 */
@Composable
fun SheetSurface(modifier: Modifier = Modifier, onClose: (() -> Unit)? = null, content: @Composable ColumnScope.() -> Unit) {
    val reduce = LocalReduceMotion.current
    // Each opening is its own entrance burst: title, body and actions rise in, staggered, as the sheet arrives.
    val entrance = remember(reduce) { EntranceState(enabled = !reduce) }
    CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurface, LocalEntrance provides entrance) {
        Column(
            modifier
                .fillMaxWidth()
                .raisedSurface(shape = SheetShape)
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom)),
        ) {
            SheetHandle(onClose)
            content()
        }
    }
}

/**
 * The drag handle: a 40x4dp pill centred on a full-width strip. With [onClose] the strip is a button that closes the
 * sheet, for touch and for TalkBack; without it the pill is decoration.
 */
@Composable
private fun SheetHandle(onClose: (() -> Unit)?) {
    val source = remember { MutableInteractionSource() }
    val button = if (onClose == null) Modifier else Modifier
        .clickable(interactionSource = source, indication = null, role = Role.Button, onClick = onClose)
        .semantics {
            contentDescription = "Close sheet"
            dismiss { onClose(); true }
        }
    Box(Modifier.fillMaxWidth().then(button).padding(top = Spacing.md, bottom = Spacing.sm), contentAlignment = Alignment.Center) {
        Box(
            Modifier
                .size(width = HandleWidth, height = HandleHeight)
                .indication(source, LocalIndication.current)
                .clip(HandleShape)
                .background(MaterialTheme.colorScheme.outline.copy(alpha = 0.5f)),
        )
    }
}

/**
 * A sheet drawn in place, for previews, screenshots and the gallery: [behind] (a screen, or nothing), the sheet scrim
 * over it, and [SheetSurface] at the bottom with [content]. Looks exactly like [CcBottomSheet] fully open.
 */
@Composable
fun SheetPreview(modifier: Modifier = Modifier, behind: (@Composable () -> Unit)? = null, content: @Composable ColumnScope.() -> Unit) {
    Box(modifier.fillMaxSize()) {
        behind?.invoke()
        Box(Modifier.matchParentSize().background(sheetScrim()))
        SheetSurface(Modifier.align(Alignment.BottomCenter).padding(top = InPlaceTopGap).widthIn(max = SheetMaxWidth), content = content)
    }
}

/**
 * The inside of a sheet: title, optional supporting text, scrolling body, and a bottom action area that stays put
 * above the navigation bar and the keyboard ([SheetSurface] pads both). A hairline marks the top of the actions only while body content is scrolled under them
 * (as [ScreenScaffold] marks its bottom bar), so at large font sizes the last line does not look cut off for no reason.
 */
@Composable
fun SheetContent(
    title: String,
    modifier: Modifier = Modifier,
    supporting: String? = null,
    actions: (@Composable () -> Unit)? = null,
    body: @Composable ColumnScope.() -> Unit,
) {
    val scroll = rememberScrollState()
    Column(modifier.fillMaxWidth()) {
        Column(
            Modifier.weight(1f, fill = false).verticalScroll(scroll).padding(horizontal = Spacing.xl).padding(top = Spacing.xs, bottom = Spacing.md),
            verticalArrangement = Arrangement.spacedBy(Spacing.md),
        ) {
            Column(Modifier.entrance(), verticalArrangement = Arrangement.spacedBy(Spacing.sm)) { SheetTitle(title, supporting) }
            Spacer(Modifier.height(Spacing.xs))
            Column(Modifier.entrance(), verticalArrangement = Arrangement.spacedBy(Spacing.md)) { body() }
        }
        if (actions != null) {
            // Read in the draw phase only, so scrolling does not recompose the sheet.
            Hairline(Modifier.graphicsLayer { alpha = if (scroll.canScrollForward) 1f else 0f })
            Column(Modifier.entrance().fillMaxWidth().padding(horizontal = Spacing.xl, vertical = Spacing.lg), verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                actions()
            }
        } else {
            Spacer(Modifier.height(Spacing.md)) // with the body's bottom padding, 24dp above the navigation bar
        }
    }
}

/**
 * A sheet's title (a heading for TalkBack, and the name it announces for the open sheet) and its optional supporting
 * line; shared by every sheet layout.
 */
@Composable
internal fun SheetTitle(title: String, supporting: String?) {
    val pane = LocalSheetPane.current
    LaunchedEffect(title, pane) { pane?.title = title }
    Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineSmall, color = MaterialTheme.colorScheme.onSurface)
    supporting?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
}

/**
 * The payment a sheet is about, on a surface-2 tile: its [leading] tile, the amount, who was paid ([payee], when the title does not say it), and how and when.
 */
@Composable
internal fun SheetSubject(amount: String, caption: String, credit: Boolean = false, payee: String? = null, leading: @Composable () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(TileShape).background(MaterialTheme.colorScheme.surfaceContainer)
            .semantics(mergeDescendants = true) {}
            .padding(horizontal = Spacing.lg, vertical = Spacing.md),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        leading()
        Spacer(Modifier.width(Spacing.md))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Spacing.xxs)) {
            MoneyText(amount, tone = if (credit) AmountTone.Credit else AmountTone.Default)
            payee?.let { Text("Paid to $it", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface) }
            Text(caption, style = MaterialTheme.typography.bodySmall, color = CcTheme.colors.inkFaint)
        }
    }
}

/** A placeholder in scrubbed text, such as `{AMT}` or `{AMT:2}`. Compiled once. */
private val ScrubPlaceholder = Regex("""\{[A-Z0-9_]+(?::[^}]*)?\}""")

/**
 * Text exactly as it would leave the phone (ui-design.md "Scrubbed text", D42): monospace on a container,
 * placeholders such as `{AMT}` highlighted so the user sees what was replaced. Selectable.
 */
@Composable
fun ScrubbedText(text: String, modifier: Modifier = Modifier) {
    val accentBg = MaterialTheme.colorScheme.primaryContainer
    val accentFg = MaterialTheme.colorScheme.onPrimaryContainer
    val annotated = remember(text, accentBg, accentFg) {
        buildAnnotatedString {
            var i = 0
            ScrubPlaceholder.findAll(text).forEach { m ->
                append(text.substring(i, m.range.first))
                withStyle(SpanStyle(background = accentBg, color = accentFg, fontWeight = FontWeight.Medium)) { append(m.value) }
                i = m.range.last + 1
            }
            append(text.substring(i))
        }
    }
    SelectionContainer(modifier.fillMaxWidth().clip(RoundedCornerShape(Radii.md)).background(MaterialTheme.colorScheme.surfaceContainer)) {
        Text(
            annotated,
            Modifier.padding(Spacing.lg),
            style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace, lineHeight = MaterialTheme.typography.bodyMedium.lineHeight * 1.1f),
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}

/** State of one setup step (onboarding, sync). */
enum class StepStatus { Todo, Running, Done, Failed, Skipped }

/**
 * One step of a progress list (ui-design.md "Steps"): status glyph, label, detail, and a bar while running with a
 * known fraction.
 */
@Composable
fun StepRow(label: String, status: StepStatus, modifier: Modifier = Modifier, detail: String? = null, fraction: Float? = null) {
    Row(modifier.fillMaxWidth().semantics(mergeDescendants = true) {}.padding(vertical = Spacing.sm), verticalAlignment = Alignment.Top) {
        Box(Modifier.size(24.dp), contentAlignment = Alignment.Center) {
            when (status) {
                StepStatus.Done -> Icon(CcIcons.CheckCircle, "Done", Modifier.size(Sizes.icon), tint = CcTheme.colors.positive)
                StepStatus.Failed -> Icon(CcIcons.Alert, "Failed", Modifier.size(Sizes.icon), tint = MaterialTheme.colorScheme.error)
                StepStatus.Running -> Spinner(Modifier.size(18.dp), color = MaterialTheme.colorScheme.primary)
                StepStatus.Todo, StepStatus.Skipped -> Box(
                    Modifier.size(10.dp).clip(RoundedCornerShape(Radii.xs)).background(MaterialTheme.colorScheme.outline.copy(alpha = 0.4f)),
                )
            }
        }
        Spacer(Modifier.width(Spacing.md))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
            Text(
                label,
                style = MaterialTheme.typography.bodyLarge,
                color = if (status == StepStatus.Todo || status == StepStatus.Skipped) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
            )
            detail?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            if (status == StepStatus.Running && fraction != null) ProgressBar(fraction, Modifier.padding(top = Spacing.xs), height = 4.dp)
        }
    }
}
