package app.cccompare.android.ui.cards

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.heightIn
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Density
import app.cccompare.android.theme.Sizes
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import app.cccompare.android.theme.CcTheme
import app.cccompare.android.theme.Spacing
import app.cccompare.android.ui.design.Banner
import app.cccompare.android.ui.design.CardGlyph
import app.cccompare.android.ui.design.CardGroup
import app.cccompare.android.ui.design.CcCard
import app.cccompare.android.ui.design.CcIcons
import app.cccompare.android.ui.design.EmptyState
import app.cccompare.android.ui.design.ErrorState
import app.cccompare.android.ui.design.IconTile
import app.cccompare.android.ui.design.ListRow
import app.cccompare.android.ui.design.MoneyText
import app.cccompare.android.ui.design.PreviewSurface
import app.cccompare.android.ui.design.ScreenScaffold
import app.cccompare.android.ui.design.SkeletonLine
import app.cccompare.android.ui.design.StatusChip
import app.cccompare.android.ui.design.TextAction
import app.cccompare.android.ui.design.Tone
import app.cccompare.android.ui.design.gutter
import app.cccompare.android.ui.design.sectionHeader
import app.cccompare.android.ui.design.skeleton
import app.cccompare.android.ui.source.LocalUiEnv
import app.cccompare.android.ui.source.envFactory
import app.cccompare.core.model.InstrumentId
import app.cccompare.core.model.InstrumentKind

@Composable
fun CardsRoute(onOpenCard: (InstrumentId) -> Unit) {
    val env = LocalUiEnv.current
    val vm: CardsViewModel = viewModel(factory = envFactory(env) { CardsViewModel(it) })
    val state by vm.state.collectAsStateWithLifecycle()
    CardsScreen(
        state,
        onOpenCard,
        onMap = vm::map,
        onArchive = { vm.setArchived(it, true) },
        onRestore = { vm.setArchived(it, false) },
        onRetry = vm::retry,
    )
}

/**
 * Cards and accounts (ui-design.md patterns). Newly detected cards come first because they are the only thing here
 * that asks for action; then credit cards, debit cards and bank accounts, each row showing its balance with
 * provenance (D46); hidden instruments fold away at the bottom. Choosing a product for a detected card happens in a
 * bottom sheet ([MappingSheet]).
 *
 * [initialMappingId] and [initialHiddenExpanded] only exist so previews and screenshots can show those states.
 */
@Composable
fun CardsScreen(
    state: CardsUiState,
    onOpenCard: (InstrumentId) -> Unit = {},
    onMap: (InstrumentId, String?) -> Unit = { _, _ -> },
    onArchive: (InstrumentId) -> Unit = {},
    onRestore: (InstrumentId) -> Unit = {},
    onRetry: () -> Unit = {},
    initialMappingId: String? = null,
    initialHiddenExpanded: Boolean = false,
) {
    var mappingId by rememberSaveable { mutableStateOf(initialMappingId) }
    var hiddenExpanded by rememberSaveable { mutableStateOf(initialHiddenExpanded) }
    val mapping = remember(state, mappingId) { mappingId?.let(state::find)?.takeIf { it.needsMapping } }
    // The card was mapped or hidden elsewhere: the sheet has nothing left to ask.
    LaunchedEffect(mapping, state.loading) { if (mapping == null && !state.loading) mappingId = null }

    ScreenScaffold(
        title = "Cards",
        subtitle = when {
            state.loading -> " " // Keeps the title block's height, so nothing jumps when data arrives.
            state.summary != null -> state.summary
            else -> "From your bank SMS"
        },
    ) {
        when {
            state.loading -> item(key = "loading", contentType = "loading") { CardsSkeleton(Modifier.animateItem()) }
            state.error -> item(key = "error", contentType = "state") {
                ErrorState(
                    title = "Couldn't load your cards",
                    body = "Everything is still saved on this phone. Try again in a moment.",
                    modifier = Modifier.animateItem().padding(top = Spacing.xxl),
                    onRetry = onRetry,
                )
            }
            state.isEmpty -> item(key = "empty", contentType = "state") {
                EmptyState(
                    title = "No cards yet",
                    body = "Cards and accounts appear here on their own as bank SMS arrive. There is nothing to add by hand.",
                    modifier = Modifier.animateItem().padding(top = Spacing.xxl),
                    icon = CcIcons.Cards,
                )
            }
            else -> {
                newCardsSection(state) { mappingId = it.id.value }
                instrumentSection("credit", "Credit cards", state.creditCards, onOpenCard)
                instrumentSection("debit", "Debit cards", state.debitCards, onOpenCard)
                instrumentSection("accounts", "Bank accounts", state.bankAccounts, onOpenCard)
                hiddenSection(state.archived, hiddenExpanded, onToggle = { hiddenExpanded = !hiddenExpanded }, onRestore)
            }
        }
    }

    mapping?.let { row ->
        MappingSheet(
            row = row,
            catalogReady = state.catalogReady,
            onDismiss = { mappingId = null },
            onConfirm = { productId -> onMap(row.id, productId); mappingId = null },
            onHide = { onArchive(row.id); mappingId = null },
        )
    }
}

// ----- Sections -----------------------------------------------------------------------------------------------------

private fun LazyListScope.newCardsSection(state: CardsUiState, onSetUp: (InstrumentRow) -> Unit) {
    val rows = state.newlyDetected
    if (rows.isEmpty()) return
    sectionHeader("new", if (rows.size == 1) "New card found" else "${rows.size} new cards found")
    item(key = "new", contentType = "new-cards") {
        Column(Modifier.animateItem().gutter(), verticalArrangement = Arrangement.spacedBy(Spacing.md)) {
            if (!state.catalogReady) {
                Banner(
                    body = "The card catalog hasn't downloaded yet. You can pick each card's product once it arrives.",
                    tone = Tone.Neutral,
                    icon = CcIcons.Info,
                )
            }
            CardGroup(rows) { row -> NewCardRow(row, state.catalogReady) { onSetUp(row) } }
            if (state.catalogReady) Text(
                "Choose each card's product so its benefits and lounge visits can be counted.",
                style = MaterialTheme.typography.bodySmall,
                color = CcTheme.colors.inkFaint,
            )
        }
    }
}

private fun LazyListScope.instrumentSection(key: String, title: String, rows: List<InstrumentRow>, onOpen: (InstrumentId) -> Unit) {
    if (rows.isEmpty()) return
    sectionHeader(key, title)
    item(key = "group-$key", contentType = "instrument-group") {
        CardGroup(rows, Modifier.animateItem().gutter(), dividerInset = Spacing.lg + 44.dp + Spacing.md) { row ->
            InstrumentRowView(row) { onOpen(row.id) }
        }
    }
}

private fun LazyListScope.hiddenSection(rows: List<InstrumentRow>, expanded: Boolean, onToggle: () -> Unit, onRestore: (InstrumentId) -> Unit) {
    if (rows.isEmpty()) return
    sectionHeader("hidden", "Hidden · ${rows.size}", actionLabel = if (expanded) "Hide list" else "Show", onAction = onToggle)
    if (expanded) {
        item(key = "group-hidden", contentType = "hidden-group") {
            CardGroup(rows, Modifier.animateItem().gutter(), dividerInset = Spacing.lg + 44.dp + Spacing.md) { row ->
                ListRow(
                    headline = if (row.kind == InstrumentKind.BANK_ACCOUNT) row.name else row.title,
                    supporting = row.detail.ifBlank { null },
                    leading = { Leading(row, blank = true) },
                    trailing = { TextAction("Restore", { onRestore(row.id) }) },
                    contentPadding = PaddingValues(start = Spacing.lg, end = Spacing.xs, top = Spacing.md, bottom = Spacing.md),
                )
            }
        }
    } else {
        item(key = "hidden-note", contentType = "note") {
            Text(
                if (rows.size == 1) "Hidden cards stay out of totals and benefits until you restore them."
                else "Hidden cards and accounts stay out of totals and benefits until you restore them.",
                Modifier.animateItem().gutter(),
                style = MaterialTheme.typography.bodySmall,
                color = CcTheme.colors.inkFaint,
            )
        }
    }
}

// ----- Rows ---------------------------------------------------------------------------------------------------------

private val RowContentPadding = PaddingValues(start = Spacing.lg, end = Spacing.lg, top = Spacing.md + Spacing.xxs, bottom = Spacing.md + Spacing.xxs)

/**
 * A card or account, drawn with the same anatomy as the shared `BalanceLine` on Home and Card detail: balance kind
 * and provenance on the left, the amount in the trailing column with the "Estimated" chip under an estimate (D46).
 * Never alert-coloured, never marked as corrected (D47). The one difference is that the name spans the full width
 * above that pair: a leading card glyph leaves too little room to share a line with the amount, and at font scale
 * 1.3 the name would break mid-word. Like Home's balance rows, the whole row is the target and carries no chevron.
 * Without a balance the second line names the issuer and network.
 */
@Composable
private fun InstrumentRowView(row: InstrumentRow, onClick: () -> Unit) {
    val b = row.balance
    val name = if (row.kind == InstrumentKind.BANK_ACCOUNT) row.name else row.title
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClickLabel = "Open details", onClick = onClick)
            .semantics(mergeDescendants = true) {}
            .heightIn(min = Sizes.rowTwoLine)
            .padding(RowContentPadding),
        // With a balance the row runs to three or more lines: top-align so the glyph sits beside the name instead of
        // adrift in the middle. Shorter rows centre, like every other list row.
        verticalAlignment = if (b != null) Alignment.Top else Alignment.CenterVertically,
    ) {
        Leading(row)
        Spacer(Modifier.width(Spacing.md))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(name, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (b != null) {
                Row(verticalAlignment = Alignment.Top) {
                    Column(Modifier.weight(1f).padding(end = Spacing.md), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(b.label, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(b.provenance, style = MaterialTheme.typography.bodySmall, color = CcTheme.colors.inkFaint)
                    }
                    Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                        MoneyText(b.amount, estimated = b.estimated)
                        if (b.estimated) StatusChip("Estimated")
                    }
                }
            } else if (row.detail.isNotBlank()) {
                Text(row.detail, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/**
 * A card found in SMS that has no product yet, with an accent "Set up" cue. Its glyph is the same series colour it
 * has everywhere else (seeded by instrument id, as in Settings › Billing cycles), so a card keeps one face across
 * the app. While the catalog is missing the cue gives way to a plain chevron; the sheet explains the wait.
 */
@Composable
private fun NewCardRow(row: InstrumentRow, catalogReady: Boolean, onClick: () -> Unit) {
    ListRow(
        headline = row.title,
        supporting = row.foundOn?.let { "Found $it" },
        leading = { Leading(row) },
        trailing = if (catalogReady) {
            {
                // Its right edge lines up with the amounts in the rows below.
                Text("Set up", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary, maxLines = 1)
            }
        } else null,
        showChevron = !catalogReady,
        onClick = onClick,
        onClickLabel = "Choose which card this is",
        contentPadding = RowContentPadding,
    )
}

/**
 * Leading slot, 44dp wide for every kind so names line up down the list. Reads as "ending 4 4 0 1" to TalkBack.
 * The digits on a card face are part of the picture, so they keep their size at large font scales (the name and
 * the spoken label carry them for people who need larger text).
 */
@Composable
private fun Leading(row: InstrumentRow, blank: Boolean = false) {
    val spoken = Modifier.clearAndSetSemantics { contentDescription = "ending ${row.last4.toCharArray().joinToString(" ")}" }
    val density = LocalDensity.current
    Box(Modifier.width(44.dp), contentAlignment = Alignment.Center) {
        if (row.kind == InstrumentKind.BANK_ACCOUNT) {
            IconTile(CcIcons.Bank, spoken, size = 40.dp)
        } else {
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 1f)) {
                if (blank) BlankCardGlyph(row.last4, spoken) else CardGlyph(row.last4, seed = row.id.value, modifier = spoken)
            }
        }
    }
}

/** Card face with no colour: outlined, digits in muted ink. Used only for hidden cards, which are out of totals. */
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

// ----- Loading ------------------------------------------------------------------------------------------------------

/** Two sections of card-shaped rows, laid out like the real list so nothing jumps when data arrives. */
@Composable
private fun CardsSkeleton(modifier: Modifier = Modifier) {
    Column(modifier.fillMaxWidth().clearAndSetSemantics { contentDescription = "Loading cards" }) {
        listOf(3, 2).forEachIndexed { section, count ->
            SkeletonLine(if (section == 0) 0.32f else 0.4f, Modifier.gutter().padding(top = Spacing.xl, bottom = Spacing.md), height = 16.dp)
            CcCard(Modifier.gutter(), contentPadding = PaddingValues(vertical = Spacing.xs), spacing = 0.dp) {
                repeat(count) { i -> SkeletonCardRow(seed = section * 3 + i) }
            }
        }
    }
}

@Composable
private fun SkeletonCardRow(seed: Int) {
    val widths = floatArrayOf(0.7f, 0.55f, 0.64f, 0.5f, 0.6f)
    Row(
        Modifier.fillMaxWidth().height(80.dp).padding(horizontal = Spacing.lg),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(width = 44.dp, height = 30.dp).skeleton(RoundedCornerShape(6.dp)))
        Spacer(Modifier.width(Spacing.md))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            SkeletonLine(widths[seed % widths.size], height = 14.dp)
            SkeletonLine(widths[(seed + 2) % widths.size] * 0.6f, height = 10.dp)
        }
        Spacer(Modifier.width(Spacing.lg))
        Box(Modifier.width(64.dp).height(14.dp).skeleton())
    }
}

@Preview(name = "Cards light", widthDp = 360, heightDp = 800)
@Preview(name = "Cards dark", widthDp = 360, heightDp = 800, uiMode = android.content.res.Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun CardsPreview() = PreviewSurface { CardsScreen(CardsPreviewStates.populated) }

@Preview(name = "Cards loading", widthDp = 360, heightDp = 800)
@Composable
private fun CardsLoadingPreview() = PreviewSurface { CardsScreen(CardsUiState()) }

@Preview(name = "Cards empty", widthDp = 360, heightDp = 800)
@Composable
private fun CardsEmptyPreview() = PreviewSurface { CardsScreen(CardsPreviewStates.empty) }
