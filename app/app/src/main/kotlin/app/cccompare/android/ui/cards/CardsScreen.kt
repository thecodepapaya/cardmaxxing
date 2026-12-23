package app.cccompare.android.ui.cards

import androidx.compose.foundation.background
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
            Text(
                "Tell us which product each card is so its benefits and lounge visits can be counted.",
                Modifier.padding(horizontal = Spacing.xs),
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
                    headline = row.name,
                    supporting = row.detail,
                    leading = { Leading(row, muted = true) },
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
                Modifier.animateItem().gutter().padding(horizontal = Spacing.xs),
                style = MaterialTheme.typography.bodySmall,
                color = CcTheme.colors.inkFaint,
            )
        }
    }
}

// ----- Rows ---------------------------------------------------------------------------------------------------------

/**
 * A card or account: glyph, name, balance kind with provenance underneath, the amount on the right. Without a
 * balance the second line names the issuer and network instead. Never alert-coloured (D47).
 */
@Composable
private fun InstrumentRowView(row: InstrumentRow, onClick: () -> Unit) {
    val b = row.balance
    ListRow(
        headline = if (row.kind == InstrumentKind.BANK_ACCOUNT) row.name else row.title,
        supporting = b?.label ?: row.detail,
        caption = b?.provenance,
        leading = { Leading(row) },
        trailing = b?.let { { MoneyText(it.amount, estimated = it.estimated) } },
        showChevron = true,
        onClick = onClick,
        onClickLabel = "Open details",
        contentPadding = PaddingValues(start = Spacing.lg, end = Spacing.md, top = Spacing.md, bottom = Spacing.md),
    )
}

/** A card found in SMS that has no product yet: an uncoloured glyph (it has no identity yet) and a "Set up" cue. */
@Composable
private fun NewCardRow(row: InstrumentRow, catalogReady: Boolean, onClick: () -> Unit) {
    ListRow(
        headline = row.title,
        supporting = listOfNotNull(row.foundOn?.let { "Found $it" }, if (catalogReady) "not set up" else "waiting for catalog").joinToString(" · "),
        leading = { BlankCardGlyph(row.last4) },
        trailing = {
            Text(
                "Set up",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary,
                maxLines = 1,
            )
        },
        showChevron = true,
        onClick = onClick,
        onClickLabel = "Choose which card this is",
        contentPadding = PaddingValues(start = Spacing.lg, end = Spacing.md, top = Spacing.md, bottom = Spacing.md),
    )
}

/** Leading slot, 44dp wide for every kind so names line up down the list. Reads as "ending 4401" to TalkBack. */
@Composable
private fun Leading(row: InstrumentRow, muted: Boolean = false) {
    val spoken = Modifier.clearAndSetSemantics { contentDescription = "ending ${row.last4.toCharArray().joinToString(" ")}" }
    Box(Modifier.width(44.dp), contentAlignment = Alignment.Center) {
        when {
            row.kind == InstrumentKind.BANK_ACCOUNT -> IconTile(CcIcons.Bank, Modifier.then(spoken), size = 40.dp)
            muted -> BlankCardGlyph(row.last4, spoken)
            else -> CardGlyph(row.last4, seed = row.id.value, modifier = spoken)
        }
    }
}

/** Card face with no colour: outlined, digits in muted ink. Used until a card has a catalog product. */
@Composable
private fun BlankCardGlyph(last4: String, modifier: Modifier = Modifier) {
    val shape = RoundedCornerShape(6.dp)
    Box(
        modifier
            .size(width = 44.dp, height = 30.dp)
            .clip(shape)
            .background(MaterialTheme.colorScheme.surfaceContainer)
            .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.5f), shape)
            .clearAndSetSemantics { contentDescription = "ending ${last4.toCharArray().joinToString(" ")}" },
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
