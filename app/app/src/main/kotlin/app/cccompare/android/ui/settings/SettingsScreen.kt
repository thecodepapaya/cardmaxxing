package app.cccompare.android.ui.settings

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.Icon
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Density
import app.cccompare.android.theme.LocalReduceMotion
import app.cccompare.android.theme.Motion
import app.cccompare.android.theme.Sizes
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import app.cccompare.android.theme.CcTheme
import app.cccompare.android.theme.Spacing
import app.cccompare.android.ui.design.ActionRow
import app.cccompare.android.ui.design.CardGlyph
import app.cccompare.android.ui.design.CcBottomSheet
import app.cccompare.android.ui.design.CcCard
import app.cccompare.android.ui.design.CcIcons
import app.cccompare.android.ui.design.Hairline
import app.cccompare.android.ui.design.IconTile
import app.cccompare.android.ui.design.InlineEmpty
import app.cccompare.android.ui.design.KeyValueRow
import app.cccompare.android.ui.design.ListRow
import app.cccompare.android.ui.design.NoteRow
import app.cccompare.android.ui.design.PreviewSurface
import app.cccompare.android.ui.design.PrimaryButton
import app.cccompare.android.ui.design.ProgressBar
import app.cccompare.android.ui.design.ScreenScaffold
import app.cccompare.android.ui.design.SecondaryButton
import app.cccompare.android.ui.design.SheetContent
import app.cccompare.android.ui.design.SkeletonLine
import app.cccompare.android.ui.design.RowPadding
import app.cccompare.android.ui.design.skeleton
import app.cccompare.android.ui.design.StackedValue
import app.cccompare.android.ui.design.TextAction
import app.cccompare.android.ui.design.Tone
import app.cccompare.android.ui.design.gutter
import app.cccompare.android.ui.design.sectionHeader
import app.cccompare.android.ui.source.LocalUiEnv
import app.cccompare.android.ui.source.envFactory
import app.cccompare.core.model.InstrumentId
import app.cccompare.core.ports.LlmAvailability

@Composable
fun SettingsRoute(onOpenReview: () -> Unit = {}) {
    val env = LocalUiEnv.current
    val vm: SettingsViewModel = viewModel(factory = envFactory(env) { SettingsViewModel(it) })
    val state by vm.state.collectAsStateWithLifecycle()
    SettingsScreen(state, vm::setAdvanced, vm::setOverride, vm::syncNow, vm::refreshLlm, onOpenReview)
}

/** Parses the override field: a day 1..31, or blank for "use the estimate". Anything else is invalid (Result.failure). */
fun parseOverride(text: String): Result<Int?> {
    val t = text.trim()
    if (t.isEmpty()) return Result.success(null)
    val n = t.toIntOrNull() ?: return Result.failure(IllegalArgumentException("Enter a day from 1 to 31"))
    return if (n in 1..31) Result.success(n) else Result.failure(IllegalArgumentException("Enter a day from 1 to 31"))
}

/**
 * Settings (ui-design.md). What the eye lands on first is the user's data: what is waiting for review, with the promise
 * that messages stay on the phone set as a caption beneath it. Then the health of the catalog and format updates, then
 * one disclosure row (a chevron, not a switch: it changes what is shown, not how the app behaves) that reveals the
 * advanced settings: billing cycles with their confidence (the only place it appears, D23) and manual override,
 * sync versions, and the on-device model.
 */
@Composable
fun SettingsScreen(
    state: SettingsUiState,
    onAdvanced: (Boolean) -> Unit = {},
    onOverride: (InstrumentId, Int?) -> Unit = { _, _ -> },
    onSyncNow: () -> Unit = {},
    onRefreshLlm: () -> Unit = {},
    onOpenReview: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    var editingId by rememberSaveable { mutableStateOf<String?>(null) }

    ScreenScaffold(title = "Settings", modifier = modifier) {
        if (state.loading) {
            item(key = "loading", contentType = "loading") { SettingsSkeleton() }
            return@ScreenScaffold
        }

        sectionHeader("data", "Your data")
        item(key = "data", contentType = "card") {
            DataCard(state.reviewCount, onOpenReview, Modifier.animateItem().gutter())
        }
        item(key = "privacy-note", contentType = "caption") { PrivacyNote(Modifier.animateItem().gutter()) }

        state.sync?.let { sync ->
            sectionHeader("updates", "Updates")
            item(key = "updates", contentType = "card") { UpdatesCard(sync, onSyncNow, Modifier.animateItem().gutter()) }
        }

        item(key = "advanced-toggle", contentType = "card") {
            CcCard(
                Modifier.animateItem().gutter().padding(top = Spacing.xl),
                contentPadding = PaddingValues(vertical = Spacing.xs),
                spacing = 0.dp,
            ) {
                DisclosureRow(
                    title = "Advanced settings",
                    supporting = "Billing cycles, sync versions and the on-device model",
                    expanded = state.showAdvanced,
                    onToggle = { onAdvanced(!state.showAdvanced) },
                )
            }
        }

        if (state.showAdvanced) advancedItems(state, onOverride, onRefreshLlm, onEdit = { editingId = it.instrumentId.value })
    }

    val editing = remember(editingId, state.cycles) { editingId?.let { id -> state.cycles.firstOrNull { it.instrumentId.value == id } } }
    if (editing != null) {
        CcBottomSheet(onDismiss = { editingId = null }) {
            StatementDaySheet(
                row = editing,
                onSave = { day -> onOverride(editing.instrumentId, day); editingId = null },
                onUseEstimate = { onOverride(editing.instrumentId, null); editingId = null },
            )
        }
    }
}

private fun LazyListScope.advancedItems(
    state: SettingsUiState,
    onOverride: (InstrumentId, Int?) -> Unit,
    onRefreshLlm: () -> Unit,
    onEdit: (CycleRow) -> Unit,
) {
    sectionHeader("cycles", "Billing cycles")
    item(key = "cycles-intro", contentType = "intro") {
        Text(
            "How sure the app is of each card's statement day. If one looks wrong, set it yourself.",
            Modifier.animateItem().gutter().padding(bottom = Spacing.md),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    if (state.cycles.isEmpty()) {
        item(key = "cycles-empty", contentType = "empty") {
            InlineEmpty(
                "Each credit card the app finds in your SMS gets its billing cycle here.",
                Modifier.animateItem().gutter(),
            )
        }
    }
    items(state.cycles, key = { "cycle-${it.instrumentId.value}" }, contentType = { "cycle" }) { c ->
        CycleCard(
            c,
            onEdit = { onEdit(c) },
            onUseEstimate = { onOverride(c.instrumentId, null) },
            modifier = Modifier.animateItem().gutter().padding(bottom = Spacing.md),
        )
    }

    state.sync?.let { sync ->
        sectionHeader("versions", "Sync versions")
        item(key = "versions", contentType = "card") {
            CcCard(Modifier.animateItem().gutter()) {
                KeyValueRow("SMS formats", sync.templates)
                KeyValueRow("Card catalog", sync.catalog)
            }
        }
    }

    sectionHeader("llm", "On-device model")
    item(key = "llm", contentType = "card") { LlmCard(state.llmRow, onRefreshLlm, Modifier.animateItem().gutter()) }
}

// ----- Sections --------------------------------------------------------------------------------------------------------

/** Inset that lines a divider up with the text column of rows that have a 40dp leading tile. */
private val TileInset = Spacing.lg + 40.dp + Spacing.md

@Composable
private fun DataCard(reviewCount: Int, onOpenReview: () -> Unit, modifier: Modifier = Modifier) {
    CcCard(modifier, contentPadding = PaddingValues(vertical = Spacing.xs), spacing = 0.dp) {
        ListRow(
            headline = "Messages to review",
            supporting = reviewSupporting(reviewCount),
            leading = { IconTile(CcIcons.Review, tone = if (reviewCount > 0) Tone.Accent else Tone.Neutral) },
            showChevron = true,
            onClick = onOpenReview,
            onClickLabel = "Open review",
        )
    }
}

/** The count lives in the supporting line, so the headline keeps the full row width at large font scales. */
internal fun reviewSupporting(count: Int): String = when (count) {
    0 -> "Nothing waiting"
    1 -> "1 waiting · you decide what gets sent"
    else -> "$count waiting · you decide what gets sent"
}

/**
 * The on-device promise, set as a caption under the data card rather than a row: it is a statement, not a control,
 * so it has no tile, no tint and no touch target.
 */
@Composable
private fun PrivacyNote(modifier: Modifier = Modifier) {
    Row(
        modifier.fillMaxWidth().padding(start = Spacing.lg, end = Spacing.lg, top = Spacing.sm).semantics(mergeDescendants = true) {},
        verticalAlignment = Alignment.Top,
    ) {
        Icon(
            CcIcons.Lock,
            contentDescription = null,
            Modifier.padding(top = 2.dp).size(14.dp),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.width(Spacing.sm))
        Text(
            buildAnnotatedString {
                withStyle(SpanStyle(color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.Medium)) { append("Stored only on this phone, encrypted. ") }
                append("Only the scrubbed text of a message the app can't read is ever sent, and only after you see it.")
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/**
 * Shows or hides a section in place. A chevron, not a switch: nothing about the app changes, only what is on screen.
 * TalkBack hears a button with an "Expanded" or "Collapsed" state.
 */
@Composable
private fun DisclosureRow(title: String, supporting: String, expanded: Boolean, onToggle: () -> Unit, modifier: Modifier = Modifier) {
    val rotation by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        animationSpec = if (LocalReduceMotion.current) snap() else Motion.standard(Motion.MEDIUM),
        label = "chevron",
    )
    Row(
        modifier
            .fillMaxWidth()
            .clickable(onClickLabel = if (expanded) "Hide advanced settings" else "Show advanced settings", role = Role.Button, onClick = onToggle)
            .semantics(mergeDescendants = true) { stateDescription = if (expanded) "Expanded" else "Collapsed" }
            .heightIn(min = Sizes.rowTwoLine)
            .padding(RowPadding),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface)
            Text(supporting, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.width(Spacing.md))
        Icon(
            CcIcons.ChevronDown,
            contentDescription = null,
            Modifier.size(20.dp).graphicsLayer { rotationZ = rotation },
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun UpdatesCard(sync: SyncRow, onSyncNow: () -> Unit, modifier: Modifier = Modifier) {
    val (icon, tone) = when (sync.health) {
        SyncHealth.UpToDate -> CcIcons.CheckCircle to Tone.Positive
        SyncHealth.Checking -> CcIcons.Refresh to Tone.Accent
        SyncHealth.Failed -> CcIcons.Alert to Tone.Negative
        SyncHealth.NoCatalog -> CcIcons.Alert to Tone.Warning
        SyncHealth.NeverChecked -> CcIcons.Info to Tone.Neutral
    }
    CcCard(modifier, contentPadding = PaddingValues(vertical = Spacing.xs), spacing = 0.dp) {
        NoteRow(
            title = sync.headline,
            body = sync.detail,
            caption = sync.lastSync,
            leading = { IconTile(icon, tone = tone) },
        )
        Hairline(Modifier.padding(start = TileInset, end = Spacing.lg))
        ActionRow(
            label = if (sync.health == SyncHealth.Failed) "Try again" else "Check for updates",
            icon = CcIcons.Refresh,
            onClick = onSyncNow,
            busy = sync.running,
            busyLabel = "Checking…",
        )
    }
}

@Composable
private fun CycleCard(c: CycleRow, onEdit: () -> Unit, onUseEstimate: () -> Unit, modifier: Modifier = Modifier) {
    val userSet = c.confidenceLevel == ConfidenceLevel.UserSet
    val noData = c.confidenceLevel == ConfidenceLevel.NoData
    val barTone = when (c.confidenceLevel) {
        ConfidenceLevel.High -> Tone.Positive
        ConfidenceLevel.Medium -> Tone.Accent
        else -> Tone.Warning
    }
    // The text actions at the bottom bring their own 48dp touch height, so the card's bottom padding is trimmed to match the top.
    CcCard(modifier, contentPadding = PaddingValues(start = Spacing.lg, end = Spacing.lg, top = Spacing.lg, bottom = Spacing.xs), spacing = Spacing.md) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            CycleGlyph(c)
            Spacer(Modifier.width(Spacing.md))
            Text(
                c.cardName,
                Modifier.weight(1f),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }

        Row(Modifier.padding(top = Spacing.xs), horizontalArrangement = Arrangement.spacedBy(Spacing.lg)) {
            StackedValue("Statement day", c.statementDayShort, Modifier.weight(1f))
            when {
                userSet -> StackedValue("Source", "Set by you", Modifier.weight(1f))
                noData -> StackedValue("Confidence", "None yet", Modifier.weight(1f), valueColor = CcTheme.colors.warning)
                c.confidenceLevel == ConfidenceLevel.Low -> StackedValue("Confidence", "${c.confidence} · Low", Modifier.weight(1f), valueColor = CcTheme.colors.warning)
                else -> StackedValue("Confidence", c.confidence, Modifier.weight(1f))
            }
        }
        if (noData) {
            Text(c.evidence, style = MaterialTheme.typography.bodySmall, color = CcTheme.colors.inkFaint)
        } else if (!userSet) {
            Column(verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                ProgressBar(c.confidenceFraction, tone = barTone)
                Text(
                    "${c.evidence} · ${c.method}",
                    style = MaterialTheme.typography.bodySmall,
                    color = CcTheme.colors.inkFaint,
                )
            }
        } else {
            Text(
                "Your day is used instead of the estimate.",
                style = MaterialTheme.typography.bodySmall,
                color = CcTheme.colors.inkFaint,
            )
        }

        if (c.nextStatement != null || c.nextDue != null || c.graceDays != null) {
            Hairline(Modifier.padding(vertical = Spacing.xxs))
            c.nextStatement?.let { KeyValueRow("Next statement", it) }
            c.nextDue?.let { KeyValueRow("Next payment due", it) }
            c.graceDays?.let { KeyValueRow("Grace period", it) }
        }

        // Text actions sit flush with the content edge: pull them left by their own inner padding.
        Row(Modifier.offset(x = -Spacing.md), verticalAlignment = Alignment.CenterVertically) {
            TextAction(if (userSet) "Change day" else "Set statement day", onEdit)
            if (userSet) TextAction("Use estimate", onUseEstimate)
        }
    }
}

/**
 * The same glyph rule as the Cards screen: a card with a catalog product gets its coloured face, one still waiting
 * for a product gets the uncoloured outline. The digits keep their size at large font scales (the name beside them
 * carries the number for people who need larger text) and read as "ending 9 0 8 7".
 */
@Composable
private fun CycleGlyph(c: CycleRow) {
    val spoken = Modifier.clearAndSetSemantics { contentDescription = "ending ${c.last4.toCharArray().joinToString(" ")}" }
    val density = LocalDensity.current
    CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 1f)) {
        if (c.mapped) CardGlyph(c.last4, seed = c.instrumentId.value, modifier = spoken) else BlankCardGlyph(c.last4, spoken)
    }
}

/** Card face with no colour: outlined, digits in muted ink. Mirrors the Cards screen's private glyph of the same name. */
@Composable
private fun BlankCardGlyph(last4: String, modifier: Modifier = Modifier) {
    val shape = RoundedCornerShape(6.dp)
    Box(
        modifier
            .size(width = 44.dp, height = 30.dp)
            .clip(shape)
            .background(MaterialTheme.colorScheme.surfaceContainer)
            .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.45f), shape),
        contentAlignment = Alignment.BottomEnd,
    ) {
        Text(
            last4,
            Modifier.padding(end = 5.dp, bottom = 3.dp),
            style = CcTheme.numbers.small.copy(fontSize = MaterialTheme.typography.labelSmall.fontSize, lineHeight = MaterialTheme.typography.labelSmall.fontSize),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Clip,
        )
    }
}

@Composable
private fun LlmCard(llm: LlmRow, onRefresh: () -> Unit, modifier: Modifier = Modifier) {
    val tone = when (llm.availability) {
        LlmAvailability.AVAILABLE -> Tone.Positive
        else -> Tone.Neutral
    }
    CcCard(modifier, contentPadding = PaddingValues(vertical = Spacing.xs), spacing = 0.dp) {
        NoteRow(
            title = llm.headline,
            body = llm.detail,
            leading = { IconTile(CcIcons.Sparkle, tone = tone) },
        )
        Hairline(Modifier.padding(start = TileInset, end = Spacing.lg))
        ActionRow("Check again", CcIcons.Refresh, onRefresh, busy = llm.availability == null, busyLabel = "Checking…")
    }
}

/** The override editor, in a bottom sheet. Blank means "use the estimate". */
@Composable
internal fun StatementDaySheet(row: CycleRow, onSave: (Int?) -> Unit, onUseEstimate: () -> Unit, modifier: Modifier = Modifier) {
    var text by rememberSaveable(row.instrumentId.value) { mutableStateOf(row.overrideDay?.toString().orEmpty()) }
    val parsed = remember(text) { parseOverride(text) }
    SheetContent(
        title = "Statement day",
        supporting = "The day of the month your ${row.cardName} statement is generated. Months shorter than this use their last day.",
        modifier = modifier,
        actions = {
            PrimaryButton("Save", onClick = { onSave(parsed.getOrNull()) }, Modifier.fillMaxWidth(), enabled = parsed.isSuccess)
            if (row.overrideDay != null) SecondaryButton("Use the estimate instead", onUseEstimate, Modifier.fillMaxWidth())
        },
    ) {
        if (row.confidenceLevel != ConfidenceLevel.NoData && row.overrideDay == null) {
            KeyValueRow("Current estimate", "${row.statementDayShort} · ${row.confidence} sure")
        }
        OutlinedTextField(
            value = text,
            onValueChange = { text = it.filter(Char::isDigit).take(2) },
            singleLine = true,
            label = { Text("Day of month") },
            placeholder = { Text("1 to 31") },
            isError = parsed.isFailure,
            supportingText = {
                Text(parsed.exceptionOrNull()?.message ?: if (row.overrideDay == null) "Leave blank to keep the estimate." else "Leave blank to go back to the estimate.")
            },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { if (parsed.isSuccess) onSave(parsed.getOrNull()) }),
            shape = MaterialTheme.shapes.medium,
            textStyle = CcTheme.numbers.row,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

/** Loading: the same blocks as the content, so nothing jumps when data arrives. */
@Composable
private fun SettingsSkeleton() {
    Column(
        Modifier.fillMaxWidth().clearAndSetSemantics { contentDescription = "Loading settings" },
        verticalArrangement = Arrangement.spacedBy(Spacing.sm),
    ) {
        SkeletonLine(0.3f, Modifier.gutter().padding(top = Spacing.lg), height = 16.dp)
        CcCard(Modifier.gutter(), contentPadding = PaddingValues(vertical = Spacing.xs), spacing = 0.dp) {
            SkeletonSettingRow(0.5f, 0.7f)
        }
        SkeletonLine(0.85f, Modifier.gutter().padding(start = Spacing.lg, end = Spacing.lg, top = Spacing.xs), height = 10.dp)
        SkeletonLine(0.6f, Modifier.gutter().padding(start = Spacing.lg, end = Spacing.lg), height = 10.dp)
        SkeletonLine(0.24f, Modifier.gutter().padding(top = Spacing.lg), height = 16.dp)
        CcCard(Modifier.gutter(), contentPadding = PaddingValues(vertical = Spacing.xs), spacing = 0.dp) {
            SkeletonSettingRow(0.4f, 0.3f)
            SkeletonSettingRow(0.45f, null)
        }
        CcCard(Modifier.gutter().padding(top = Spacing.lg), contentPadding = PaddingValues(vertical = Spacing.xs), spacing = 0.dp) {
            SkeletonSettingRow(0.5f, 0.75f)
        }
    }
}

/** Placeholder for a settings row: tile, title line, optional supporting line. No trailing amount, unlike [SkeletonRow]. */
@Composable
private fun SkeletonSettingRow(title: Float, supporting: Float?) {
    Row(Modifier.fillMaxWidth().padding(RowPadding), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(40.dp).skeleton(RoundedCornerShape(12.dp)))
        Spacer(Modifier.width(Spacing.md))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            SkeletonLine(title, height = 14.dp)
            supporting?.let { SkeletonLine(it, height = 10.dp) }
        }
    }
}

@Preview(name = "Settings", widthDp = 360, heightDp = 1800)
@Composable
private fun SettingsPreview() {
    PreviewSurface { SettingsScreen(SettingsPreviewStates.advanced) }
}
