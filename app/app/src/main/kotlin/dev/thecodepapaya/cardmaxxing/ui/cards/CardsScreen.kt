package dev.thecodepapaya.cardmaxxing.ui.cards

import androidx.compose.foundation.background
import dev.thecodepapaya.cardmaxxing.ui.design.GlyphRowInset
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.heightIn
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Density
import dev.thecodepapaya.cardmaxxing.theme.Sizes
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
import dev.thecodepapaya.cardmaxxing.theme.CcTheme
import dev.thecodepapaya.cardmaxxing.theme.Spacing
import dev.thecodepapaya.cardmaxxing.ui.design.BalanceLine
import dev.thecodepapaya.cardmaxxing.ui.design.Banner
import dev.thecodepapaya.cardmaxxing.ui.design.CardGlyph
import dev.thecodepapaya.cardmaxxing.ui.design.CardGroup
import dev.thecodepapaya.cardmaxxing.ui.design.CcCard
import dev.thecodepapaya.cardmaxxing.ui.design.CcIcons
import dev.thecodepapaya.cardmaxxing.ui.design.EmptyState
import dev.thecodepapaya.cardmaxxing.ui.design.ErrorState
import dev.thecodepapaya.cardmaxxing.ui.design.IconTile
import dev.thecodepapaya.cardmaxxing.ui.design.ListRow
import dev.thecodepapaya.cardmaxxing.ui.design.MoneyText
import dev.thecodepapaya.cardmaxxing.ui.design.PreviewSurface
import dev.thecodepapaya.cardmaxxing.ui.design.ScreenScaffold
import dev.thecodepapaya.cardmaxxing.ui.design.SkeletonLine
import dev.thecodepapaya.cardmaxxing.ui.design.StatusChip
import dev.thecodepapaya.cardmaxxing.ui.design.TextAction
import dev.thecodepapaya.cardmaxxing.ui.design.Tone
import dev.thecodepapaya.cardmaxxing.ui.design.gutter
import dev.thecodepapaya.cardmaxxing.ui.design.sectionHeader
import dev.thecodepapaya.cardmaxxing.ui.design.skeleton
import dev.thecodepapaya.cardmaxxing.ui.source.LocalUiEnv
import dev.thecodepapaya.cardmaxxing.ui.source.envFactory
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentId
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentKind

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
        CardGroup(rows, Modifier.animateItem().gutter(), dividerInset = GlyphRowInset) { row ->
            InstrumentRowView(row) { onOpen(row.id) }
        }
    }
}

private fun LazyListScope.hiddenSection(rows: List<InstrumentRow>, expanded: Boolean, onToggle: () -> Unit, onRestore: (InstrumentId) -> Unit) {
    if (rows.isEmpty()) return
    sectionHeader("hidden", "Hidden · ${rows.size}", actionLabel = if (expanded) "Hide list" else "Show", onAction = onToggle)
    if (expanded) {
        item(key = "group-hidden", contentType = "hidden-group") {
            CardGroup(rows, Modifier.animateItem().gutter(), dividerInset = GlyphRowInset) { row ->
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


/**
 * A card or account. With a balance it is the shared [BalanceLine] (as on Home and Card detail); without one, a list
 * row whose second line names the issuer and network. The whole row is the target and carries no chevron.
 */
@Composable
private fun InstrumentRowView(row: InstrumentRow, onClick: () -> Unit) {
    val b = row.balance
    val name = if (row.kind == InstrumentKind.BANK_ACCOUNT) row.name else row.title
    if (b != null) {
        BalanceLine(b.label, b.amount, b.provenance, b.estimated, name = name, leading = { Leading(row) }, onClick = onClick, onClickLabel = "Open details")
    } else {
        ListRow(
            headline = name,
            supporting = row.detail.ifBlank { null },
            leading = { Leading(row) },
            onClick = onClick,
            onClickLabel = "Open details",
            showChevron = false,
        )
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
    )
}

/**
 * Leading slot, 44dp wide for every kind so names line up down the list. Reads as "ending 4 4 0 1" to TalkBack.
 * The digits on a card face are part of the picture, so they keep their size at large font scales (the name and
 * the spoken label carry them for people who need larger text).
 */
@Composable
private fun Leading(row: InstrumentRow, blank: Boolean = false) {
    Box(Modifier.width(Sizes.cardGlyph), contentAlignment = Alignment.Center) {
        if (row.kind == InstrumentKind.BANK_ACCOUNT) {
            IconTile(CcIcons.Bank, Modifier.clearAndSetSemantics { contentDescription = "ending ${row.last4.toCharArray().joinToString(" ")}" }, size = Sizes.leading)
        } else {
            CardGlyph(row.last4, row.id, blank = blank)
        }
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
