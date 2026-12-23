package dev.thecodepapaya.cardmaxxing.ui.design

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.LaunchedEffect
import dev.thecodepapaya.cardmaxxing.theme.LocalReduceMotion
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import dev.thecodepapaya.cardmaxxing.theme.CcTheme
import dev.thecodepapaya.cardmaxxing.theme.Radii
import dev.thecodepapaya.cardmaxxing.theme.Sizes
import dev.thecodepapaya.cardmaxxing.theme.Spacing
import kotlinx.coroutines.launch

private val SheetShape = RoundedCornerShape(topStart = Radii.xl, topEnd = Radii.xl)
private val HandleShape = RoundedCornerShape(Radii.xs)
private val HandleWidth = 40.dp
private val HandleHeight = 4.dp

/** Space a sheet drawn in place ([SheetPreview]) leaves above it, as a modal sheet stops below the status bar. */
private val InPlaceTopGap = Spacing.xxxl

/** The scrim behind every sheet (ui-design.md "Surfaces"): 36% in light, 70% in dark. */
@Composable
private fun sheetScrim() = MaterialTheme.colorScheme.scrim.copy(alpha = CcTheme.colors.scrimAlpha)

/**
 * Modal bottom sheet (ui-design.md "Bottom sheet"): skips the half-expanded state; replaces dialogs for choices and
 * confirmations. The whole look (card colour, 28dp top corners, drag handle) comes from [SheetSurface], so a sheet on
 * a phone and one drawn in place by [SheetPreview] are identical. Put [SheetContent] or [PickerSheetContent] inside.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CcBottomSheet(onDismiss: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    val state = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = state,
        shape = SheetShape,
        // The Material container stays invisible: SheetSurface draws the colour, corners and handle.
        containerColor = Color.Transparent,
        contentColor = MaterialTheme.colorScheme.onSurface,
        tonalElevation = 0.dp,
        scrimColor = sheetScrim(),
        dragHandle = null,
    ) {
        val haptics = rememberHaptics()
        LaunchedEffect(Unit) { haptics.tap() }
        val close: () -> Unit = { scope.launch { state.hide() }.invokeOnCompletion { if (!state.isVisible) onDismiss() } }
        CompositionLocalProvider(LocalSheetClose provides close) { SheetSurface(onClose = close, content = content) }
    }
}

/**
 * Closes the enclosing [CcBottomSheet] the animated way (it slides down, then its `onDismiss` runs), for content that
 * finishes on its own (a success view's "Done"). Removing the sheet from composition instead makes it vanish in one
 * frame. Null outside a modal sheet ([SheetPreview]); fall back to the caller's own dismiss then.
 */
val LocalSheetClose = androidx.compose.runtime.staticCompositionLocalOf<(() -> Unit)?> { null }

/**
 * The chrome every bottom sheet shares: a card-coloured panel with 28dp top corners and the one drag handle, centred
 * above [content]. [CcBottomSheet] draws its sheets with it; previews and screenshots use it through [SheetPreview],
 * because a modal sheet's own window cannot be captured. [onClose] makes the handle a TalkBack "close" action.
 */
@Composable
fun SheetSurface(modifier: Modifier = Modifier, onClose: (() -> Unit)? = null, content: @Composable ColumnScope.() -> Unit) {
    val reduce = LocalReduceMotion.current
    // Each opening is its own entrance burst: title, body and actions rise in, staggered, as the sheet arrives.
    val entrance = remember(reduce) { EntranceState(enabled = !reduce) }
    CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurface, LocalEntrance provides entrance) {
        Column(modifier.fillMaxWidth().raisedSurface(shape = SheetShape)) {
            SheetHandle(onClose, Modifier.align(Alignment.CenterHorizontally))
            content()
        }
    }
}

/** The drag handle: a 36x4dp pill centred on a full-width strip, which is what TalkBack focuses. */
@Composable
private fun SheetHandle(onClose: (() -> Unit)?, modifier: Modifier = Modifier) {
    Box(
        modifier
            .fillMaxWidth()
            .padding(top = Spacing.md, bottom = Spacing.sm)
            .semantics {
                contentDescription = "Drag handle"
                if (onClose != null) onClick(label = "Close sheet") { onClose(); true }
            },
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.size(width = HandleWidth, height = HandleHeight).clip(HandleShape).background(MaterialTheme.colorScheme.outline.copy(alpha = 0.5f)))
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
        SheetSurface(Modifier.align(Alignment.BottomCenter).padding(top = InPlaceTopGap), content = content)
    }
}

/**
 * The inside of a sheet: title, optional supporting text, scrolling body, and a bottom action area that stays put
 * above the navigation bar. A hairline marks the top of the actions only while body content is scrolled under them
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
    Column(modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.navigationBars)) {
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

/** A sheet's title (a heading for TalkBack) and its optional supporting line; shared by every sheet layout. */
@Composable
internal fun SheetTitle(title: String, supporting: String?) {
    Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineSmall, color = MaterialTheme.colorScheme.onSurface)
    supporting?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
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
