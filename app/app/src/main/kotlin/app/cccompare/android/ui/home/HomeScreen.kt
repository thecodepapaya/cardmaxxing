package app.cccompare.android.ui.home

import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Icon
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import app.cccompare.android.theme.CcTheme
import app.cccompare.android.theme.Spacing
import app.cccompare.android.ui.common.BalanceRow
import app.cccompare.android.ui.common.DueRow
import app.cccompare.android.ui.common.dueUrgency
import app.cccompare.android.ui.design.AnimatedCount
import app.cccompare.android.ui.design.BalanceLine
import app.cccompare.android.ui.design.Banner
import app.cccompare.android.ui.design.CardGlyph
import app.cccompare.android.ui.design.CardGroup
import app.cccompare.android.ui.design.CardShape
import app.cccompare.android.ui.design.CcCard
import app.cccompare.android.ui.design.CcIcons
import app.cccompare.android.ui.design.DueLine
import app.cccompare.android.ui.design.EmptyState
import app.cccompare.android.ui.design.ErrorState
import app.cccompare.android.ui.design.Hairline
import app.cccompare.android.ui.design.IconTile
import app.cccompare.android.ui.design.InlineEmpty
import app.cccompare.android.ui.design.ListRow
import app.cccompare.android.ui.design.ScreenScaffold
import app.cccompare.android.ui.design.SkeletonLine
import app.cccompare.android.ui.design.SkeletonRow
import app.cccompare.android.ui.design.TextAction
import app.cccompare.android.ui.design.ThresholdProgress
import app.cccompare.android.ui.design.Tone
import app.cccompare.android.ui.design.gap
import app.cccompare.android.ui.design.gutter
import app.cccompare.android.ui.design.icon
import app.cccompare.android.ui.design.sectionHeader
import app.cccompare.android.ui.design.skeleton
import app.cccompare.android.ui.source.LocalUiEnv
import app.cccompare.android.ui.source.envFactory
import app.cccompare.core.model.InstrumentId
import java.time.format.TextStyle
import java.util.Locale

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
 * The dashboard. Reading order: what can be used now (the headline benefit count and the cards behind it), what needs
 * the user, what is due, what spend would unlock next, then balances with their provenance. Loading, empty, error and
 * "catalog not downloaded yet" are designed states of the same scaffold, so the title never jumps.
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
) {
    ScreenScaffold(title = "Home", subtitle = state.dateLine.ifEmpty { null }, modifier = modifier, listState = listState) {
        when {
            state.loading -> item(key = "loading", contentType = "loading") { HomeSkeleton() }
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
            else -> populated(state, onOpenCard, onOpenCards, onOpenReview, onOpenBenefits)
        }
    }
}

private fun LazyListScope.populated(
    state: HomeUiState,
    onOpenCard: (InstrumentId) -> Unit,
    onOpenCards: () -> Unit,
    onOpenReview: () -> Unit,
    onOpenBenefits: () -> Unit,
) {
    // Benefits: the reason the app exists, so it leads.
    if (!state.catalogReady) {
        item(key = "catalog-pending", contentType = "banner") {
            Banner(
                title = "Benefits arrive with the card catalog",
                body = "It downloads on its own. Dues and balances below already work from your\u00A0SMS.",
                tone = Tone.Neutral,
                icon = CcIcons.Sparkle,
                modifier = Modifier.animateItem().gutter(),
            )
        }
    } else {
        val headline = state.headline
        if (headline == null) {
            item(key = "benefits-empty", contentType = "benefit-empty") {
                BenefitsEmptyCard(hasNewCards = state.unmappedCards > 0, onOpenCards = onOpenCards, modifier = Modifier.animateItem().gutter())
            }
        } else {
            item(key = "benefit-headline", contentType = "benefit-headline") {
                HeadlineCard(headline, onOpenBenefits, onOpenCard, Modifier.animateItem().gutter())
            }
            if (state.moreAvailable.isNotEmpty()) {
                gap("more-available")
                item(key = "more-available", contentType = "card-group") {
                    CardGroup(state.moreAvailable, Modifier.animateItem().gutter()) { t ->
                        ListRow(
                            headline = t.title,
                            supporting = t.summary,
                            leading = { IconTile(t.type.icon(), tone = Tone.Accent) },
                            trailing = { AnimatedCount(t.available, color = MaterialTheme.colorScheme.onSurface) },
                            onClick = onOpenBenefits,
                            onClickLabel = "Open benefits",
                        )
                    }
                }
            }
        }
    }

    if (state.attention.isNotEmpty()) {
        sectionHeader("attention", "Needs your attention")
        item(key = "attention", contentType = "card-group") {
            CardGroup(state.attention, Modifier.animateItem().gutter(), dividerInset = AttentionDividerInset) { a ->
                AttentionLine(a, onClick = if (a.kind == AttentionKind.REVIEW) onOpenReview else onOpenCards)
            }
        }
    }

    sectionHeader("dues", "Upcoming dues")
    item(key = "dues", contentType = if (state.dues.isEmpty()) "inline-empty" else "card-group") {
        if (state.dues.isEmpty()) {
            InlineEmpty("Nothing due in the next 45 days. Card bills appear here once a statement SMS arrives.", Modifier.animateItem().gutter())
        } else {
            CardGroup(state.dues, Modifier.animateItem().gutter(), dividerInset = DueDividerInset) { d -> DueLine(d) { onOpenCard(d.instrumentId) } }
        }
    }

    if (state.gatesInProgress.isNotEmpty()) {
        sectionHeader("gates", "Spend to unlock")
        state.gatesInProgress.forEachIndexed { i, g ->
            if (i > 0) gap("gate-$i")
            item(key = "gate-${g.instrumentId.value}-${g.title}", contentType = "gate") {
                GateCard(g, onClick = { onOpenCard(g.instrumentId) }, modifier = Modifier.animateItem().gutter())
            }
        }
    }

    sectionHeader("balances", "Balances")
    item(key = "balances", contentType = if (state.balances.isEmpty()) "inline-empty" else "card-group") {
        if (state.balances.isEmpty()) {
            InlineEmpty("Balances appear once a bank SMS states one.", Modifier.animateItem().gutter())
        } else {
            CardGroup(state.balances, Modifier.animateItem().gutter()) { b -> BalanceItem(b) { onOpenCard(b.instrumentId) } }
        }
    }
}

// ----- Benefits -----------------------------------------------------------------------------------------------------

/**
 * The screen's headline: how many of the leading benefit can be used now, then one row per card that contributes,
 * each with the engine's reason. The top part opens Benefits; each card row opens that card.
 */
@Composable
private fun HeadlineCard(
    total: BenefitTotalRow,
    onOpenBenefits: () -> Unit,
    onOpenCard: (InstrumentId) -> Unit,
    modifier: Modifier = Modifier,
) {
    val available = total.available > 0
    CcCard(modifier, contentPadding = PaddingValues(0.dp), spacing = 0.dp) {
        Column(
            Modifier
                .fillMaxWidth()
                .clickableRow(onOpenBenefits, "Open benefits")
                .padding(start = Spacing.lg, end = Spacing.lg, top = Spacing.lg, bottom = Spacing.lg),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconTile(total.type.icon(), tone = if (available) Tone.Accent else Tone.Neutral, size = 32.dp)
                Spacer(Modifier.width(Spacing.md))
                Text(
                    "Available now",
                    Modifier.weight(1f),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Icon(CcIcons.ChevronRight, contentDescription = null, Modifier.size(18.dp), tint = CcTheme.colors.inkFaint)
            }
            Spacer(Modifier.height(Spacing.md))
            Row(
                Modifier.clearAndSetSemantics { contentDescription = "${total.available} ${total.unit} available. ${total.summary}" },
                verticalAlignment = Alignment.Bottom,
            ) {
                AnimatedCount(
                    total.available,
                    Modifier.alignByBaseline(),
                    style = CcTheme.numbers.hero,
                    color = if (available) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.width(Spacing.sm + 2.dp))
                Text(
                    total.unit,
                    Modifier.alignByBaseline().weight(1f),
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.height(Spacing.xs))
            Text(total.summary, style = MaterialTheme.typography.bodySmall, color = CcTheme.colors.inkFaint)
        }
        total.byCard.forEach { c ->
            Hairline(Modifier.padding(start = Spacing.lg, end = Spacing.lg))
            ContributionLine(c, showCount = total.byCard.size > 1, showUntil = total.sharedUntil == null, onClick = { onOpenCard(c.instrumentId) })
        }
        if (total.byCard.isEmpty() && total.explanation.isNotEmpty() && !available) {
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

/** One card's share of the headline: glyph, card, the engine's reason, and its count with when it lapses. */
@Composable
private fun ContributionLine(c: ContributionRow, showCount: Boolean, showUntil: Boolean, onClick: () -> Unit) {
    ListRow(
        headline = c.shortName,
        supporting = c.reason,
        caption = if (showUntil) c.until.replaceFirstChar { it.uppercase() } else null,
        leading = { CardGlyph(c.last4.ifEmpty { "••••" }, seed = c.cardName) },
        trailing = if (showCount) {
            { Text(c.available.toString(), style = CcTheme.numbers.large, color = MaterialTheme.colorScheme.onSurface, maxLines = 1, softWrap = false) }
        } else null,
        onClick = onClick,
        onClickLabel = "Open card",
        showChevron = false,
    )
}

/** No benefit totals yet with the catalog installed: say how they appear, with the one action that makes them. */
@Composable
private fun BenefitsEmptyCard(hasNewCards: Boolean, onOpenCards: () -> Unit, modifier: Modifier = Modifier) {
    CcCard(modifier, contentPadding = PaddingValues(start = Spacing.lg, end = Spacing.lg, top = Spacing.lg, bottom = Spacing.sm), spacing = Spacing.sm) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconTile(CcIcons.Sparkle, size = 32.dp)
            Spacer(Modifier.width(Spacing.md))
            Text("No benefits to count yet", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurface)
        }
        Text(
            if (hasNewCards) "Match each detected card to its product, and lounge visits and other quotas appear\u00A0here."
            else "Lounge visits and other quotas appear here for cards matched to a\u00A0product.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Box(Modifier.fillMaxWidth().padding(end = 0.dp), contentAlignment = Alignment.CenterEnd) {
            TextAction("Choose cards", onOpenCards)
        }
    }
}

/** A gate still to meet this period: what it unlocks, on which card, and how far the spend is. */
@Composable
private fun GateCard(g: GateWatchRow, onClick: () -> Unit, modifier: Modifier = Modifier) {
    CcCard(modifier, onClick = onClick, onClickLabel = "Open card", spacing = Spacing.lg) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconTile(g.type.icon())
            Spacer(Modifier.width(Spacing.md))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(g.title, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurface, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(g.unlocks?.let { "$it · ${g.cardName}" } ?: g.cardName, style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
        ThresholdProgress(
            spent = g.gate.spent,
            threshold = g.gate.threshold,
            fraction = g.gate.fraction,
            met = g.gate.met,
            remaining = g.gate.remaining,
            window = g.gate.window,
        )
    }
}

// ----- Attention, dues, balances -------------------------------------------------------------------------------------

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

@Composable
private fun DueLine(d: DueRow, onClick: () -> Unit) {
    val month = remember(d.dueDate) { d.dueDate.month.getDisplayName(TextStyle.SHORT, Locale.ENGLISH) }
    DueLine(
        name = d.instrumentName,
        day = d.dueDate.dayOfMonth.toString(),
        month = month,
        whenText = d.whenText,
        amount = d.amount,
        minimumDue = d.minimumDue,
        predicted = d.predicted,
        urgency = remember(d.whenText) { dueUrgency(d.whenText) },
        onClick = onClick,
    )
}

@Composable
private fun BalanceItem(b: BalanceRow, onClick: () -> Unit) {
    // Deliberately plain: a balance that was re-anchored looks like any other (D47).
    BalanceLine(label = b.label, amount = b.amount, provenance = b.provenance, estimated = b.estimated, name = b.instrumentName, onClick = onClick)
}

/** Dividers start after the leading tile so rows read as one list. */
private val AttentionDividerInset = Spacing.lg + 40.dp + Spacing.md
private val DueDividerInset = Spacing.lg + 44.dp + Spacing.md

private fun Modifier.clickableRow(onClick: () -> Unit, label: String): Modifier =
    clickable(onClickLabel = label, onClick = onClick).semantics(mergeDescendants = true) {}

// ----- Loading ------------------------------------------------------------------------------------------------------

/** Skeleton laid out like the populated screen: headline card with card rows, then a grouped section. */
@Composable
internal fun HomeSkeleton(modifier: Modifier = Modifier) {
    Column(
        modifier.fillMaxWidth().clearAndSetSemantics { contentDescription = "Loading" },
        verticalArrangement = Arrangement.spacedBy(Spacing.md),
    ) {
        CcCard(Modifier.gutter(), contentPadding = PaddingValues(0.dp), spacing = 0.dp) {
            Column(Modifier.padding(Spacing.lg), verticalArrangement = Arrangement.spacedBy(Spacing.md)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(32.dp).skeleton(RoundedCornerShape(10.dp)))
                    Spacer(Modifier.width(Spacing.md))
                    SkeletonLine(0.3f, height = 12.dp)
                }
                Row(verticalAlignment = Alignment.Bottom) {
                    Box(Modifier.size(width = 34.dp, height = 40.dp).skeleton(RoundedCornerShape(8.dp)))
                    Spacer(Modifier.width(Spacing.md))
                    SkeletonLine(0.7f, Modifier.padding(bottom = 6.dp), height = 14.dp)
                }
                SkeletonLine(0.28f, height = 10.dp)
            }
            repeat(3) {
                Hairline(Modifier.padding(horizontal = Spacing.lg))
                SkeletonRow(seed = it)
            }
        }
        Spacer(Modifier.height(Spacing.md))
        SkeletonLine(0.4f, Modifier.gutter(), height = 14.dp)
        CcCard(Modifier.gutter(), contentPadding = PaddingValues(vertical = Spacing.xs), spacing = 0.dp) {
            SkeletonRow(seed = 2)
            Hairline(Modifier.padding(horizontal = Spacing.lg))
            SkeletonRow(seed = 3)
        }
    }
}

// ----- Previews -----------------------------------------------------------------------------------------------------

@Preview(name = "Home", widthDp = 360, heightDp = 1400)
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
