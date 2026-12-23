package dev.thecodepapaya.cardmaxxing.ui.home

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.snap
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentId
import dev.thecodepapaya.cardmaxxing.theme.CcTheme
import dev.thecodepapaya.cardmaxxing.theme.LocalReduceMotion
import dev.thecodepapaya.cardmaxxing.theme.Motion
import dev.thecodepapaya.cardmaxxing.theme.Sizes
import dev.thecodepapaya.cardmaxxing.theme.Spacing
import dev.thecodepapaya.cardmaxxing.ui.carddetail.BenefitRowCard
import dev.thecodepapaya.cardmaxxing.ui.design.AnimatedCount
import dev.thecodepapaya.cardmaxxing.ui.design.AnimatedReveal
import dev.thecodepapaya.cardmaxxing.ui.design.BalanceLine
import dev.thecodepapaya.cardmaxxing.ui.design.Banner
import dev.thecodepapaya.cardmaxxing.ui.design.CardGlyph
import dev.thecodepapaya.cardmaxxing.ui.design.CardGlyphRow
import dev.thecodepapaya.cardmaxxing.ui.design.CcCard
import dev.thecodepapaya.cardmaxxing.ui.design.CcIcons
import dev.thecodepapaya.cardmaxxing.ui.design.DueLine
import dev.thecodepapaya.cardmaxxing.ui.design.EmptyState
import dev.thecodepapaya.cardmaxxing.ui.design.ErrorState
import dev.thecodepapaya.cardmaxxing.ui.design.GlyphFace
import dev.thecodepapaya.cardmaxxing.ui.design.GlyphRowInset
import dev.thecodepapaya.cardmaxxing.ui.design.GroupPosition
import dev.thecodepapaya.cardmaxxing.ui.design.SectionTitle
import dev.thecodepapaya.cardmaxxing.ui.design.groupSlice
import dev.thecodepapaya.cardmaxxing.ui.design.Hairline
import dev.thecodepapaya.cardmaxxing.ui.design.IconTile
import dev.thecodepapaya.cardmaxxing.ui.design.InlineEmpty
import dev.thecodepapaya.cardmaxxing.ui.design.ListRow
import dev.thecodepapaya.cardmaxxing.ui.design.MoneyHeadline
import dev.thecodepapaya.cardmaxxing.ui.design.ScreenScaffold
import dev.thecodepapaya.cardmaxxing.ui.design.SkeletonLine
import dev.thecodepapaya.cardmaxxing.ui.design.SkeletonRow
import dev.thecodepapaya.cardmaxxing.ui.design.TextAction
import dev.thecodepapaya.cardmaxxing.ui.design.TileRowInset
import dev.thecodepapaya.cardmaxxing.ui.design.Tone
import dev.thecodepapaya.cardmaxxing.ui.design.gap
import dev.thecodepapaya.cardmaxxing.ui.design.groupedItems
import dev.thecodepapaya.cardmaxxing.ui.design.gutter
import dev.thecodepapaya.cardmaxxing.ui.design.icon
import dev.thecodepapaya.cardmaxxing.ui.design.raisedSurface
import dev.thecodepapaya.cardmaxxing.ui.design.rememberHaptics
import dev.thecodepapaya.cardmaxxing.ui.design.sectionHeader
import dev.thecodepapaya.cardmaxxing.ui.design.skeleton
import dev.thecodepapaya.cardmaxxing.ui.source.LocalUiEnv
import dev.thecodepapaya.cardmaxxing.ui.source.envFactory

@Composable
fun HomeRoute(
    onOpenCard: (InstrumentId) -> Unit,
    onOpenCards: () -> Unit,
    onOpenReview: () -> Unit,
    onOpenBenefits: () -> Unit,
) {
    val env = LocalUiEnv.current
    val vm: HomeViewModel = viewModel(factory = envFactory(env) { HomeViewModel(it) })
    val state by vm.state.collectAsStateWithLifecycle()
    HomeScreen(state, onOpenCard, onOpenCards, onOpenReview, onOpenBenefits, onRetry = vm::retry)
}

/**
 * The dashboard. Reading order: money first (what the card bills add up to, as the screen's one hero figure on the
 * canvas, then each bill), then what can be used now (the headline benefit count, with the cards behind it one tap
 * away), what needs the user, what spend would unlock next, then balances with their provenance. The first screenful
 * is the hero, the bills and the benefit headline; detail is below it or folded. Loading, empty, error and "catalog
 * not downloaded yet" are designed states of the same scaffold, so the title never jumps.
 *
 * [benefitsExpanded] is only the starting state of the benefit headline's "By card" breakdown (screenshots).
 */
@Composable
fun HomeScreen(
    state: HomeUiState,
    onOpenCard: (InstrumentId) -> Unit = {},
    onOpenCards: () -> Unit = {},
    onOpenReview: () -> Unit = {},
    onOpenBenefits: () -> Unit = {},
    onRetry: () -> Unit = {},
    modifier: Modifier = Modifier,
    listState: LazyListState = rememberLazyListState(),
    benefitsExpanded: Boolean = false,
) {
    var expanded by rememberSaveable { mutableStateOf(benefitsExpanded) }
    // While the benefit headline folds open or shut, the items below it follow its height frame by frame instead of
    // chasing it on their placement spring (which would slide them over the opening card).
    var follow by remember { mutableStateOf(false) }
    LaunchedEffect(expanded) {
        if (follow) {
            delay(FOLD_SETTLE_MS)
            follow = false
        }
    }
    ScreenScaffold(title = "Home", subtitle = state.dateLine.ifEmpty { null }, modifier = modifier, listState = listState) {
        when {
            state.loading -> item(key = "loading", contentType = "loading") { HomeSkeleton(Modifier.animateItem()) }
            state.error != null -> item(key = "error", contentType = "error") {
                ErrorState(
                    title = "Couldn't load your dashboard",
                    body = state.error,
                    onRetry = onRetry,
                    modifier = Modifier.animateItem(),
                )
            }
            !state.hasInstruments -> item(key = "empty", contentType = "empty") {
                EmptyState(
                    title = "Your dashboard fills in from bank SMS",
                    body = "Cards and accounts appear as their messages arrive. Pick the cards you hold to see lounge visits and other benefits\u00A0here.",
                    icon = CcIcons.Cards,
                    actionLabel = "Add your cards",
                    onAction = onOpenCards,
                    modifier = Modifier.animateItem().padding(top = Spacing.xxl),
                )
            }
            else -> populated(state, expanded, follow, { follow = true; expanded = it }, onOpenCard, onOpenCards, onOpenReview, onOpenBenefits)
        }
    }
}

private fun LazyListScope.populated(
    state: HomeUiState,
    expanded: Boolean,
    follow: Boolean,
    onExpand: (Boolean) -> Unit,
    onOpenCard: (InstrumentId) -> Unit,
    onOpenCards: () -> Unit,
    onOpenReview: () -> Unit,
    onOpenBenefits: () -> Unit,
) {
    // Money leads: the hero figure on the canvas, then one row per bill. Each bill is its own item, so a bill that
    // arrives or is paid slides in or out instead of popping.
    item(key = "dues-hero", contentType = "hero") {
        DuesHero(state.duesTotal.takeIf { state.dues.isNotEmpty() }, Modifier.animateItem())
    }
    groupedItems(state.dues, key = { "due-${it.instrumentId.value}-${it.dueDate}" }, contentType = "due", dividerInset = GlyphRowInset) { d ->
        DueItem(d) { onOpenCard(d.instrumentId) }
    }

    // Benefits: the reason the app exists, right after the money.
    sectionHeader("benefits", "Available now", actionLabel = "See all".takeIf { state.catalogReady }, onAction = onOpenBenefits)
    if (!state.catalogReady) {
        item(key = "catalog-pending", contentType = "note") {
            Banner(
                title = "Benefits arrive with the card catalog",
                body = "It downloads on its own. Dues and balances already work from your\u00A0SMS.",
                tone = Tone.Neutral,
                icon = CcIcons.Sparkle,
                modifier = Modifier.animateItem().gutter(),
            )
        }
    } else {
        val headline = state.headline
        if (headline == null) {
            item(key = "benefits-empty", contentType = "benefit-empty") {
                BenefitsEmptyCard(unmappedCards = state.unmappedCards, onOpenCards = onOpenCards, modifier = Modifier.animateItem().gutter())
            }
        } else {
            item(key = "benefit-headline", contentType = "benefit-headline") {
                HeadlineCard(headline, expanded, onExpand, onOpenCard, Modifier.animateItem().gutter())
            }
            if (state.moreAvailable.isNotEmpty()) {
                gap("more-available")
                foldRows(state.moreAvailable, follow, key = { "more-${it.type}" }, contentType = "more-available", dividerInset = TileRowInset) { t ->
                    ListRow(
                        headline = t.label,
                        supporting = t.summary,
                        leading = { IconTile(t.type.icon(), tone = Tone.Accent) },
                        trailing = { AnimatedCount(t.available.toString(), style = CcTheme.numbers.row, color = MaterialTheme.colorScheme.onSurface) },
                        onClick = onOpenBenefits,
                        onClickLabel = "Open benefits",
                    )
                }
            }
        }
    }

    if (state.attention.isNotEmpty()) {
        foldHeader("attention", "Needs your attention", follow)
        foldRows(state.attention, follow, key = { "attention-${it.kind}" }, contentType = "attention", dividerInset = TileRowInset) { a ->
            AttentionLine(a, onClick = if (a.kind == AttentionKind.REVIEW) onOpenReview else onOpenCards)
        }
    }

    if (state.gatesInProgress.isNotEmpty()) {
        foldHeader("gates", "Spend to unlock", follow)
        state.gatesInProgress.forEachIndexed { i, g ->
            if (i > 0) gap("gate-$i")
            item(key = "gate-${g.instrumentId.value}-${g.title}", contentType = "gate") {
                GateCard(g, onClick = { onOpenCard(g.instrumentId) }, modifier = followItem(follow).gutter())
            }
        }
    }

    foldHeader("balances", "Balances", follow)
    if (state.balances.isEmpty()) {
        item(key = "balances-empty", contentType = "inline-empty") {
            InlineEmpty("Balances appear once a bank SMS states one.", followItem(follow).gutter())
        }
    } else {
        foldRows(state.balances, follow, key = { "balance-${it.instrumentId.value}-${it.label}" }, contentType = "balance", dividerInset = GlyphRowInset) { b ->
            BalanceItem(b) { onOpenCard(b.instrumentId) }
        }
    }
}

/**
 * Placement for items below the benefit headline: normally the list's usual spring (so they slide when a bill arrives
 * above them), but none while the headline folds, so they stay glued to its bottom edge as it grows or shrinks.
 */
private fun LazyItemScope.followItem(follow: Boolean): Modifier =
    Modifier.animateItem(placementSpec = if (follow) null else ListPlacement)

/** [sectionHeader] for a section below the benefit headline (see [followItem]). */
private fun LazyListScope.foldHeader(key: String, title: String, follow: Boolean) {
    item(key = "header-$key", contentType = "section-header") { SectionTitle(title, followItem(follow)) }
}

/** [groupedItems] for a group below the benefit headline (see [followItem]): the same slices, the same look. */
private fun <T> LazyListScope.foldRows(
    items: List<T>,
    follow: Boolean,
    key: (T) -> Any,
    contentType: String,
    dividerInset: Dp,
    row: @Composable (T) -> Unit,
) {
    itemsIndexed(items, key = { _, it -> key(it) }, contentType = { _, _ -> contentType }) { i, item ->
        val c = CcTheme.colors
        Box(followItem(follow).gutter().groupSlice(GroupPosition.of(i, items.size), c.card, c.hairline, dividerInset, c.edgeTop, c.edgeBottom)) { row(item) }
    }
}

/** The lazy list's default placement spring (as `animateItem()` uses). */
private val ListPlacement = spring(stiffness = Spring.StiffnessMediumLow, visibilityThreshold = IntOffset.VisibilityThreshold)

/** How long the items below the headline follow its fold: the `gentle` spring has settled by then. */
private const val FOLD_SETTLE_MS = 900L

// ----- Dues ---------------------------------------------------------------------------------------------------------

/**
 * The screen's hero, straight on the canvas: what the listed card bills add up to (`≈` when a predicted bill is in
 * it), counting up on entrance. With bills but no stated amount it says so; with no bills it says nothing is due,
 * in the same place and size, so the screen keeps its shape.
 */
@Composable
private fun DuesHero(total: DuesTotal?, modifier: Modifier = Modifier) {
    Column(
        modifier
            .fillMaxWidth()
            .gutter()
            .semantics(mergeDescendants = true) { heading() }
            .padding(top = Spacing.xs, bottom = Spacing.xl),
    ) {
        when {
            total?.amount != null -> MoneyHeadline(label = "Upcoming dues", amount = total.amount, caption = total.caption, estimated = total.estimated)
            else -> {
                Text("Upcoming dues", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(Spacing.xs))
                Text(
                    if (total == null) "Nothing due" else "Amounts not stated",
                    style = MaterialTheme.typography.headlineSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Spacer(Modifier.height(Spacing.xs))
                Text(
                    total?.caption ?: "No card bill in the next 45 days. Bills appear here once a statement SMS\u00A0arrives.",
                    style = MaterialTheme.typography.bodySmall,
                    color = CcTheme.colors.inkFaint,
                )
            }
        }
    }
}

@Composable
private fun DueItem(d: HomeDueRow, onClick: () -> Unit) {
    DueLine(
        name = d.instrumentName,
        day = d.day,
        month = d.month,
        whenText = d.whenText,
        amount = d.amount,
        minimumDue = d.minimumDue,
        predicted = d.predicted,
        urgency = d.urgency,
        onClick = onClick,
    )
}

// ----- Benefits -----------------------------------------------------------------------------------------------------

/**
 * How many of the leading benefit can be used now, and across which cards. With more than one card the per-card
 * rows (each with the engine's reason) fold under a "By card" row that shows the cards' faces; it opens in place.
 * Each card row opens that card.
 */
@Composable
private fun HeadlineCard(
    total: BenefitTotalRow,
    expanded: Boolean,
    onExpand: (Boolean) -> Unit,
    onOpenCard: (InstrumentId) -> Unit,
    modifier: Modifier = Modifier,
) {
    val available = total.available > 0
    val foldable = total.byCard.size > 1
    CcCard(modifier, contentPadding = PaddingValues(0.dp), spacing = 0.dp) {
        Row(
            Modifier
                .fillMaxWidth()
                .clearAndSetSemantics { contentDescription = "${total.available} ${total.unit} available. ${total.summary}" }
                .padding(Spacing.lg),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconTile(total.type.icon(), tone = if (available) Tone.Accent else Tone.Neutral)
            Spacer(Modifier.width(Spacing.md))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Spacing.xxs)) {
                Text(total.label, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface)
                Text(total.summary, style = MaterialTheme.typography.bodySmall, color = CcTheme.colors.inkFaint)
            }
            Spacer(Modifier.width(Spacing.md))
            AnimatedCount(
                total.available.toString(),
                style = CcTheme.numbers.large,
                color = if (available) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        when {
            foldable -> {
                Hairline(Modifier.padding(horizontal = Spacing.lg))
                ByCardToggle(total.faces, expanded, onExpand)
                AnimatedReveal(expanded) {
                    Column {
                        total.byCard.forEach { c ->
                            Hairline(Modifier.padding(start = GlyphRowInset, end = Spacing.lg))
                            ContributionLine(c, showCount = true, onClick = { onOpenCard(c.instrumentId) })
                        }
                    }
                }
            }
            total.byCard.size == 1 -> {
                Hairline(Modifier.padding(horizontal = Spacing.lg))
                ContributionLine(total.byCard.single(), showCount = false, onClick = { onOpenCard(total.byCard.single().instrumentId) })
            }
            !available && total.explanation.isNotEmpty() -> {
                Hairline(Modifier.padding(horizontal = Spacing.lg))
                Text(
                    "Nothing is unlocked on your cards for this period yet.",
                    Modifier.padding(Spacing.lg),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/**
 * The fold of the headline card: "By card", the contributing cards' faces, and a chevron that turns over when open.
 * The faces fade out while open (the rows below show them); both move in the draw phase only.
 */
@Composable
private fun ByCardToggle(faces: List<GlyphFace>, expanded: Boolean, onExpand: (Boolean) -> Unit) {
    val haptics = rememberHaptics()
    val reduce = LocalReduceMotion.current
    val turn by animateFloatAsState(if (expanded) 1f else 0f, if (reduce) snap() else Motion.gentle(), label = "byCardTurn")
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = Sizes.rowMin)
            .clickable(onClickLabel = if (expanded) "Hide cards" else "Show cards", role = Role.Button) {
                haptics.toggle(!expanded)
                onExpand(!expanded)
            }
            .semantics(mergeDescendants = true) { stateDescription = if (expanded) "Expanded" else "Collapsed" }
            .padding(horizontal = Spacing.lg, vertical = Spacing.sm),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("By card", Modifier.weight(1f), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        CardGlyphRow(faces, Modifier.graphicsLayer { alpha = 1f - turn })
        Spacer(Modifier.width(Spacing.sm))
        Icon(
            CcIcons.ChevronDown,
            contentDescription = null,
            Modifier.size(Sizes.iconSmall + Spacing.xxs).graphicsLayer { rotationZ = 180f * turn },
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** One card's share of the headline: glyph, card, the engine's reason, and its count over its unit (`2` / `visits`). */
@Composable
private fun ContributionLine(c: ContributionRow, showCount: Boolean, onClick: () -> Unit) {
    ListRow(
        headline = c.shortName,
        supporting = c.reason,
        caption = c.caption,
        leading = { Glyph(c.last4, c.instrumentId) },
        trailing = if (showCount) {
            {
                // Stacked, so the unit costs no width the engine's reason needs at large text.
                Column(horizontalAlignment = Alignment.End) {
                    AnimatedCount(c.available.toString(), style = CcTheme.numbers.row, color = MaterialTheme.colorScheme.onSurface)
                    Text(
                        c.availableUnit,
                        style = MaterialTheme.typography.bodySmall,
                        color = CcTheme.colors.inkFaint,
                        maxLines = 1,
                        softWrap = false,
                    )
                }
            }
        } else null,
        onClick = onClick,
        onClickLabel = "Open card",
        showChevron = false,
    )
}

/** No benefit totals yet with the catalog installed: say how they appear, with the one action that makes them. */
@Composable
private fun BenefitsEmptyCard(unmappedCards: Int, onOpenCards: () -> Unit, modifier: Modifier = Modifier) {
    CcCard(modifier, contentPadding = PaddingValues(start = Spacing.lg, end = Spacing.lg, top = Spacing.lg, bottom = Spacing.xs), spacing = Spacing.sm) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconTile(CcIcons.Sparkle, tone = Tone.Accent)
            Spacer(Modifier.width(Spacing.md))
            Text("No benefits to count yet", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface)
        }
        Text(
            when {
                unmappedCards == 1 -> "Match the card found in your SMS to its product, and lounge visits and other quotas appear\u00A0here."
                unmappedCards > 1 -> "Match the $unmappedCards cards found in your SMS to their products, and lounge visits and other quotas appear\u00A0here."
                else -> "Lounge visits and other quotas appear here for cards matched to a\u00A0product."
            },
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
            TextAction(if (unmappedCards > 0) "Match cards" else "Choose cards", onOpenCards)
        }
    }
}

/**
 * A gate still to meet this period, drawn as the same benefit card Benefits and Card detail show for it (title, card,
 * chip, the engine's explanation, threshold progress). The whole card opens the card.
 */
@Composable
private fun GateCard(g: GateWatchRow, onClick: () -> Unit, modifier: Modifier = Modifier) {
    BenefitRowCard(g.benefit, modifier, cardLabel = g.cardName, cardName = g.cardName, onClick = onClick, onClickLabel = "Open card")
}

// ----- Attention, balances ------------------------------------------------------------------------------------------

@Composable
private fun AttentionLine(a: AttentionRow, onClick: () -> Unit) {
    val (icon, tone) = when (a.kind) {
        AttentionKind.NEW_CARD -> CcIcons.Cards to Tone.Accent
        AttentionKind.REVIEW -> CcIcons.Review to Tone.Accent
        AttentionKind.NEEDS_SETUP -> CcIcons.Alert to Tone.Warning
    }
    ListRow(
        headline = a.title,
        supporting = a.body,
        leading = { IconTile(icon, tone = tone) },
        onClick = onClick,
        onClickLabel = if (a.kind == AttentionKind.REVIEW) "Open review" else "Open cards",
    )
}

/** A balance row on Home: the shared [BalanceLine] with the card's glyph (or the bank tile for an account). */
@Composable
private fun BalanceItem(b: HomeBalanceRow, onClick: () -> Unit) {
    BalanceLine(
        label = b.label,
        amount = b.amount,
        provenance = b.caption,
        estimated = b.estimated,
        name = b.instrumentName,
        leading = {
            if (b.isCard) Glyph(b.last4, b.instrumentId)
            else Box(Modifier.width(Sizes.cardGlyph), contentAlignment = Alignment.Center) { IconTile(CcIcons.Bank) }
        },
        onClick = onClick,
        onClickLabel = if (b.isCard) "Open card" else "Open account",
    )
}

/**
 * The card face, coloured by the instrument id so a card has the same colour on every screen. The digits are part
 * of the picture, so they keep their size at large font scales; TalkBack hears "ending 4 4 0 1".
 */
@Composable
private fun Glyph(last4: String, id: InstrumentId) {
    CardGlyph(last4, id)
}

// ----- Loading ------------------------------------------------------------------------------------------------------

/** Skeleton laid out like the populated screen: the hero on the canvas, the bills card, then the benefit headline. */
@Composable
internal fun HomeSkeleton(modifier: Modifier = Modifier) {
    Column(modifier.fillMaxWidth().clearAndSetSemantics { contentDescription = "Loading" }) {
        Column(Modifier.gutter().padding(top = Spacing.xs, bottom = Spacing.xl), verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            SkeletonLine(0.3f, height = 14.dp)
            SkeletonLine(0.55f, height = 44.dp)
            SkeletonLine(0.6f, height = 12.dp)
        }
        Column(Modifier.gutter().raisedSurface().padding(vertical = Spacing.xs)) {
            repeat(2) {
                if (it > 0) Hairline(Modifier.padding(start = GlyphRowInset, end = Spacing.lg))
                SkeletonRow(seed = it)
            }
        }
        SkeletonLine(0.3f, Modifier.gutter().padding(top = Spacing.xxl, bottom = Spacing.md), height = 12.dp)
        Column(Modifier.gutter().raisedSurface().padding(Spacing.lg), verticalArrangement = Arrangement.spacedBy(Spacing.md)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(Sizes.leading).skeleton(RoundedCornerShape(Sizes.leading * 0.32f)))
                Spacer(Modifier.width(Spacing.md))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                    SkeletonLine(0.8f, height = 20.dp)
                    SkeletonLine(0.45f, height = 10.dp)
                }
            }
        }
    }
}

// ----- Previews -----------------------------------------------------------------------------------------------------

@Preview(name = "Home", widthDp = 360, heightDp = 1600)
@Composable
private fun HomePreview() = HomePreviewStates.Frame { HomeScreen(HomePreviewStates.populated()) }

@Preview(name = "Home, loading", widthDp = 360, heightDp = 800)
@Composable
private fun HomeLoadingPreview() = HomePreviewStates.Frame { HomeScreen(HomeUiState()) }

@Preview(name = "Home, empty", widthDp = 360, heightDp = 800)
@Composable
private fun HomeEmptyPreview() = HomePreviewStates.Frame { HomeScreen(HomePreviewStates.empty()) }

@Preview(name = "Home, catalog pending", widthDp = 360, heightDp = 1000)
@Composable
private fun HomeCatalogPendingPreview() = HomePreviewStates.Frame { HomeScreen(HomePreviewStates.catalogPending()) }
