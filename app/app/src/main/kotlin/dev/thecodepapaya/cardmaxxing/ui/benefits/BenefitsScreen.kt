package dev.thecodepapaya.cardmaxxing.ui.benefits

import dev.thecodepapaya.cardmaxxing.ui.format.Format
import dev.thecodepapaya.cardmaxxing.ui.common.LocalOnline
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.thecodepapaya.cardmaxxing.shell.LocalShellNavigator
import dev.thecodepapaya.cardmaxxing.shell.TopLevelDestination
import dev.thecodepapaya.cardmaxxing.theme.LocalReduceMotion
import dev.thecodepapaya.cardmaxxing.theme.Motion
import dev.thecodepapaya.cardmaxxing.theme.Sizes
import dev.thecodepapaya.cardmaxxing.theme.Spacing
import dev.thecodepapaya.cardmaxxing.ui.carddetail.BenefitRowItem
import dev.thecodepapaya.cardmaxxing.ui.design.CcPreviews
import dev.thecodepapaya.cardmaxxing.ui.design.DisclosureRow
import dev.thecodepapaya.cardmaxxing.ui.design.EmptyState
import dev.thecodepapaya.cardmaxxing.ui.design.ErrorState
import dev.thecodepapaya.cardmaxxing.ui.design.GroupLabel
import dev.thecodepapaya.cardmaxxing.ui.design.PreviewSurface
import dev.thecodepapaya.cardmaxxing.ui.design.ScreenScaffold
import dev.thecodepapaya.cardmaxxing.ui.design.groupedItems
import dev.thecodepapaya.cardmaxxing.ui.design.gutter
import dev.thecodepapaya.cardmaxxing.ui.design.sectionHeader
import dev.thecodepapaya.cardmaxxing.ui.design.rememberHaptics
import dev.thecodepapaya.cardmaxxing.ui.preview.BenefitsPreviewData
import dev.thecodepapaya.cardmaxxing.ui.source.LocalUiEnv
import dev.thecodepapaya.cardmaxxing.ui.source.envFactory
import dev.thecodepapaya.cardmaxxing.core.model.BenefitType
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentId

/**
 * Benefits tab. [onOpenCards] opens the Cards tab, where the user says which cards they have; when the caller passes
 * none it goes through the shell's navigator, so those prompts always carry their action.
 */
@Composable
fun BenefitsRoute(onOpenCards: (() -> Unit)? = null) {
    val nav = LocalShellNavigator.current
    val openCards = onOpenCards ?: remember(nav) { { nav.openTab(TopLevelDestination.CARDS) } }
    val env = LocalUiEnv.current
    val vm: BenefitsViewModel = viewModel(factory = envFactory(env) { BenefitsViewModel(it) })
    val state by vm.state.collectAsStateWithLifecycle()
    BenefitsScreen(
        state,
        onQuery = vm::setQuery,
        onLog = vm::logVisit,
        onMessageShown = vm::messageShown,
        onRetry = vm::retry,
        onOpenCards = openCards,
    )
}

/**
 * The user's benefits, each fact said once. Top to bottom: lounge visits left (the hero), the way into the lounge finder
 * ([LoungeFinderSheet]), a slim notice for cards that still need an answer, what can be used now by kind with one row per card, what a little
 * more spending unlocks (closest first), what spending has earned, and everything else folded away.
 */
@Composable
fun BenefitsScreen(
    state: BenefitsUiState,
    onQuery: (String) -> Unit = {},
    onLog: (InstrumentId, BenefitType, String) -> Unit = { _, _, _ -> },
    onMessageShown: () -> Unit = {},
    onRetry: () -> Unit = {},
    onOpenCards: () -> Unit = {},
    listState: LazyListState = rememberLazyListState(),
    /** Row keys of benefit cards that start open (previews and screenshots). */
    initiallyExpanded: List<String> = emptyList(),
    /** Starts with the folded benefits open (previews and screenshots). */
    initiallyShowRest: Boolean = false,
) {
    var findingLounge by rememberSaveable { mutableStateOf(false) }
    var showRest by rememberSaveable { mutableStateOf(initiallyShowRest) }
    // Benefits the user opened to read more, by row key.
    var expanded by rememberSaveable { mutableStateOf(initiallyExpanded) }
    val snackbar = remember { SnackbarHostState() }
    val haptics = rememberHaptics()
    val online = LocalOnline.current
    // The search survives the app being killed in the background; the view model does not.
    var savedQuery by rememberSaveable { mutableStateOf(state.query) }
    LaunchedEffect(Unit) { if (savedQuery.isNotEmpty() && savedQuery != state.query) onQuery(savedQuery) }
    val search: (String) -> Unit = { savedQuery = it; onQuery(it) }
    LaunchedEffect(state.messageId, state.message) {
        state.message?.let {
            if (state.messageFailed) haptics.reject() else haptics.confirm()
            snackbar.showSnackbar(it)
            onMessageShown()
        }
    }
    val onToggle: (String) -> Unit = remember { { key -> expanded = if (key in expanded) expanded - key else expanded + key } }

    ScreenScaffold(title = "Benefits", listState = listState, snackbarHostState = snackbar) {
        when {
            state.loading -> item(key = "loading", contentType = "loading") { BenefitsSkeleton(Modifier.animateItem()) }
            state.error -> item(key = "error", contentType = "state") {
                ErrorState(
                    "We couldn't open your benefits",
                    "Try again. If it keeps happening, close the app and open it again.",
                    Modifier.animateItem().padding(top = Spacing.xxl),
                    onRetry = onRetry,
                )
            }
            !state.catalogReady && !online -> item(key = "no-catalog", contentType = "state") {
                EmptyState(
                    NO_BENEFITS_TITLE,
                    Format.noCardList(online = false),
                    Modifier.animateItem().padding(top = Spacing.xxl),
                )
            }
            // No list of cards on a phone that is connected: nothing to choose from, so nobody is asked to choose.
            state.isEmpty || !state.catalogReady -> item(key = "empty", contentType = "state") {
                val unnamed = state.unmappedCards > 0 && state.catalogReady
                EmptyState(
                    when {
                        unnamed && state.unmappedCards == 1 -> "Which card do you have?"
                        unnamed -> "Which cards do you have?"
                        state.hasCards -> NO_BENEFITS_TITLE
                        else -> "No cards yet"
                    },
                    when {
                        unnamed && state.unmappedCards == 1 -> "Choose your card to see its benefits."
                        unnamed -> "Choose your cards to see their benefits."
                        state.hasCards -> Format.noCardList(online = true) + " Their spending and bills are still\u00A0tracked."
                        else -> "Add a card to see its benefits."
                    },
                    Modifier.animateItem().padding(top = Spacing.xxl),
                    actionLabel = when {
                        unnamed -> "Choose"
                        state.hasCards -> null
                        else -> "Go to Cards"
                    },
                    onAction = onOpenCards,
                )
            }
            else -> content(state, { findingLounge = true }, onLog, onOpenCards, expanded, onToggle, showRest) { showRest = !showRest }
        }
    }

    LoungeFinderSheet(
        visible = findingLounge,
        state = state,
        onQuery = search,
        onDismiss = {
            findingLounge = false
            search("")
        },
    )
}

private const val NO_BENEFITS_TITLE = "No benefits to show yet"

private fun LazyListScope.content(
    state: BenefitsUiState,
    onFindLounge: () -> Unit,
    onLog: (InstrumentId, BenefitType, String) -> Unit,
    onOpenCards: () -> Unit,
    expanded: List<String>,
    onToggle: (String) -> Unit,
    showRest: Boolean,
    onToggleRest: () -> Unit,
) {
    if (state.summary.isNotEmpty()) {
        item(key = "summary", contentType = "summary") {
            LoungeHero(state.summary, Modifier.animateItem().gutter().padding(top = Spacing.sm))
        }
    }

    if (state.loungeTotal > 0) {
        item(key = "find-lounge", contentType = "notice") {
            FindLoungeRow(state.loungeTotal, onFindLounge, Modifier.animateItem().gutter().padding(top = if (state.summary.isEmpty()) Spacing.sm else Spacing.xl))
        }
    }

    if (state.unmappedCards > 0) {
        item(key = "unmapped", contentType = "notice") {
            UnmatchedNotice(state.unmappedCards, onOpenCards, Modifier.animateItem().gutter().padding(top = Spacing.md))
        }
    }

    if (state.entitlementsPending) {
        sectionHeader("ready", "Ready to use")
        item(key = "ready-pending", contentType = "loading") { PendingBenefits(Modifier.animateItem()) }
    }

    val ready = state.ready
    if (ready.isNotEmpty()) {
        sectionHeader("ready", "Ready to use")
        ready.forEach { group ->
            item(key = "ready-group-${group.title}", contentType = "group-label") { GroupLabel(group.title, Modifier.animateItem()) }
            groupedItems(group.rows, key = { it.key }, contentType = "ready", dividerInset = Spacing.lg + Sizes.cardGlyph + Spacing.md) { row ->
                ReadyRow(row, row.key in expanded, onToggle, onLog, logging = (row.instrumentId to row.type) in state.loggingUse)
            }
        }
    }

    benefitCards("close", "Spend to unlock", state.close, expanded, onToggle)
    benefitCards("earned", "Earned from your spending", state.earned, expanded, onToggle)

    val rest = state.rest
    if (rest.isNotEmpty()) {
        item(key = "rest-toggle", contentType = "disclosure") {
            DisclosureRow(
                if (rest.size == 1) "1 other benefit" else "${rest.size} other benefits",
                expanded = showRest,
                onToggle = onToggleRest,
                modifier = Modifier.animateItem().gutter().padding(top = Spacing.lg),
            )
        }
        if (showRest) {
            items(rest, key = { it.key }, contentType = { "benefit" }) { row ->
                // Rows of a lazy list cannot sit inside one AnimatedReveal, so each fades in on the same tokens.
                val reduce = LocalReduceMotion.current
                BenefitOnCard(
                    row,
                    expanded,
                    onToggle,
                    Modifier.animateItem(
                        fadeInSpec = if (reduce) null else Motion.enter(Motion.MEDIUM, delay = 60),
                        placementSpec = if (reduce) null else Motion.gentle(),
                        fadeOutSpec = if (reduce) null else Motion.exit(),
                    ),
                )
            }
        }
    }
}

private fun LazyListScope.benefitCards(key: String, title: String, rows: List<CardBenefitRow>, expanded: List<String>, onToggle: (String) -> Unit) {
    if (rows.isEmpty()) return
    sectionHeader(key, title)
    items(rows, key = { it.key }, contentType = { "benefit" }) { row -> BenefitOnCard(row, expanded, onToggle, Modifier.animateItem()) }
}

@Composable
private fun BenefitOnCard(row: CardBenefitRow, expanded: List<String>, onToggle: (String) -> Unit, modifier: Modifier = Modifier) {
    BenefitRowItem(
        row.benefit,
        expanded = row.key in expanded,
        onToggle = { onToggle(row.key) },
        modifier = modifier.gutter().padding(bottom = Spacing.md),
        cardLabel = row.cardLabel,
        cardName = row.cardName,
    )
}

@CcPreviews
@Composable
private fun BenefitsPreview() = PreviewSurface { BenefitsScreen(BenefitsPreviewData.populated) }

@CcPreviews
@Composable
private fun BenefitsLoadingPreview() = PreviewSurface { BenefitsScreen(BenefitsUiState()) }

@CcPreviews
@Composable
private fun BenefitsPartialPreview() = PreviewSurface { BenefitsScreen(BenefitsPreviewData.pending) }

@CcPreviews
@Composable
private fun BenefitsEmptyPreview() = PreviewSurface { BenefitsScreen(BenefitsPreviewData.noCards) }

@CcPreviews
@Composable
private fun BenefitsAllUnlistedPreview() = PreviewSurface { BenefitsScreen(BenefitsSamples.allUnlisted) }
