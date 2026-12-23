package dev.thecodepapaya.cardmaxxing.ui.settings

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentId
import dev.thecodepapaya.cardmaxxing.core.ports.LlmAvailability
import dev.thecodepapaya.cardmaxxing.theme.CcTheme
import dev.thecodepapaya.cardmaxxing.theme.LocalReduceMotion
import dev.thecodepapaya.cardmaxxing.theme.LocalThemeController
import dev.thecodepapaya.cardmaxxing.theme.Motion
import dev.thecodepapaya.cardmaxxing.theme.Radii
import dev.thecodepapaya.cardmaxxing.theme.Sizes
import dev.thecodepapaya.cardmaxxing.theme.Spacing
import dev.thecodepapaya.cardmaxxing.theme.ThemeController
import dev.thecodepapaya.cardmaxxing.theme.ThemeMode
import dev.thecodepapaya.cardmaxxing.ui.design.ActionRow
import dev.thecodepapaya.cardmaxxing.ui.design.AnimatedReveal
import dev.thecodepapaya.cardmaxxing.ui.design.CardGlyph
import dev.thecodepapaya.cardmaxxing.ui.design.CardGroup
import dev.thecodepapaya.cardmaxxing.ui.design.CcBottomSheet
import dev.thecodepapaya.cardmaxxing.ui.design.CcCard
import dev.thecodepapaya.cardmaxxing.ui.design.CcIcons
import dev.thecodepapaya.cardmaxxing.ui.design.ContentSwap
import dev.thecodepapaya.cardmaxxing.ui.design.GlyphRowInset
import dev.thecodepapaya.cardmaxxing.ui.design.Hairline
import dev.thecodepapaya.cardmaxxing.ui.design.IconTile
import dev.thecodepapaya.cardmaxxing.ui.design.InlineEmpty
import dev.thecodepapaya.cardmaxxing.ui.design.KeyValueRow
import dev.thecodepapaya.cardmaxxing.ui.design.ListRow
import dev.thecodepapaya.cardmaxxing.ui.design.LocalEntrance
import dev.thecodepapaya.cardmaxxing.ui.design.NoteRow
import dev.thecodepapaya.cardmaxxing.ui.design.PreviewSurface
import dev.thecodepapaya.cardmaxxing.ui.design.PrimaryButton
import dev.thecodepapaya.cardmaxxing.ui.design.ProgressBar
import dev.thecodepapaya.cardmaxxing.ui.design.RowPadding
import dev.thecodepapaya.cardmaxxing.ui.design.ScreenScaffold
import dev.thecodepapaya.cardmaxxing.ui.design.SecondaryButton
import dev.thecodepapaya.cardmaxxing.ui.design.SectionTitle
import dev.thecodepapaya.cardmaxxing.ui.design.SegmentedControl
import dev.thecodepapaya.cardmaxxing.ui.design.SheetContent
import dev.thecodepapaya.cardmaxxing.ui.design.SkeletonLine
import dev.thecodepapaya.cardmaxxing.ui.design.TileRowInset
import dev.thecodepapaya.cardmaxxing.ui.design.Tone
import dev.thecodepapaya.cardmaxxing.ui.design.entrance
import dev.thecodepapaya.cardmaxxing.ui.design.gutter
import dev.thecodepapaya.cardmaxxing.ui.design.rememberHaptics
import dev.thecodepapaya.cardmaxxing.ui.design.sectionHeader
import dev.thecodepapaya.cardmaxxing.ui.design.skeleton
import dev.thecodepapaya.cardmaxxing.ui.source.LocalUiEnv
import dev.thecodepapaya.cardmaxxing.ui.source.envFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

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
 * Settings (ui-design.md "Settings"). Quiet, grouped and fast: Appearance, SMS and privacy, Data and sync, Cards,
 * Advanced, About, each one card of consistent rows. Billing-cycle confidence, sync versions and the on-device model
 * stay behind the Advanced disclosure (D23: confidence appears nowhere else). Opening it springs the section open and
 * reruns the entrance burst for what it reveals, so the confidence bars fill in.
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
    theme: ThemeController = LocalThemeController.current,
) {
    var editingId by rememberSaveable { mutableStateOf<String?>(null) }
    var showLicences by rememberSaveable { mutableStateOf(false) }
    val haptics = rememberHaptics()

    ScreenScaffold(title = "Settings", modifier = modifier) {
        if (state.loading) {
            item(key = "loading", contentType = "loading") { SettingsSkeleton(Modifier.animateItem()) }
            return@ScreenScaffold
        }

        sectionHeader("appearance", "Appearance")
        item(key = "appearance", contentType = "card") { AppearanceCard(theme, Modifier.animateItem().gutter()) }

        sectionHeader("privacy", "SMS and privacy")
        item(key = "privacy", contentType = "card") { PrivacyCard(state.reviewCount, onOpenReview, Modifier.animateItem().gutter()) }

        state.sync?.let { sync ->
            sectionHeader("sync", "Data and sync")
            item(key = "sync", contentType = "card") { SyncCard(sync, onSyncNow, Modifier.animateItem().gutter()) }
        }

        sectionHeader("cards", "Cards")
        item(key = "cards", contentType = "card") {
            CardsCard(state.cycles, onEdit = { editingId = it.instrumentId.value }, Modifier.animateItem().gutter())
        }

        sectionHeader("advanced", "Advanced")
        item(key = "advanced", contentType = "advanced") {
            AdvancedSection(state, onAdvanced, onRefreshLlm, Modifier.animateItem())
        }

        // Below the Advanced reveal: no placement spring, so these follow its height exactly instead of lagging into it.
        item(key = "header-about", contentType = "section-header") { SectionTitle("About", Modifier.animateItem(placementSpec = null)) }
        item(key = "about", contentType = "card") {
            AboutCard(state.about, onLicences = { showLicences = true }, Modifier.animateItem(placementSpec = null).gutter())
        }
    }

    val editing = remember(editingId, state.cycles) { editingId?.let { id -> state.cycles.firstOrNull { it.instrumentId.value == id } } }
    if (editing != null) {
        CcBottomSheet(onDismiss = { editingId = null }) {
            StatementDaySheet(
                row = editing,
                onSave = { day -> onOverride(editing.instrumentId, day); haptics.confirm(); editingId = null },
                onUseEstimate = { onOverride(editing.instrumentId, null); haptics.confirm(); editingId = null },
            )
        }
    }
    if (showLicences) {
        CcBottomSheet(onDismiss = { showLicences = false }) { LicencesSheet(SettingsPresenter.licences) }
    }
}

// ----- Groups ----------------------------------------------------------------------------------------------------------

/** Theme: Dark (default), Light, System. The control's pill slides; the whole app cross-fades (ThemeCrossfade). */
@Composable
private fun AppearanceCard(theme: ThemeController, modifier: Modifier = Modifier) {
    val modes = ThemeMode.entries
    CcCard(modifier) {
        Text("Theme", style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface)
        SegmentedControl(
            options = modes.map { if (it == ThemeMode.System) "System" else it.label },
            selectedIndex = modes.indexOf(theme.mode),
            onSelect = { theme.setMode(modes[it]) },
            description = "Theme",
        )
        ContentSwap(theme.mode, label = "themeCaption") { mode ->
            Text(
                SettingsPresenter.themeCaption(mode),
                Modifier.fillMaxWidth(),
                style = MaterialTheme.typography.bodySmall,
                color = CcTheme.colors.inkFaint,
            )
        }
    }
}

/** What is waiting for review, and the on-device promise beneath it. */
@Composable
private fun PrivacyCard(reviewCount: Int, onOpenReview: () -> Unit, modifier: Modifier = Modifier) {
    CcCard(modifier, contentPadding = PaddingValues(vertical = Spacing.xs), spacing = 0.dp) {
        ListRow(
            headline = "Messages to review",
            supporting = reviewSupporting(reviewCount),
            leading = { IconTile(CcIcons.Review, tone = if (reviewCount > 0) Tone.Accent else Tone.Neutral) },
            showChevron = true,
            onClick = onOpenReview,
            onClickLabel = "Open review",
        )
        Hairline(Modifier.padding(start = TileRowInset, end = Spacing.lg))
        NoteRow(
            title = "Stays on this phone",
            body = "Messages are kept encrypted here. Only the scrubbed text of a message the app can't read is ever sent, and only after you see it.",
            leading = { IconTile(CcIcons.Lock) },
        )
    }
}

/** The count lives in the supporting line, so the headline keeps the full row width at large font scales. */
internal fun reviewSupporting(count: Int): String = when (count) {
    0 -> "Nothing waiting"
    else -> "$count waiting for you"
}

/**
 * Catalog and SMS-format sync. The status cross-fades when it changes (checking → up to date or failed), the action
 * cross-fades to its spinner while it runs, and the result lands with a confirm or reject haptic.
 */
@Composable
private fun SyncCard(sync: SyncRow, onSyncNow: () -> Unit, modifier: Modifier = Modifier) {
    val haptics = rememberHaptics()
    val wasRunning = remember { booleanArrayOf(sync.running) }
    LaunchedEffect(sync.running, sync.health) {
        if (wasRunning[0] && !sync.running) {
            if (sync.health == SyncHealth.Failed) haptics.reject() else haptics.confirm()
        }
        wasRunning[0] = sync.running
    }
    CcCard(modifier, contentPadding = PaddingValues(vertical = Spacing.xs), spacing = 0.dp) {
        // Swap on the whole row, and draw from the swapped value, so icon and words change together.
        ContentSwap(sync.copy(running = false), label = "syncStatus") { shown ->
            val (icon, tone) = when (shown.health) {
                SyncHealth.UpToDate -> CcIcons.CheckCircle to Tone.Positive
                SyncHealth.Checking -> CcIcons.Refresh to Tone.Accent
                SyncHealth.Failed -> CcIcons.Alert to Tone.Negative
                SyncHealth.NoCatalog -> CcIcons.Alert to Tone.Warning
                SyncHealth.NeverChecked -> CcIcons.Info to Tone.Neutral
            }
            NoteRow(title = shown.headline, body = shown.detail, caption = shown.lastSync, leading = { IconTile(icon, tone = tone) })
        }
        Hairline(Modifier.padding(start = TileRowInset, end = Spacing.lg))
        ContentSwap(sync.running to (sync.health == SyncHealth.Failed), label = "syncAction") { (running, failed) ->
            ActionRow(
                label = if (failed) "Try again" else "Check for updates",
                icon = CcIcons.Refresh,
                onClick = { haptics.tap(); onSyncNow() },
                busy = running,
                busyLabel = "Checking…",
            )
        }
    }
}

/** Each credit card's statement day, in words; tap to set it. Estimates say so; confidence figures stay in Advanced. */
@Composable
private fun CardsCard(cycles: List<CycleRow>, onEdit: (CycleRow) -> Unit, modifier: Modifier = Modifier) {
    Column(modifier) {
        if (cycles.isEmpty()) {
            InlineEmpty("Each credit card the app finds in your SMS shows its statement day here.")
            return@Column
        }
        CardGroup(cycles, dividerInset = GlyphRowInset) { c ->
            ListRow(
                headline = c.glyphName,
                supporting = c.summary,
                caption = c.datesLine,
                leading = { CardGlyph(c.last4, c.instrumentId) },
                showChevron = true,
                onClick = { onEdit(c) },
                onClickLabel = "Set statement day",
            )
        }
        Text(
            "Worked out from your bank SMS. Tap a card to set its statement day yourself.",
            Modifier.padding(start = Spacing.lg, end = Spacing.lg, top = Spacing.sm),
            style = MaterialTheme.typography.bodySmall,
            color = CcTheme.colors.inkFaint,
        )
    }
}

/**
 * The Advanced disclosure and what it reveals. The body springs open ([AnimatedReveal]); opening also reopens the
 * screen's entrance burst, so the revealed sections rise in, staggered, and the confidence bars fill from empty.
 */
@Composable
private fun AdvancedSection(state: SettingsUiState, onAdvanced: (Boolean) -> Unit, onRefreshLlm: () -> Unit, modifier: Modifier = Modifier) {
    val entrance = LocalEntrance.current
    Column(modifier.fillMaxWidth()) {
        CcCard(Modifier.gutter(), contentPadding = PaddingValues(vertical = Spacing.xs), spacing = 0.dp) {
            DisclosureRow(
                title = "Diagnostics",
                supporting = "Billing-cycle confidence, sync versions and the on-device model",
                expanded = state.showAdvanced,
                onToggle = {
                    if (!state.showAdvanced) entrance?.reopen()
                    onAdvanced(!state.showAdvanced)
                },
                expandLabel = "Show diagnostics",
                collapseLabel = "Hide diagnostics",
            )
        }
        AnimatedReveal(state.showAdvanced) {
            Column {
                ConfidenceSection(state.cycles, Modifier.entrance())
                state.sync?.let { sync ->
                    Column(Modifier.entrance()) {
                        SectionTitle("Sync versions")
                        CcCard(Modifier.gutter()) {
                            KeyValueRow("SMS formats", sync.templates)
                            KeyValueRow("Card catalog", sync.catalog)
                        }
                    }
                }
                Column(Modifier.entrance()) {
                    SectionTitle("On-device model")
                    LlmCard(state.llmRow, onRefreshLlm, Modifier.gutter())
                }
            }
        }
    }
}

/** How sure the estimator is of each statement day (D23: the only place this appears). */
@Composable
private fun ConfidenceSection(cycles: List<CycleRow>, modifier: Modifier = Modifier) {
    Column(modifier) {
        SectionTitle("Billing-cycle confidence")
        Text(
            "How sure the app is of each statement day.",
            Modifier.gutter().padding(bottom = Spacing.md),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (cycles.isEmpty()) {
            InlineEmpty("Appears once the app has seen a credit card's statement or due-date SMS.", Modifier.gutter())
        } else {
            CardGroup(cycles, Modifier.gutter(), dividerInset = GlyphRowInset) { ConfidenceRow(it) }
        }
    }
}

@Composable
private fun ConfidenceRow(c: CycleRow) {
    val showFigure = c.confidenceLevel in setOf(ConfidenceLevel.High, ConfidenceLevel.Medium, ConfidenceLevel.Low)
    val tone = when (c.confidenceLevel) {
        ConfidenceLevel.High -> Tone.Positive
        ConfidenceLevel.Medium -> Tone.Accent
        else -> Tone.Warning
    }
    Column(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}.heightIn(min = Sizes.rowTwoLine).padding(RowPadding)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            CardGlyph(c.last4, c.instrumentId)
            Spacer(Modifier.width(Spacing.md))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(c.glyphName, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface, maxLines = 2)
                Text(c.confidenceLabel, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (showFigure) {
                Spacer(Modifier.width(Spacing.md))
                Text(
                    c.confidence,
                    style = CcTheme.numbers.row,
                    color = if (c.confidenceLevel == ConfidenceLevel.Low) CcTheme.colors.warning else MaterialTheme.colorScheme.onSurface,
                    softWrap = false,
                )
            }
        }
        Column(Modifier.padding(start = Sizes.cardGlyph + Spacing.md, top = Spacing.sm), verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            if (showFigure) ProgressBar(c.confidenceFraction, tone = tone)
            Text(c.evidenceLine, style = MaterialTheme.typography.bodySmall, color = CcTheme.colors.inkFaint)
        }
    }
}

@Composable
private fun LlmCard(llm: LlmRow, onRefresh: () -> Unit, modifier: Modifier = Modifier) {
    CcCard(modifier, contentPadding = PaddingValues(vertical = Spacing.xs), spacing = 0.dp) {
        ContentSwap(llm, label = "llmStatus") { shown ->
            val shownTone = if (shown.availability == LlmAvailability.AVAILABLE) Tone.Positive else Tone.Neutral
            NoteRow(title = shown.headline, body = shown.detail, leading = { IconTile(CcIcons.Sparkle, tone = shownTone) })
        }
        Hairline(Modifier.padding(start = TileRowInset, end = Spacing.lg))
        ContentSwap(llm.availability == null, label = "llmAction") { busy ->
            ActionRow("Check again", CcIcons.Refresh, onRefresh, busy = busy, busyLabel = "Checking…")
        }
    }
}

/** App name and version, and the open-source licences of what the app bundles. */
@Composable
private fun AboutCard(about: AboutRow, onLicences: () -> Unit, modifier: Modifier = Modifier) {
    CcCard(modifier, contentPadding = PaddingValues(vertical = Spacing.xs), spacing = 0.dp) {
        ListRow(
            headline = about.appName,
            supporting = about.version,
            leading = { IconTile(CcIcons.Cards, tone = Tone.Accent) },
        )
        Hairline(Modifier.padding(start = TileRowInset, end = Spacing.lg))
        ListRow(
            headline = "Open-source licences",
            supporting = "Fonts bundled with the app",
            leading = { IconTile(CcIcons.Info) },
            showChevron = true,
            onClick = onLicences,
            onClickLabel = "Show licences",
        )
    }
}

/**
 * Shows or hides content in place. A chevron, not a switch: nothing about the app changes, only what is on screen.
 * The chevron turns on the standard curve with a toggle haptic; TalkBack hears "Expanded" or "Collapsed".
 */
@Composable
private fun DisclosureRow(
    title: String,
    supporting: String?,
    expanded: Boolean,
    onToggle: () -> Unit,
    expandLabel: String,
    collapseLabel: String,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = RowPadding,
) {
    val haptics = rememberHaptics()
    val rotation by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        animationSpec = if (LocalReduceMotion.current) snap() else Motion.standard(Motion.MEDIUM),
        label = "chevron",
    )
    Row(
        modifier
            .fillMaxWidth()
            .clickable(onClickLabel = if (expanded) collapseLabel else expandLabel, role = Role.Button) { haptics.toggle(!expanded); onToggle() }
            .semantics(mergeDescendants = true) { stateDescription = if (expanded) "Expanded" else "Collapsed" }
            .heightIn(min = if (supporting == null) Sizes.rowMin else Sizes.rowTwoLine)
            .padding(contentPadding),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface)
            supporting?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
        Spacer(Modifier.width(Spacing.md))
        Icon(CcIcons.ChevronDown, contentDescription = null, Modifier.size(20.dp).graphicsLayer { rotationZ = rotation }, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

// ----- Sheets ----------------------------------------------------------------------------------------------------------

/** Reads a licence text from the app's assets, off the main thread. */
private suspend fun readAsset(context: android.content.Context, path: String): String =
    withContext(Dispatchers.IO) { context.assets.open(path).bufferedReader().use { it.readText() } }

/**
 * The bundled fonts' licences: one disclosure row per font; opening one springs its full licence text open (read from
 * assets/licenses/fonts/ when first shown). [readText] is replaceable for screenshots.
 */
@Composable
internal fun LicencesSheet(
    licences: List<LicenceRow>,
    modifier: Modifier = Modifier,
    initiallyOpen: String? = null,
    readText: (suspend (String) -> String)? = null,
) {
    val context = LocalContext.current
    val read: suspend (String) -> String = readText ?: { readAsset(context, it) }
    var open by rememberSaveable { mutableStateOf(initiallyOpen) }
    SheetContent(
        title = "Open-source licences",
        supporting = "${SettingsPresenter.APP_NAME} bundles these fonts under the SIL Open Font License 1.1.",
        modifier = modifier,
    ) {
        Column(Modifier.fillMaxWidth()) {
            licences.forEachIndexed { i, l ->
                if (i > 0) Hairline()
                DisclosureRow(
                    title = l.name,
                    supporting = l.summary,
                    expanded = open == l.id,
                    onToggle = { open = if (open == l.id) null else l.id },
                    expandLabel = "Show the ${l.name} licence",
                    collapseLabel = "Hide the ${l.name} licence",
                    contentPadding = PaddingValues(vertical = Spacing.md),
                )
                AnimatedReveal(open == l.id) { LicenceText(l.assetPath, read) }
            }
        }
    }
}

@Composable
private fun LicenceText(path: String, read: suspend (String) -> String) {
    val text by produceState<String?>(null, path) { value = runCatching { read(path) }.getOrElse { "The licence text could not be read." } }
    Box(
        Modifier.fillMaxWidth().padding(bottom = Spacing.md)
            .background(MaterialTheme.colorScheme.surfaceContainer, RoundedCornerShape(Radii.md))
            .padding(Spacing.md),
    ) {
        ContentSwap(text, label = "licence") { t ->
            if (t == null) {
                Column(verticalArrangement = Arrangement.spacedBy(Spacing.sm)) { repeat(4) { SkeletonLine(0.9f - it * 0.15f, height = 10.dp) } }
            } else {
                Text(t.trim(), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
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

/** Loading: the same groups as the content, so nothing jumps when data arrives; it fades out as content rises in. */
@Composable
private fun SettingsSkeleton(modifier: Modifier = Modifier) {
    Column(
        modifier.fillMaxWidth().clearAndSetSemantics { contentDescription = "Loading settings" },
        verticalArrangement = Arrangement.spacedBy(Spacing.sm),
    ) {
        SkeletonLine(0.3f, Modifier.gutter().padding(top = Spacing.xl), height = 12.dp)
        CcCard(Modifier.gutter()) {
            SkeletonLine(0.25f, height = 14.dp)
            Box(Modifier.fillMaxWidth().heightIn(min = Sizes.touch).skeleton(RoundedCornerShape(50)))
        }
        SkeletonLine(0.36f, Modifier.gutter().padding(top = Spacing.xl), height = 12.dp)
        CcCard(Modifier.gutter(), contentPadding = PaddingValues(vertical = Spacing.xs), spacing = 0.dp) {
            SkeletonSettingRow(0.5f, 0.3f)
            SkeletonSettingRow(0.4f, 0.8f)
        }
        SkeletonLine(0.3f, Modifier.gutter().padding(top = Spacing.xl), height = 12.dp)
        CcCard(Modifier.gutter(), contentPadding = PaddingValues(vertical = Spacing.xs), spacing = 0.dp) {
            SkeletonSettingRow(0.35f, 0.45f)
            SkeletonSettingRow(0.45f, null)
        }
    }
}

/** Placeholder for a settings row: tile, title line, optional supporting line. */
@Composable
private fun SkeletonSettingRow(title: Float, supporting: Float?) {
    Row(Modifier.fillMaxWidth().heightIn(min = Sizes.rowTwoLine).padding(RowPadding), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(Sizes.leading).skeleton(RoundedCornerShape(Sizes.leading * 0.32f)))
        Spacer(Modifier.width(Spacing.md))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            SkeletonLine(title, height = 14.dp)
            supporting?.let { SkeletonLine(it, height = 10.dp) }
        }
    }
}

@Preview(name = "Settings", widthDp = 360, heightDp = 2000)
@Composable
private fun SettingsPreview() {
    PreviewSurface { SettingsScreen(SettingsPreviewStates.advanced) }
}
