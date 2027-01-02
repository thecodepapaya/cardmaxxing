package dev.thecodepapaya.cardmaxxing.ui.spend

import dev.thecodepapaya.cardmaxxing.theme.TileShape
import dev.thecodepapaya.cardmaxxing.theme.ControlShape
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.layout
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentId
import dev.thecodepapaya.cardmaxxing.core.model.Paise
import dev.thecodepapaya.cardmaxxing.core.model.Rail
import dev.thecodepapaya.cardmaxxing.shell.LocalShellNavigator
import dev.thecodepapaya.cardmaxxing.shell.TopLevelDestination
import dev.thecodepapaya.cardmaxxing.theme.CcTheme
import dev.thecodepapaya.cardmaxxing.theme.LocalReduceMotion
import dev.thecodepapaya.cardmaxxing.theme.Motion
import dev.thecodepapaya.cardmaxxing.theme.Radii
import dev.thecodepapaya.cardmaxxing.theme.Sizes
import dev.thecodepapaya.cardmaxxing.theme.Spacing
import dev.thecodepapaya.cardmaxxing.ui.common.accountKindLabel
import dev.thecodepapaya.cardmaxxing.ui.design.AmountTone
import dev.thecodepapaya.cardmaxxing.ui.design.AnimatedMoneyText
import dev.thecodepapaya.cardmaxxing.ui.design.BreakdownRow
import dev.thecodepapaya.cardmaxxing.ui.design.LeadNameDigits
import dev.thecodepapaya.cardmaxxing.ui.design.CcBottomSheet
import dev.thecodepapaya.cardmaxxing.ui.design.CcIcons
import dev.thecodepapaya.cardmaxxing.ui.design.ChipRow
import dev.thecodepapaya.cardmaxxing.ui.design.ChoiceRow
import dev.thecodepapaya.cardmaxxing.ui.design.ContentSwap
import dev.thecodepapaya.cardmaxxing.ui.design.EmptyState
import dev.thecodepapaya.cardmaxxing.ui.design.ErrorState
import dev.thecodepapaya.cardmaxxing.ui.design.MoneyHeadline
import dev.thecodepapaya.cardmaxxing.ui.design.MoneyText
import dev.thecodepapaya.cardmaxxing.ui.design.Monogram
import dev.thecodepapaya.cardmaxxing.ui.design.PickerChip
import dev.thecodepapaya.cardmaxxing.ui.design.PickerSheetContent
import dev.thecodepapaya.cardmaxxing.ui.design.PrimaryButton
import dev.thecodepapaya.cardmaxxing.ui.design.pickerGroupLabel
import dev.thecodepapaya.cardmaxxing.ui.design.PreviewSurface
import dev.thecodepapaya.cardmaxxing.ui.design.RowTitle
import dev.thecodepapaya.cardmaxxing.ui.design.ScreenScaffold
import dev.thecodepapaya.cardmaxxing.ui.design.SegmentedControl
import dev.thecodepapaya.cardmaxxing.ui.design.SkeletonLine
import dev.thecodepapaya.cardmaxxing.ui.design.Tone
import dev.thecodepapaya.cardmaxxing.ui.design.AnimatedReveal
import dev.thecodepapaya.cardmaxxing.ui.design.CcCard
import dev.thecodepapaya.cardmaxxing.ui.design.Hairline
import dev.thecodepapaya.cardmaxxing.ui.design.TextAction
import dev.thecodepapaya.cardmaxxing.ui.design.LocalSheetClose
import dev.thecodepapaya.cardmaxxing.ui.design.SheetSubject
import dev.thecodepapaya.cardmaxxing.ui.design.showUsed
import dev.thecodepapaya.cardmaxxing.ui.common.OwnMove
import dev.thecodepapaya.cardmaxxing.ui.design.rowClick
import dev.thecodepapaya.cardmaxxing.ui.design.SectionTitle
import dev.thecodepapaya.cardmaxxing.ui.design.reflowItem
import dev.thecodepapaya.cardmaxxing.ui.design.gutter
import dev.thecodepapaya.cardmaxxing.ui.design.rememberHaptics
import dev.thecodepapaya.cardmaxxing.ui.design.skeleton
import dev.thecodepapaya.cardmaxxing.ui.common.rememberSmsAccess
import dev.thecodepapaya.cardmaxxing.ui.format.Format
import dev.thecodepapaya.cardmaxxing.ui.preview.FakeData
import dev.thecodepapaya.cardmaxxing.ui.source.LocalUiEnv
import kotlinx.coroutines.delay
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedTextField
import androidx.compose.ui.platform.testTag

@Composable
fun SpendRoute(onAddCard: (() -> Unit)? = null) {
    val env = LocalUiEnv.current
    val nav = LocalShellNavigator.current
    // The filters are saved with the screen, so they are still picked after Android reclaims the app.
    val vm: SpendViewModel = viewModel(factory = viewModelFactory { initializer { SpendViewModel(env, saved = createSavedStateHandle()) } })
    val state by vm.state.collectAsStateWithLifecycle()
    val sms = rememberSmsAccess(vm::smsAllowed)
    val snackbar = remember { SnackbarHostState() }
    val haptics = rememberHaptics()
    LaunchedEffect(state.messageId, state.message) {
        // Clear the message only after the snackbar is gone: clearing it first restarts this effect, which cancels
        // the snackbar before anyone can read it.
        state.message?.let {
            if (state.messageIsError) haptics.reject() else haptics.confirm()
            val undoMove = state.undoMove
            val undone = snackbar.showUsed(it, undoMove != null)
            vm.messageShown()
            if (undone) undoMove?.let(vm::undoMove)
        }
    }
    SpendScreen(
        state = state,
        onPeriod = vm::setPeriod,
        onInstrument = vm::setInstrument,
        onRail = vm::setRail,
        onCategory = vm::setCategoryFilter,
        onClearFilters = vm::clearFilters,
        onRetry = vm::retry,
        onSetCategory = vm::setCategory,
        onSetRupees = vm::setRupees,
        onSayMove = vm::sayMove,
        snackbarHostState = snackbar,
        smsOff = sms.off,
        onTurnOnSms = sms.turnOn,
        onAddCard = onAddCard ?: { nav.openTab(TopLevelDestination.CARDS) },
    )
}

/** Which choice sheet is open. Saved across configuration changes. */
private enum class SpendSheet { Period, Card, Rail, Category, CategoryFilter }

/** The views of "Where it went": on what, with which card, and how it was paid. */
private enum class Breakdown(val label: String) { Category("Category"), Card("Card"), Payment("Payment") }

/** How many breakdown rows show before "See all". */
private const val BREAKDOWN_PREVIEW = 5

/** How long the picked category stays visible in the sheet (the radio moving) before the sheet closes. */
private const val PICK_HOLD_MS = 220L

/**
 * How much was spent, then where it went, then each payment (ui-design.md). The total leads as the one hero and counts
 * to every new value when a filter changes; the filters sit right under it. Below, one "Where it went" breakdown with
 * a Category/Card/Payment switch, whose rows each narrow the screen to that one, then an airy list of payments straight on the canvas, grouped under day headers.
 * Tapping a payment corrects its merchant's category for good (P1). [initialBreakdown] is a [Breakdown] ordinal.
 */
@Composable
fun SpendScreen(
    state: SpendUiState,
    onPeriod: (SpendPeriod) -> Unit = {},
    onInstrument: (InstrumentId?) -> Unit = {},
    onRail: (Rail?) -> Unit = {},
    onClearFilters: () -> Unit = {},
    onRetry: () -> Unit = {},
    onSetCategory: (SpendTxn, String?) -> Unit = { _, _ -> },
    snackbarHostState: SnackbarHostState? = null,
    initialBreakdown: Int = 0,
    initialShowAll: Boolean = false,
    onCategory: (String?) -> Unit = {},
    smsOff: Boolean = false,
    onTurnOnSms: () -> Unit = {},
    onAddCard: () -> Unit = {},
    onSetRupees: (SpendTxn, Paise?) -> Unit = { _, _ -> },
    /** The way back from "This was a spend" (P98). */
    onSayMove: (OwnMove) -> Unit = {},
) {
    var sheet by rememberSaveable { mutableStateOf<SpendSheet?>(null) }
    var categoryTxnId by rememberSaveable { mutableStateOf<String?>(null) }
    var breakdown by rememberSaveable { mutableStateOf(initialBreakdown) }
    var showAll by rememberSaveable { mutableStateOf(initialShowAll) }

    ScreenScaffold(title = "Spend", snackbarHostState = snackbarHostState) {
        when {
            state.loading -> item(key = "loading", contentType = "loading") { SpendSkeleton(Modifier.animateItem()) } // The default, slower fade: a cross-fade with the content rising in.
            state.error -> item(key = "error", contentType = "state") {
                ErrorState(
                    title = "Couldn't load your spends",
                    body = "Give it another try.",
                    onRetry = onRetry,
                    modifier = reflowItem().padding(top = Spacing.xxl),
                )
            }
            !state.hasAnyActivity -> item(key = "first-run", contentType = "state") {
                SpendEmpty(smsOff, onTurnOnSms, onAddCard, reflowItem().padding(top = Spacing.xxl))
            }
            else -> populated(
                state,
                openSheet = { sheet = it },
                openCategory = { categoryTxnId = it.id; sheet = SpendSheet.Category },
                onInstrument = onInstrument,
                onRail = onRail,
                onCategory = onCategory,
                onClearFilters = onClearFilters,
                breakdown = breakdown,
                onBreakdown = { breakdown = it; showAll = false },
                showAll = showAll,
                onToggleAll = { showAll = !showAll },
            )
        }
    }

    // Only `onDismiss` removes a sheet. A choice closes it through [LocalSheetClose], so it slides away instead of
    // vanishing in the frame the choice is made.
    val dismiss = { sheet = null }
    when (sheet) {
        null -> Unit
        SpendSheet.Period -> CcBottomSheet(dismiss) {
            val close = LocalSheetClose.current ?: dismiss
            PeriodSheet(state) { onPeriod(it); close() }
        }
        SpendSheet.Card -> CcBottomSheet(dismiss) {
            val close = LocalSheetClose.current ?: dismiss
            CardSheet(state) { onInstrument(it); close() }
        }
        SpendSheet.Rail -> CcBottomSheet(dismiss) {
            val close = LocalSheetClose.current ?: dismiss
            RailSheet(state) { onRail(it); close() }
        }
        SpendSheet.CategoryFilter -> CcBottomSheet(dismiss) {
            val close = LocalSheetClose.current ?: dismiss
            CategoryFilterSheet(state) { onCategory(it); close() }
        }
        SpendSheet.Category -> {
            val live = remember(state.transactions, categoryTxnId) { state.transactions.firstOrNull { it.id == categoryTxnId } }
            // Kept so the sheet still has its content while it slides away, should the row disappear under it.
            val held = remember(categoryTxnId) { arrayOfNulls<SpendTxn>(1) }
            if (live != null) held[0] = live
            val txn = held[0]
            // Not while loading: a restored screen has no rows yet, and its sheet must wait for them.
            val gone = !state.loading && live == null
            if (txn == null) {
                // Closed as an effect, never during composition.
                LaunchedEffect(gone) { if (gone) dismiss() }
            } else {
                CcBottomSheet(dismiss) {
                    val close = LocalSheetClose.current ?: dismiss
                    LaunchedEffect(gone) { if (gone) close() }
                    CategorySheet(txn, state.categoryChoices, onRupees = { onSetRupees(txn, it); close() }, onMove = { onSayMove(it); close() }) { picked ->
                        if (picked != txn.categoryId) onSetCategory(txn, picked)
                        close()
                    }
                }
            }
        }
    }
}

private fun LazyListScope.populated(
    state: SpendUiState,
    openSheet: (SpendSheet) -> Unit,
    openCategory: (SpendTxn) -> Unit,
    onInstrument: (InstrumentId?) -> Unit,
    onRail: (Rail?) -> Unit,
    onCategory: (String?) -> Unit,
    onClearFilters: () -> Unit,
    breakdown: Int,
    onBreakdown: (Int) -> Unit,
    showAll: Boolean,
    onToggleAll: () -> Unit,
) {
    val f = state.filters
    item(key = "hero", contentType = "hero") {
        MoneyHeadline(
            label = state.heroLabel,
            amount = state.total,
            caption = state.heroCaption,
            note = state.heroNote,
            modifier = reflowItem().gutter().padding(top = Spacing.xs, bottom = Spacing.md),
        )
    }
    item(key = "filters", contentType = "filters") {
        FilterRow(state, openSheet, onClearFilters, reflowItem())
    }

    if (state.transactions.isEmpty()) {
        item(key = "period-empty", contentType = "state") {
            // Keep "1 – 23 Dec" on one line when the sentence wraps.
            val window = state.window.replace(' ', '\u00A0')
            EmptyState(
                title = "No spends to show",
                body = if (state.filtered) "Nothing matches your choices for\u00A0$window."
                else "Nothing found for $window. Try a longer\u00A0period.",
                actionLabel = if (state.filtered) "Show all spends" else null,
                onAction = if (state.filtered) onClearFilters else null,
                modifier = reflowItem(),
            )
        }
        return
    }

    val views = buildList {
        if (f.category == null && state.byCategory.isNotEmpty()) add(Breakdown.Category)
        if (f.instrumentId == null && state.byCard.size > 1) add(Breakdown.Card)
        if (f.rail == null && state.byRail.size > 1) add(Breakdown.Payment)
    }
    if (views.isNotEmpty()) {
        // By ordinal, not position: picking a card removes the Card view and falls back to categories.
        val view = views.firstOrNull { it.ordinal == breakdown } ?: views.first()
        val all = when (view) {
            Breakdown.Category -> state.byCategory
            Breakdown.Card -> state.byCard
            Breakdown.Payment -> state.byRail
        }
        val more = all.size > BREAKDOWN_PREVIEW
        item(key = "header-breakdown", contentType = "section-header") {
            SectionTitle(
                "Where it went", reflowItem(),
                actionLabel = if (more) (if (showAll) "Show less" else "See all") else null,
                onAction = if (more) onToggleAll else null,
            )
        }
        if (views.size > 1) {
            item(key = "breakdown-switch", contentType = "switch") {
                SegmentedControl(
                    options = views.map { it.label },
                    selectedIndex = views.indexOf(view),
                    onSelect = { onBreakdown(views[it].ordinal) },
                    modifier = reflowItem().gutter().padding(bottom = Spacing.md),
                    description = "Show spends by",
                )
            }
        }
        item(key = "breakdown", contentType = "breakdown") {
            BreakdownCard(
                view, all, showAll,
                // Every row narrows the screen to that one.
                onPick = { shown, key ->
                    when (shown) {
                        Breakdown.Category -> onCategory(key)
                        Breakdown.Card -> onInstrument(InstrumentId(key))
                        Breakdown.Payment -> onRail(Rail.valueOf(key))
                    }
                },
                modifier = reflowItem().gutter(),
            )
        }
    }

    item(key = "header-transactions", contentType = "section-header") { SectionTitle("All payments", reflowItem()) }
    state.days.forEachIndexed { i, day ->
        item(key = "day-${day.key}", contentType = "day") { DayHeader(day, first = i == 0, reflowItem()) }
        // One lazy item per transaction, keyed by id: a filter change slides the survivors into place and fades the
        // rest out; a category correction keeps the row and swaps only its label.
        items(day.transactions, key = { "txn-" + it.id }, contentType = { "txn" }) { t ->
            TxnRow(t, onClick = if (t.opens) ({ openCategory(t) }) else null, modifier = reflowItem())
        }
    }
    if (state.hiddenCount > 0) {
        item(key = "more", contentType = "note") {
            Text(
                "Showing your latest ${SpendPresenter.MAX_TRANSACTIONS}. Pick a shorter period or one card to see the\u00A0rest.",
                reflowItem().fillMaxWidth().gutter().padding(top = Spacing.lg),
                style = MaterialTheme.typography.bodySmall,
                color = CcTheme.colors.inkFaint,
                textAlign = TextAlign.Center,
            )
        }
    }
    if (state.count > 0) footnote()
}

/** Nothing spent that the app knows of. With SMS access off nothing ever will be, so it says so and offers both ways on. */
@Composable
private fun SpendEmpty(smsOff: Boolean, onTurnOnSms: () -> Unit, onAddCard: () -> Unit, modifier: Modifier = Modifier) {
    if (!smsOff) {
        EmptyState(
            title = "Your spends will show here",
            body = "They appear when your bank texts you about a card or UPI\u00A0payment.",
            modifier = modifier,
        )
        return
    }
    Column(modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        EmptyState(
            title = "Your spends will show here",
            body = "They come from your bank messages, so turn on SMS access. Or add a card to see its\u00A0benefits.",
            actionLabel = "Turn on SMS access",
            onAction = onTurnOnSms,
        )
        // Pulled up into the empty state's own bottom padding, so the two actions read as a pair.
        TextAction("Add a card", onAddCard, Modifier.offset(y = -Spacing.xl), tone = Tone.Neutral)
    }
}

private fun LazyListScope.footnote() {
    item(key = "footnote", contentType = "note") {
        Text(
            "Refunds are taken off. Card bill payments, transfers to your own accounts and wallets, and bank fees aren't\u00A0counted.",
            reflowItem().fillMaxWidth().padding(horizontal = Spacing.xxl).padding(top = Spacing.xl),
            style = MaterialTheme.typography.bodySmall,
            color = CcTheme.colors.inkFaint,
            textAlign = TextAlign.Center,
        )
    }
}

/**
 * The breakdown as one card. A filter or view change cross-fades all its rows together on the card, which stays put and
 * changes height, so it never falls apart into rows on the move; "See all" unfolds the rest in place.
 */
@Composable
private fun BreakdownCard(view: Breakdown, rows: List<AmountRow>, showAll: Boolean, onPick: (Breakdown, String) -> Unit, modifier: Modifier = Modifier) {
    CcCard(modifier, contentPadding = PaddingValues(vertical = Spacing.xs), spacing = 0.dp) {
        ContentSwap(view to rows, label = "breakdown") { (shown, all) ->
            Column {
                all.take(BREAKDOWN_PREVIEW).forEachIndexed { i, r ->
                    if (i > 0) Hairline(Modifier.padding(horizontal = Spacing.lg))
                    BreakdownLine(r) { onPick(shown, r.key) }
                }
                if (all.size > BREAKDOWN_PREVIEW) AnimatedReveal(showAll) {
                    Column {
                        all.drop(BREAKDOWN_PREVIEW).forEach { r ->
                            Hairline(Modifier.padding(horizontal = Spacing.lg))
                            BreakdownLine(r) { onPick(shown, r.key) }
                        }
                    }
                }
            }
        }
    }
}

/** One breakdown row: a button, ending in the chevron every row that leads somewhere has. */
@Composable
private fun BreakdownLine(r: AmountRow, onClick: () -> Unit) {
    val spoken = listOf(r.label, r.amount, r.share).filter { it.isNotEmpty() }.joinToString(", ")
    Row(
        Modifier
            .fillMaxWidth()
            .rowClick(onClick, "Show only ${r.label}")
            .semantics(mergeDescendants = true) {
                role = Role.Button
                contentDescription = spoken
            },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BreakdownRow(
            r.name, r.amount, r.fraction, r.seriesIndex,
            // The row above speaks for it: one stop for TalkBack, not two.
            modifier = Modifier.weight(1f).clearAndSetSemantics {},
            share = r.share,
            contentPadding = PaddingValues(start = Spacing.lg, end = Spacing.sm, top = Spacing.md, bottom = Spacing.md),
            digits = r.digits,
        )
        Icon(CcIcons.ChevronRight, contentDescription = null, Modifier.size(18.dp), tint = CcTheme.colors.inkFaint)
        Spacer(Modifier.width(Spacing.md))
    }
}

// ----- Filters --------------------------------------------------------------------------------------------------------

/**
 * The period and card as [PickerChip]s in a [ChipRow] (ui-design.md "Chip"); the category and the way of paying join them
 * only once picked in "Where it went". A non-default choice is solid ink. While anything but the period is picked, a round
 * clear button grows in at the start of the row.
 */
@Composable
private fun FilterRow(state: SpendUiState, openSheet: (SpendSheet) -> Unit, onClearFilters: () -> Unit, modifier: Modifier = Modifier) {
    val f = state.filters
    val reduce = LocalReduceMotion.current
    ChipRow(modifier) {
        // One child with its own spacing: the button's gap grows and shrinks with it instead of popping.
        Row(verticalAlignment = Alignment.CenterVertically) {
            AnimatedVisibility(
                visible = state.filtered,
                enter = if (reduce) EnterTransition.None
                else fadeIn(Motion.enter(Motion.MEDIUM)) + expandHorizontally(Motion.gentle(), expandFrom = Alignment.Start, clip = false),
                exit = if (reduce) ExitTransition.None
                else fadeOut(Motion.exit(Motion.SHORT)) + shrinkHorizontally(Motion.exit(Motion.MEDIUM), shrinkTowards = Alignment.Start, clip = false),
            ) {
                Row {
                    ClearFiltersButton(onClearFilters) // clip = false: the button's 48dp target spills past the circle.
                    Spacer(Modifier.width(Spacing.sm))
                }
            }
            PickerChip(f.period.label, "Period", onClick = { openSheet(SpendSheet.Period) })
        }
        // Before the card, so the chip a tap in "Where it went" just added is in view and not past the edge.
        if (f.category != null) PickerChip(state.categoryLabel, "Category", onClick = { openSheet(SpendSheet.CategoryFilter) }, active = true)
        if (f.rail != null) PickerChip(state.railLabel, "Paid by", onClick = { openSheet(SpendSheet.Rail) }, active = true)
        // Wider than other chips: the presenter has already cut a long name, so its digits show whole.
        PickerChip(state.cardLabel, "Card", onClick = { openSheet(SpendSheet.Card) }, active = f.instrumentId != null, maxLabelWidth = 300.dp)
    }
}

/**
 * One tap back to every card, category and rail: a surface-2 square as tall as a chip, in a 48dp target. The press shows on the
 * square only, as on a chip. It lays out as wide as the square, so the square sits on the gutter and the next chip is
 * the usual 8dp away.
 */
@Composable
private fun ClearFiltersButton(onClick: () -> Unit) {
    val s = MaterialTheme.colorScheme
    val source = remember { MutableInteractionSource() }
    val haptics = rememberHaptics()
    Box(
        Modifier
            .layout { measurable, constraints ->
                val p = measurable.measure(constraints.copy(minWidth = 0))
                val visual = Sizes.chip.roundToPx()
                layout(visual, p.height) { p.placeRelative(-(p.width - visual) / 2, 0) }
            }
            .size(Sizes.touch)
            .clickable(interactionSource = source, indication = null, role = Role.Button) { haptics.tap(); onClick() }
            .semantics { contentDescription = "Show all spends" },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier.size(Sizes.chip).clip(ControlShape).indication(source, LocalIndication.current).background(s.surfaceContainer),
            contentAlignment = Alignment.Center,
        ) {
            Icon(CcIcons.Close, contentDescription = null, Modifier.size(Sizes.iconSmall), tint = s.onSurface)
        }
    }
}

// ----- Transactions ---------------------------------------------------------------------------------------------------

/**
 * A day above its transactions: the day in the card-title style on the left, the day's net on the right (counting to
 * its new value when a filter changes). A heading, so TalkBack users can jump from day to day. The [first] one sits right
 * under the section title.
 */
@Composable
private fun DayHeader(day: SpendDay, first: Boolean, modifier: Modifier = Modifier) {
    Row(
        modifier.fillMaxWidth().gutter().padding(top = if (first) 0.dp else Spacing.xl, bottom = Spacing.xs).heightIn(min = Sizes.touch - Spacing.sm)
            .semantics(mergeDescendants = true) { heading() },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            day.label,
            Modifier.weight(1f).padding(end = Spacing.md),
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        AnimatedMoneyText(
            day.total,
            style = CcTheme.numbers.small.copy(fontSize = MaterialTheme.typography.bodyMedium.fontSize),
            tone = if (day.credit) AmountTone.Credit else AmountTone.Muted,
        )
    }
}

/**
 * One transaction, straight on the canvas (no card, no hairline): merchant monogram in its category's colour; merchant over "category · card"
 * (or "category · time" with one card picked); the amount. How it was paid is in the sheet a tap opens. The category label cross-fades when corrected.
 * The press surface is inset to the gutter minus 8dp, so the content still lines up with the headers.
 */
@Composable
private fun TxnRow(t: SpendTxn, onClick: (() -> Unit)?, modifier: Modifier = Modifier) {
    val s = MaterialTheme.colorScheme
    Row(
        modifier
            .fillMaxWidth()
            .padding(horizontal = Spacing.gutter - Spacing.sm)
            .clip(RoundedCornerShape(Radii.md))
            .rowClick(onClick, when {
                t.rupees != null -> "Enter the rupee amount"
                t.canRecategorise -> "Change category"
                else -> OwnMove.CLICK_LABEL
            })
            .semantics(mergeDescendants = true) {}
            .heightIn(min = Sizes.rowTwoLine)
            .padding(horizontal = Spacing.sm, vertical = Spacing.md),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Monogram(t.title, seriesIndex = t.categorySeries)
        Spacer(Modifier.width(Spacing.md))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Spacing.xxs)) {
            RowTitle(t.title)
            // The whole line cross-fades when the category changes; the card half is identical, so only the
            // category visibly swaps. One line while it fits; else the card moves whole to a second line, and its last
            // four never ellipsize.
            ContentSwap(t.categoryLabel, label = "category") { category ->
                LeadNameDigits(
                    category, t.detailName, t.detailDigits,
                    // Drawn short ("Harbor ··7720"), read in full.
                    modifier = Modifier.clearAndSetSemantics { contentDescription = "$category, ${t.detail}" },
                    style = MaterialTheme.typography.bodyMedium,
                    leadColor = s.onSurfaceVariant,
                    color = CcTheme.colors.inkFaint,
                )
            }
        }
        Spacer(Modifier.width(Spacing.md))
        Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(Spacing.xxs)) {
            MoneyText(t.amount, tone = if (t.refund) AmountTone.Credit else AmountTone.Default)
            if (t.note.isNotEmpty()) {
                Text(t.note, style = MaterialTheme.typography.bodySmall, color = s.onSurfaceVariant, textAlign = TextAlign.End)
            }
        }
    }
}

// ----- Sheets ---------------------------------------------------------------------------------------------------------

@Composable
internal fun PeriodSheet(state: SpendUiState, onPick: (SpendPeriod) -> Unit) {
    PickerSheetContent(title = "Show spends from") {
        items(state.periodChoices, key = { it.period.name }, contentType = { "choice" }) { c ->
            ChoiceRow(c.label, selected = state.filters.period == c.period, onClick = { onPick(c.period) }, supporting = c.window)
        }
    }
}

@Composable
internal fun CardSheet(state: SpendUiState, onPick: (InstrumentId?) -> Unit) {
    PickerSheetContent(title = "Which card or account?", supporting = "UPI paid with a credit card counts under that\u00A0card.") {
        item(key = "all", contentType = "choice") {
            ChoiceRow("All cards and accounts", selected = state.filters.instrumentId == null, onClick = { onPick(null) })
        }
        items(state.cardChoices, key = { it.id.value }, contentType = { "choice" }) { c ->
            ChoiceRow(c.name, selected = state.filters.instrumentId == c.id, onClick = { onPick(c.id) }, supporting = c.accountKind?.let { accountKindLabel(it) })
        }
    }
}

@Composable
internal fun RailSheet(state: SpendUiState, onPick: (Rail?) -> Unit) {
    PickerSheetContent(title = "How you paid") {
        item(key = "all", contentType = "choice") {
            ChoiceRow("Any payment", selected = state.filters.rail == null, onClick = { onPick(null) }, supporting = "Card, UPI and everything else")
        }
        items(state.railChoices, key = { it.name }, contentType = { "choice" }) { r ->
            ChoiceRow(Format.rail(r), selected = state.filters.rail == r, onClick = { onPick(r) }, supporting = railHint(r))
        }
    }
}

/** The category filter, reached from its chip: what the picked period, card and way of paying were spent on. */
@Composable
internal fun CategoryFilterSheet(state: SpendUiState, onPick: (String?) -> Unit) {
    PickerSheetContent(title = "What you spent on") {
        item(key = "all", contentType = "choice") {
            ChoiceRow("Any category", selected = state.filters.category == null, onClick = { onPick(null) })
        }
        items(state.categoryFilters, key = { "category-" + it.key }, contentType = { "choice" }) { c ->
            ChoiceRow(c.label, selected = state.filters.category == c.key, onClick = { onPick(c.key) }, supporting = c.amount)
        }
    }
}

private fun railHint(r: Rail): String = when (r) {
    Rail.CARD -> "Swipe, tap or online"
    Rail.UPI -> "Any UPI app, including UPI on a credit card"
    Rail.BANK_TRANSFER -> "NEFT, IMPS or RTGS"
    Rail.ATM -> "Cash withdrawals"
    Rail.OTHER -> "Anything else"
}

/**
 * The category correction (P1). What stands above the list recalls the transaction (monogram, amount, card or time, rail); with large text it scrolls with the list. The
 * current category is selected. A pick moves the selection first, holds it for [PICK_HOLD_MS] so the change reads,
 * then hands it on and the sheet closes; the row's label then cross-fades and a snackbar (with a confirm haptic)
 * says it stuck. Picking the current category just closes. For a payment in another currency "Amount in rupees" comes first
 * ([onRupees]); one with no merchant to correct has only that. One the user said was a spend (P98) has the way back under its
 * tile ([onMove]).
 */
@Composable
internal fun CategorySheet(txn: SpendTxn, choices: List<CategoryChoice>, onRupees: (Paise?) -> Unit = {}, onMove: (OwnMove) -> Unit = {}, onPick: (String?) -> Unit) {
    // Saved, so a rotation during the hold still hands the pick on.
    var picked by rememberSaveable(txn.id) { mutableStateOf(txn.categoryId) }
    var done by rememberSaveable(txn.id) { mutableStateOf(false) }
    val handOn by rememberUpdatedState(onPick)
    LaunchedEffect(done) {
        if (done) {
            if (picked != txn.categoryId) delay(PICK_HOLD_MS)
            handOn(picked)
        }
    }
    val choose: (String?) -> Unit = { id ->
        if (!done) {
            picked = id
            done = true
        }
    }
    val about = "Pick a category for all your ${txn.title} spends, past and\u00A0future."
    PickerSheetContent(
        title = txn.title,
        supporting = about.takeIf { txn.rupees == null && txn.canRecategorise },
        // Not the header, which never scrolls: with large text the rupee field and its button would leave the screen.
        about = {
            Column(verticalArrangement = Arrangement.spacedBy(Spacing.lg)) {
                CategorySheetHeader(txn)
                txn.move?.let { OwnMoveNote(it, onMove) }
                txn.rupees?.let { RupeeAmountEntry(txn.id, it, onRupees) }
            }
        },
    ) {
        if (!txn.canRecategorise) return@PickerSheetContent
        if (txn.rupees != null) {
            item(key = "about-category", contentType = "note") {
                Text(
                    about, Modifier.padding(horizontal = Spacing.sm).padding(top = Spacing.sm, bottom = Spacing.xs),
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        // Categories the user's spends already carry first, then the rest A to Z; labels only when both groups exist.
        val (used, rest) = choices.partition { it.used }
        val grouped = used.isNotEmpty() && rest.isNotEmpty()
        if (grouped) pickerGroupLabel("used", "Your categories")
        items(used, key = { it.id }, contentType = { "choice" }) { c ->
            ChoiceRow(c.label, selected = picked == c.id, onClick = { choose(c.id) })
        }
        if (grouped) pickerGroupLabel("rest", "More categories")
        items(rest, key = { it.id }, contentType = { "choice" }) { c ->
            ChoiceRow(c.label, selected = picked == c.id, onClick = { choose(c.id) })
        }
        item(key = "none", contentType = "choice") {
            ChoiceRow(Format.NO_CATEGORY, selected = picked == null, onClick = { choose(null) }, supporting = "If nothing here fits")
        }
    }
}

/** Why a payment that looks like money moved to the user's own counts as it does, and the other answer. */
@Composable
private fun OwnMoveNote(move: OwnMove, onMove: (OwnMove) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(Spacing.xxs)) {
        Text(move.why, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        // The button's own inner padding is pulled back so its label lines up with the text.
        TextAction(move.action, { onMove(move) }, Modifier.offset(x = -Spacing.md))
    }
}

/**
 * "Amount in rupees" (ui-design.md "Other currencies"): the rupee value of a payment in another currency, typed by the
 * user, who has the bill. What the phone's estimate was worked out from stands above it. A value typed before starts in the
 * field, marked "Set by you for USD 25.00", and can be removed.
 */
@Composable
private fun RupeeAmountEntry(id: String, entry: RupeeEntry, onRupees: (Paise?) -> Unit) {
    var typed by rememberSaveable(id) { mutableStateOf(entry.value) }
    val amount = RupeeInput.paise(typed)
    val changed = amount != null && typed != entry.value
    val save = { if (changed) onRupees(amount) }
    val counts = if (entry.basis == null) "It then counts in your\u00A0totals." else "It then counts instead of our\u00A0estimate."
    Column(verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
        if (entry.basis != null && entry.value.isEmpty()) {
            Text(entry.basis, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        OutlinedTextField(
            value = typed,
            onValueChange = { typed = RupeeInput.clean(it) },
            singleLine = true,
            label = { Text("Amount in rupees") },
            prefix = { Text("₹") },
            supportingText = {
                Text(if (entry.value.isNotEmpty() && !changed) "Set by you for ${entry.foreign}" else "Type it from your card bill. $counts")
            },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { save() }),
            shape = MaterialTheme.shapes.medium,
            textStyle = CcTheme.numbers.row,
            modifier = Modifier.fillMaxWidth().testTag(RUPEES_TAG),
        )
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Spacing.sm), verticalAlignment = Alignment.CenterVertically) {
            PrimaryButton("Save", save, Modifier.weight(1f), enabled = changed)
            if (entry.value.isNotEmpty()) TextAction("Remove", { onRupees(null) }, tone = Tone.Neutral)
        }
    }
}

/** Test tag of the "Amount in rupees" field. */
internal const val RUPEES_TAG = "rupee-amount"

/** The transaction being corrected, on a surface-2 tile: monogram, amount, and where and how it was paid. */
@Composable
private fun CategorySheetHeader(txn: SpendTxn) =
    SheetSubject(txn.amount, txn.caption, credit = txn.refund) { Monogram(txn.title, seriesIndex = txn.categorySeries) }

// ----- Loading --------------------------------------------------------------------------------------------------------

/** Skeleton shaped like the populated screen: the hero, filter chips, the breakdown switch, then rows. */
@Composable
private fun SpendSkeleton(modifier: Modifier = Modifier) {
    val pill = ControlShape
    Column(
        modifier.fillMaxWidth().clearAndSetSemantics { contentDescription = "Loading your spends" },
        verticalArrangement = Arrangement.spacedBy(Spacing.lg),
    ) {
        Column(Modifier.gutter().padding(top = Spacing.xs), verticalArrangement = Arrangement.spacedBy(Spacing.md)) {
            SkeletonLine(0.34f, height = 14.dp)
            SkeletonLine(0.56f, height = 44.dp)
            SkeletonLine(0.4f, height = 12.dp)
        }
        Row(Modifier.gutter().padding(vertical = (Sizes.touch - Sizes.chip) / 2), horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            listOf(116, 104).forEach { w -> Box(Modifier.width(w.dp).height(Sizes.chip).skeleton(pill)) }
        }
        SkeletonLine(0.3f, Modifier.gutter().padding(top = Spacing.lg), height = 12.dp)
        Box(Modifier.gutter().fillMaxWidth().height(Sizes.touch).skeleton(pill))
        repeat(3) { i ->
            Row(Modifier.gutter().padding(vertical = Spacing.xs), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(Sizes.leading).skeleton(TileShape))
                Spacer(Modifier.width(Spacing.md))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                    SkeletonLine(listOf(0.55f, 0.4f, 0.48f)[i], height = 14.dp)
                    SkeletonLine(listOf(0.7f, 0.6f, 0.66f)[i], height = 12.dp)
                }
                Spacer(Modifier.width(Spacing.md))
                Box(Modifier.width(56.dp).height(14.dp).skeleton())
            }
        }
    }
}

// ----- Previews -------------------------------------------------------------------------------------------------------

@Preview(showBackground = true, heightDp = 1600, widthDp = 360)
@Composable
private fun SpendPreview() {
    PreviewSurface(darkTheme = false) {
        SpendScreen(SpendPresenter.build(FakeData.catalog, FakeData.instruments, FakeData.events, SpendFilters(), FakeData.TODAY))
    }
}

@Preview(showBackground = true, heightDp = 1200, widthDp = 360)
@Composable
private fun SpendUpiDarkPreview() {
    PreviewSurface(darkTheme = true) {
        SpendScreen(SpendPresenter.build(FakeData.catalog, FakeData.instruments, FakeData.events, SpendFilters(rail = Rail.UPI), FakeData.TODAY))
    }
}
