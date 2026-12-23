package app.cccompare.android.ui.design

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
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
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import app.cccompare.android.theme.CcTheme
import app.cccompare.android.theme.Radii
import app.cccompare.android.theme.Spacing

private val SheetShape = RoundedCornerShape(topStart = Radii.xl, topEnd = Radii.xl)

/**
 * Modal bottom sheet (ui-design.md "Bottom sheet"): card colour, 28dp top corners, slim handle, skip the half-expanded
 * state. Use instead of dialogs for choices and confirmations. Content goes through [SheetContent].
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CcBottomSheet(onDismiss: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    val state = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = state,
        shape = SheetShape,
        containerColor = CcTheme.colors.card,
        contentColor = MaterialTheme.colorScheme.onSurface,
        tonalElevation = 0.dp,
        scrimColor = MaterialTheme.colorScheme.scrim.copy(alpha = if (CcTheme.colors.isDark) 0.6f else 0.32f),
        dragHandle = { SheetHandle() },
        content = content,
    )
}

@Composable
private fun SheetHandle() {
    Box(Modifier.padding(top = Spacing.md, bottom = Spacing.xs).size(width = 36.dp, height = 4.dp).clip(RoundedCornerShape(2.dp))
        .background(MaterialTheme.colorScheme.outline.copy(alpha = 0.4f)))
}

/**
 * The inside of a sheet: title, optional supporting text, scrolling body, and a bottom action area that stays put
 * above the navigation bar. Also renders on its own (screenshots, previews) inside a card-coloured box.
 */
@Composable
fun SheetContent(
    title: String,
    modifier: Modifier = Modifier,
    supporting: String? = null,
    actions: (@Composable () -> Unit)? = null,
    body: @Composable ColumnScope.() -> Unit,
) {
    Column(modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.navigationBars)) {
        Column(
            Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(horizontal = Spacing.xl).padding(top = Spacing.sm),
            verticalArrangement = Arrangement.spacedBy(Spacing.md),
        ) {
            Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineSmall, color = MaterialTheme.colorScheme.onSurface)
            supporting?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            Spacer(Modifier.height(Spacing.xs))
            body()
        }
        if (actions != null) {
            Column(Modifier.fillMaxWidth().padding(horizontal = Spacing.xl, vertical = Spacing.lg), verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                actions()
            }
        } else {
            Spacer(Modifier.height(Spacing.xl))
        }
    }
}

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
            Regex("""\{[A-Z0-9_]+(?::[^}]*)?\}""").findAll(text).forEach { m ->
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
                StepStatus.Done -> Icon(CcIcons.CheckCircle, "Done", Modifier.size(22.dp), tint = CcTheme.colors.positive)
                StepStatus.Failed -> Icon(CcIcons.Alert, "Failed", Modifier.size(22.dp), tint = MaterialTheme.colorScheme.error)
                StepStatus.Running -> androidx.compose.material3.CircularProgressIndicator(
                    Modifier.size(18.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.primary, trackColor = CcTheme.colors.track,
                )
                StepStatus.Todo, StepStatus.Skipped -> Box(
                    Modifier.size(10.dp).clip(RoundedCornerShape(5.dp)).background(MaterialTheme.colorScheme.outline.copy(alpha = 0.4f)),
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
