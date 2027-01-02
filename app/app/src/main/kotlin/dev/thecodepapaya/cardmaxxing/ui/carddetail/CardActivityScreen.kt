package dev.thecodepapaya.cardmaxxing.ui.carddetail

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentId
import dev.thecodepapaya.cardmaxxing.shell.LocalShellNavigator
import dev.thecodepapaya.cardmaxxing.theme.Spacing
import dev.thecodepapaya.cardmaxxing.ui.common.OwnMove
import dev.thecodepapaya.cardmaxxing.ui.common.accountKindLabel
import dev.thecodepapaya.cardmaxxing.ui.design.CcPreviews
import dev.thecodepapaya.cardmaxxing.ui.design.EmptyState
import dev.thecodepapaya.cardmaxxing.ui.design.ErrorState
import dev.thecodepapaya.cardmaxxing.ui.design.PreviewSurface
import dev.thecodepapaya.cardmaxxing.ui.design.ScreenScaffold
import dev.thecodepapaya.cardmaxxing.ui.design.TileRowInset
import dev.thecodepapaya.cardmaxxing.ui.design.groupedItems
import dev.thecodepapaya.cardmaxxing.ui.design.gutter
import dev.thecodepapaya.cardmaxxing.ui.design.loadingItem
import dev.thecodepapaya.cardmaxxing.ui.design.rememberHaptics
import dev.thecodepapaya.cardmaxxing.ui.design.sectionHeader
import dev.thecodepapaya.cardmaxxing.ui.design.showUsed
import dev.thecodepapaya.cardmaxxing.ui.preview.CardDetailSamples
import dev.thecodepapaya.cardmaxxing.ui.source.LocalUiEnv
import dev.thecodepapaya.cardmaxxing.ui.source.envFactory

@Composable
fun CardActivityRoute(instrumentId: InstrumentId) {
    val env = LocalUiEnv.current
    val nav = LocalShellNavigator.current
    val vm: CardActivityViewModel = viewModel(key = "activity-" + instrumentId.value, factory = envFactory(env) { CardActivityViewModel(it, instrumentId) })
    val state by vm.state.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val haptics = rememberHaptics()
    LaunchedEffect(state.messageId, state.message) {
        state.message?.let {
            if (state.messageFailed) haptics.reject() else haptics.confirm()
            val undo = state.undoMove
            if (snackbar.showUsed(it, undo != null)) undo?.let(vm::undoMove)
            vm.messageShown()
        }
    }
    CardActivityScreen(state, onBack = nav.back, onRetry = vm::retry, onSayMove = vm::sayMove, snackbarHostState = snackbar)
}

/**
 * Everything that happened on one card, account or wallet, newest first, a section a month (ui-design.md "All activity").
 * Opened by "See all" on Card detail, with the same rows, and the same sheet for money moved to the user's own.
 */
@Composable
fun CardActivityScreen(
    state: CardActivityUiState,
    onBack: (() -> Unit)? = null,
    onRetry: () -> Unit = {},
    onSayMove: (OwnMove) -> Unit = {},
    snackbarHostState: SnackbarHostState? = null,
) {
    var movedKey by rememberSaveable { mutableStateOf<String?>(null) }
    val moved = remember(state.months, movedKey) { movedKey?.let { key -> state.months.firstNotNullOfOrNull { m -> m.rows.firstOrNull { it.key == key } } } }
    ScreenScaffold(
        title = "All activity",
        // Blank while loading, so the list does not move down when the name arrives.
        subtitle = state.name.ifEmpty { if (state.loading) " " else null }?.let { name -> listOfNotNull(name, state.accountKind?.let { accountKindLabel(it) }).joinToString(" · ") },
        onBack = onBack,
        snackbarHostState = snackbarHostState,
    ) {
        when {
            state.loading -> loadingItem(rows = 7, hero = false)
            state.error -> item(key = "error", contentType = "state") {
                ErrorState(
                    title = "Couldn't load your activity",
                    body = "Give it another try.",
                    modifier = Modifier.animateItem().padding(top = Spacing.xxl),
                    onRetry = onRetry,
                )
            }
            state.notFound -> item(key = "not-found", contentType = "state") {
                EmptyState(
                    title = "This card is no longer here",
                    body = "Your other cards are in Cards.",
                    modifier = Modifier.animateItem().padding(top = Spacing.xxl),
                    actionLabel = if (onBack != null) "Go back" else null,
                    onAction = onBack,
                )
            }
            state.months.isEmpty() -> item(key = "empty", contentType = "state") {
                EmptyState(
                    title = "No activity yet",
                    body = "Payments show up here as your bank messages you about\u00A0them.",
                    modifier = Modifier.animateItem().padding(top = Spacing.xxl),
                )
            }
            else -> {
                // Above the list: nobody reads what stands under a few thousand rows.
                if (state.hasOwnMoves) item(key = "own-note", contentType = "note") { OwnMoveHint(Modifier.animateItem().gutter()) }
                state.months.forEach { month ->
                    sectionHeader(month.key, month.label)
                    groupedItems(month.rows, key = { "txn-" + it.key }, contentType = "txn", dividerInset = TileRowInset) { t ->
                        ActivityRow(t) { movedKey = it.key }
                    }
                }
            }
        }
    }
    OwnMoveSheetHost(moved, onDismiss = { movedKey = null }, onSay = onSayMove)
}

@CcPreviews
@Composable
private fun CardActivityPreview() {
    PreviewSurface { Box(Modifier.height(1000.dp)) { CardActivityScreen(CardDetailSamples.activity, onBack = {}) } }
}
