package dev.thecodepapaya.cardmaxxing.ui.benefits

import androidx.compose.foundation.layout.Column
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
import dev.thecodepapaya.cardmaxxing.theme.Spacing
import dev.thecodepapaya.cardmaxxing.ui.design.CcIcons
import dev.thecodepapaya.cardmaxxing.ui.design.CcPreviews
import dev.thecodepapaya.cardmaxxing.ui.design.EmptyState
import dev.thecodepapaya.cardmaxxing.ui.design.ErrorState
import dev.thecodepapaya.cardmaxxing.ui.design.GroupLabel
import dev.thecodepapaya.cardmaxxing.ui.design.InlineEmpty
import dev.thecodepapaya.cardmaxxing.ui.design.PreviewSurface
import dev.thecodepapaya.cardmaxxing.ui.design.ScreenScaffold
import dev.thecodepapaya.cardmaxxing.ui.design.SearchField
import dev.thecodepapaya.cardmaxxing.ui.design.TextAction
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
 * Benefits tab. [onOpenCards] opens the Cards tab, where cards are matched to catalog products; when the caller passes
 * none it goes through the shell's navigator, so the "match your cards" prompts always carry their action.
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
 * Every entitlement across the user's cards with the engine's reason for it, the lounges those cards open, and a
 * one-tap log of a lounge visit (D24). Reading order, top to bottom: the hero (airport and railway visits available
 * now), a slim notice for unmatched cards, each lounge benefit by card as a compact card whose reason opens on tap,
 * other benefits, then the lounge directory, which is the longest and least urgent.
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
) {
    // Long lounge runs open collapsed; a search always shows every match.
    var showAllLounges by rememberSaveable { mutableStateOf(false) }
    // Benefit cards the user opened to read the engine's reason (progressive disclosure), by row key.
    var expanded by rememberSaveable { mutableStateOf(initiallyExpanded) }
    val snackbar = remember { SnackbarHostState() }
    val haptics = rememberHaptics()
    LaunchedEffect(state.message) {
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
                    "Couldn't load your benefits",
                    "Something went wrong reading the data on this phone. Nothing was lost.",
                    Modifier.animateItem().padding(top = Spacing.xxl),
                    onRetry = onRetry,
                )
            }
            !state.catalogReady -> item(key = "no-catalog", contentType = "state") {
                EmptyState(
                    "Card catalog on its way",
                    "Lounge visits, milestones and fee waivers appear once the card catalog downloads. It downloads in the background on the next sync.",
                    Modifier.animateItem().padding(top = Spacing.xxl),
                    icon = CcIcons.Refresh,
                )
            }
            state.isEmpty -> item(key = "empty", contentType = "state") {
                val unmatched = state.unmappedCards > 0
                EmptyState(
                    if (unmatched) "Match your cards to see benefits" else "No benefits yet",
                    if (unmatched) "Choose which card each of yours is. Its lounge visits, milestones and fee waivers then show up here."
                    else "Cards appear once a bank SMS mentions them. Their lounge visits, milestones and fee waivers then show up here.",
                    Modifier.animateItem().padding(top = Spacing.xxl),
                    icon = CcIcons.Benefits,
                    actionLabel = if (unmatched) "Open Cards" else null,
                    onAction = onOpenCards,
                )
            }
            else -> content(state, onQuery, onLog, onOpenCards, expanded, onToggle, showAllLounges) { showAllLounges = true }
        }
    }
}

private fun LazyListScope.content(
    state: BenefitsUiState,
    onQuery: (String) -> Unit,
    onLog: (InstrumentId, BenefitType, String) -> Unit,
    onOpenCards: () -> Unit,
    expanded: List<String>,
    onToggle: (String) -> Unit,
    showAllLounges: Boolean,
    onShowAllLounges: () -> Unit,
) {
    if (state.summary.isNotEmpty()) {
        item(key = "summary", contentType = "summary") {
            LoungeHero(state.summary, Modifier.animateItem().gutter().padding(top = Spacing.sm))
        }
    }

    if (state.unmappedCards > 0) {
        item(key = "unmapped", contentType = "notice") {
            UnmatchedNotice(state.unmappedCards, onOpenCards, Modifier.animateItem().gutter().padding(top = Spacing.xl))
        }
    }

    if (state.entitlementsPending) {
        sectionHeader("visits", "Lounge visits")
        item(key = "visits-pending", contentType = "loading") { PendingBenefits(Modifier.animateItem()) }
    } else if (state.loungeEntitlements.isNotEmpty()) {
        sectionHeader("visits", "Lounge visits")
        items(state.loungeEntitlements, key = { it.key }, contentType = { "benefit" }) { row ->
            CardBenefitItem(row, row.key in expanded, onToggle, onLog, Modifier.animateItem().gutter().padding(bottom = Spacing.md))
        }
    }

    if (state.otherBenefits.isNotEmpty()) {
        sectionHeader("other", "Other benefits")
        items(state.otherBenefits, key = { it.key }, contentType = { "benefit" }) { row ->
            CardBenefitItem(row, row.key in expanded, onToggle, onLog, Modifier.animateItem().gutter().padding(bottom = Spacing.md))
        }
    }

    if (state.loungeTotal > 0) {
        sectionHeader("lounges", "Lounges your cards open")
        if (state.loungeTotal > SEARCH_FROM || state.query.isNotEmpty()) {
            item(key = "lounge-search", contentType = "search") {
                SearchField(state.query, onQuery, "City, airport or station code", Modifier.animateItem().gutter().padding(top = Spacing.xs, bottom = Spacing.xs))
            }
        }
        if (state.loungeGroups.isEmpty()) {
            item(key = "lounge-none", contentType = "inline-empty") {
                InlineEmpty("No lounge matches \u201c${state.query.trim()}\u201d. Try a city, an airport code such as BLR, or a station code.",
                    Modifier.animateItem().gutter().padding(top = Spacing.sm))
            }
        }
        val collapse = !showAllLounges && state.query.isBlank()
        state.loungeGroups.forEach { group ->
            item(key = "lounge-group-${group.key}", contentType = "group-label") {
                GroupLabel(group.title, Modifier.animateItem(), trailing = group.rows.size.toString())
            }
            val rows = if (collapse && group.rows.size > LOUNGES_COLLAPSED + 1) group.rows.take(LOUNGES_COLLAPSED) else group.rows
            groupedItems(rows, key = { "lounge-" + it.id }, contentType = "lounge", dividerInset = LOUNGE_DIVIDER_INSET) { row ->
                LoungeListRow(row)
            }
            if (rows.size < group.rows.size) {
                item(key = "lounge-more-${group.key}", contentType = "more") {
                    TextAction(
                        "Show all ${group.rows.size} ${group.title.lowercase()} lounges",
                        onShowAllLounges,
                        Modifier.animateItem().gutter().padding(top = Spacing.xs),
                    )
                }
            }
        }
    }
}

/** The search field appears once the lounge list is longer than this. */
private const val SEARCH_FROM = 4

/** Lounges shown per group before "Show all"; a group only one longer shows whole rather than hide one row. */
private const val LOUNGES_COLLAPSED = 6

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
