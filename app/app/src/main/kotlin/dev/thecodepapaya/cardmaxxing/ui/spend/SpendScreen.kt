package dev.thecodepapaya.cardmaxxing.ui.spend

import dev.thecodepapaya.cardmaxxing.theme.TileShape
import dev.thecodepapaya.cardmaxxing.theme.ControlShape
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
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
import androidx.compose.runtime.rememberCoroutineScope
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
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentId
import dev.thecodepapaya.cardmaxxing.core.model.Rail
import dev.thecodepapaya.cardmaxxing.theme.CcTheme
import dev.thecodepapaya.cardmaxxing.theme.Motion
import dev.thecodepapaya.cardmaxxing.theme.Radii
import dev.thecodepapaya.cardmaxxing.theme.Sizes
import dev.thecodepapaya.cardmaxxing.theme.Spacing
import dev.thecodepapaya.cardmaxxing.ui.design.AmountTone
import dev.thecodepapaya.cardmaxxing.ui.design.AnimatedMoneyText
import dev.thecodepapaya.cardmaxxing.ui.design.Banner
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
import dev.thecodepapaya.cardmaxxing.ui.design.pickerGroupLabel
import dev.thecodepapaya.cardmaxxing.ui.design.PreviewSurface
import dev.thecodepapaya.cardmaxxing.ui.design.ScreenScaffold
import dev.thecodepapaya.cardmaxxing.ui.design.SegmentedControl
import dev.thecodepapaya.cardmaxxing.ui.design.SkeletonLine
import dev.thecodepapaya.cardmaxxing.ui.design.SplitBar
import dev.thecodepapaya.cardmaxxing.ui.design.SplitLegendRow
import dev.thecodepapaya.cardmaxxing.ui.design.SplitSegment
import dev.thecodepapaya.cardmaxxing.ui.design.Tone
import dev.thecodepapaya.cardmaxxing.ui.design.GroupPosition
import dev.thecodepapaya.cardmaxxing.ui.design.SectionTitle
import dev.thecodepapaya.cardmaxxing.ui.design.groupSlice
import dev.thecodepapaya.cardmaxxing.ui.design.reflowItem
import dev.thecodepapaya.cardmaxxing.ui.design.gutter
import dev.thecodepapaya.cardmaxxing.ui.design.rememberHaptics
import dev.thecodepapaya.cardmaxxing.ui.design.skeleton
import dev.thecodepapaya.cardmaxxing.ui.format.Format
import dev.thecodepapaya.cardmaxxing.ui.preview.FakeData
import dev.thecodepapaya.cardmaxxing.ui.source.LocalUiEnv
import dev.thecodepapaya.cardmaxxing.ui.source.envFactory
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
fun SpendRoute() {
    val env = LocalUiEnv.current
    val vm: SpendViewModel = viewModel(factory = envFactory(env) { SpendViewModel(it) })
    val state by vm.state.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val haptics = rememberHaptics()
    LaunchedEffect(state.message) {
        // Clear the message only after the snackbar is gone: clearing it first restarts this effect, which cancels
        // the snackbar before anyone can read it.
        state.message?.let {
            if (state.messageIsError) haptics.reject() else haptics.confirm()
            snackbar.showSnackbar(it)
            vm.messageShown()
        }
    }
    SpendScreen(
        state = state,
        onPeriod = vm::setPeriod,
        onInstrument = vm::setInstrument,
        onRail = vm::setRail,
        onClearFilters = vm::clearFilters,
        onRetry = vm::retry,
        onSetCategory = vm::setCategory,
        snackbarHostState = snackbar,
    )
}

/** Which choice sheet is open. Saved across configuration changes. */
private enum class SpendSheet { Period, Card, Rail, Category }

/** The two views of "Where it went". */
private enum class Breakdown(val label: String) { Category("Category"), Card("Card") }

/** How many breakdown rows show before "See all". */
private const val BREAKDOWN_PREVIEW = 5

/** How long the picked category stays visible in the sheet (the radio moving) before the sheet closes. */
private const val PICK_HOLD_MS = 220L

/**
 * Spend by period, card, rail and category, then the transactions by day (ui-design.md). One hero: the total, which
 * counts to every new value when a filter changes, with the card/UPI split drawn straight under it. Below, one
 * "Where it went" breakdown with a Category/Card switch, then an airy transaction list straight on the canvas,
 * grouped under day headers. Tapping a transaction corrects its merchant's category for good (P1).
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
                    title = "Spend didn't load",
                    body = "Nothing was lost.",
                    onRetry = onRetry,
                    modifier = reflowItem(),
                )
            }
            !state.hasAnyActivity -> item(key = "first-run", contentType = "state") {
                EmptyState(
                    title = "Your spending shows up here",
                    body = "Card and UPI spends from your bank SMS show here.",
                    modifier = reflowItem().padding(top = Spacing.xxl),
                )
            }
            else -> populated(
                state,
                openSheet = { sheet = it },
                openCategory = { categoryTxnId = it.id; sheet = SpendSheet.Category },
                onInstrument = onInstrument,
                onRail = onRail,
                onClearFilters = onClearFilters,
                breakdown = breakdown,
                onBreakdown = { breakdown = it; showAll = false },
                showAll = showAll,
                onToggleAll = { showAll = !showAll },
            )
        }
    }

    val close = { sheet = null }
    when (sheet) {
        null -> Unit
        SpendSheet.Period -> CcBottomSheet(close) { PeriodSheet(state) { onPeriod(it); close() } }
        SpendSheet.Card -> CcBottomSheet(close) { CardSheet(state) { onInstrument(it); close() } }
        SpendSheet.Rail -> CcBottomSheet(close) { RailSheet(state) { onRail(it); close() } }
        SpendSheet.Category -> {
            val txn = remember(state.transactions, categoryTxnId) { state.transactions.firstOrNull { it.id == categoryTxnId } }
            // The row can disappear (a filter change, a refresh): close the sheet as an effect, never during composition.
            LaunchedEffect(txn == null) { if (txn == null) close() }
            if (txn != null) CcBottomSheet(close) {
                CategorySheet(txn, state.categoryChoices) { picked ->
                    if (picked != txn.categoryId) onSetCategory(txn, picked)
                    close()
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
    onClearFilters: () -> Unit,
    breakdown: Int,
    onBreakdown: (Int) -> Unit,
    showAll: Boolean,
    onToggleAll: () -> Unit,
) {
    val f = state.filters
    item(key = "filters", contentType = "filters") {
        FilterRow(state, openSheet, onClearFilters, reflowItem())
    }
    if (state.catalogMissing) {
        item(key = "catalog-missing", contentType = "banner") {
            Banner(
                title = "Card details are on their way",
                body = "Card names arrive with the catalog. Totals are already right.",
                tone = Tone.Neutral,
                icon = CcIcons.Info,
                modifier = reflowItem().gutter().padding(top = Spacing.sm),
            )
        }
    }
    item(key = "hero", contentType = "hero") {
        MoneyHeadline(
            label = state.heroLabel,
            amount = state.total,
            caption = state.heroCaption,
            modifier = reflowItem().gutter().padding(top = Spacing.xl),
        )
    }
    // The split belongs to the hero: the bar and its two lines sit right under the total, on the canvas.
    if (f.rail == null && state.byRail.isNotEmpty()) {
        item(key = "rail", contentType = "split") {
            RailSplit(state.byRail, onRail, reflowItem())
        }
    }

    if (state.transactions.isEmpty()) {
        item(key = "period-empty", contentType = "state") {
            // Keep "1 – 23 Dec" on one line when the sentence wraps.
            val window = state.window.replace(' ', '\u00A0')
            EmptyState(
                title = "Nothing spent here",
                body = if (state.filtered) "No spends or refunds match these filters for $window."
                else "No spends or refunds for $window. Try a longer period.",
                actionLabel = if (state.filtered) "Show all cards and rails" else null,
                onAction = if (state.filtered) onClearFilters else null,
                modifier = reflowItem(),
            )
        }
        footnote()
        return
    }

    val views = buildList {
        if (state.byCategory.isNotEmpty()) add(Breakdown.Category)
        if (f.instrumentId == null && state.byCard.size > 1) add(Breakdown.Card)
    }
    if (views.isNotEmpty()) {
        val view = views.getOrElse(breakdown) { views.first() }
        val all = if (view == Breakdown.Card) state.byCard else state.byCategory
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
                    onSelect = onBreakdown,
                    modifier = reflowItem().gutter().padding(bottom = Spacing.md),
                    description = "Break spend down by",
                )
            }
        }
        val rows = if (showAll) all else all.take(BREAKDOWN_PREVIEW)
        // Keys carry the view, so switching cross-fades one set of rows into the other while a filter change moves
        // the same rows to their new rank.
        itemsIndexed(rows, key = { _, r -> "${view.name}-${r.key}" }, contentType = { _, _ -> "breakdown" }) { i, r ->
            val c = CcTheme.colors
            Box(reflowItem().gutter().groupSlice(GroupPosition.of(i, rows.size), c.card, c.hairline, edgeTop = c.edgeTop, edgeBottom = c.edgeBottom)) {
                BreakdownRow(
                    r.name, r.amount, r.fraction, r.seriesIndex, share = r.share, digits = r.digits,
                    modifier = if (view == Breakdown.Card) Modifier.clickable(onClickLabel = "Show only ${r.label}") { onInstrument(InstrumentId(r.key)) }
                    else Modifier,
                )
            }
        }
    }

    item(key = "header-transactions", contentType = "section-header") { SectionTitle("Transactions", reflowItem()) }
    state.days.forEach { day ->
        item(key = "day-${day.key}", contentType = "day") { DayHeader(day, reflowItem()) }
        // One lazy item per transaction, keyed by id: a filter change slides the survivors into place and fades the
        // rest out; a category correction keeps the row and swaps only its label.
        items(day.transactions, key = { "txn-" + it.id }, contentType = { "txn" }) { t ->
            TxnRow(t, onClick = if (t.canRecategorise) ({ openCategory(t) }) else null, modifier = reflowItem())
        }
    }
    if (state.hiddenCount > 0) {
        item(key = "more", contentType = "note") {
            Text(
                "Showing the latest ${SpendPresenter.MAX_TRANSACTIONS}. Pick a shorter period or one card to see the other ${state.hiddenCount}.",
                reflowItem().fillMaxWidth().gutter().padding(top = Spacing.lg),
                style = MaterialTheme.typography.bodySmall,
                color = CcTheme.colors.inkFaint,
                textAlign = TextAlign.Center,
            )
        }
    }
    footnote()
}

private fun LazyListScope.footnote() {
    item(key = "footnote", contentType = "note") {
        Text(
            "Spends minus refunds. Bill payments, fees and self-transfers don't count.",
            reflowItem().fillMaxWidth().padding(horizontal = Spacing.xxl).padding(top = Spacing.xl),
            style = MaterialTheme.typography.bodySmall,
            color = CcTheme.colors.inkFaint,
            textAlign = TextAlign.Center,
        )
    }
}

// ----- Hero split -----------------------------------------------------------------------------------------------------

/** Card vs UPI under the hero: the split bar (widths animate on change), then one tappable line per rail. */
@Composable
private fun RailSplit(rows: List<AmountRow>, onRail: (Rail?) -> Unit, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxWidth().gutter().padding(top = Spacing.xl)) {
        val segments = remember(rows) { rows.map { SplitSegment(it.key, it.label, it.shareOfTotal, it.seriesIndex) } }
        SplitBar(segments, Modifier.padding(bottom = Spacing.sm), height = 8.dp)
        rows.forEach { r ->
            SplitLegendRow(
                label = r.label,
                amount = r.amount,
                seriesIndex = r.seriesIndex,
                share = r.share,
                onClick = { onRail(Rail.valueOf(r.key)) },
                onClickLabel = "Show only ${r.label}",
            )
        }
    }
}

// ----- Filters --------------------------------------------------------------------------------------------------------

/**
 * The three filters as [PickerChip]s in a [ChipRow] (ui-design.md "Chip"): a non-default choice is solid ink with a
 * check. While a card or rail is picked, a round clear button grows in at the start of the row.
 */
@Composable
private fun FilterRow(state: SpendUiState, openSheet: (SpendSheet) -> Unit, onClearFilters: () -> Unit, modifier: Modifier = Modifier) {
    val f = state.filters
    ChipRow(modifier) {
        AnimatedVisibility(
            visible = state.filtered,
            enter = fadeIn(Motion.enter(Motion.MEDIUM)) + expandHorizontally(Motion.gentle(), expandFrom = Alignment.Start, clip = false),
            exit = fadeOut(Motion.exit(Motion.SHORT)) + shrinkHorizontally(Motion.exit(Motion.MEDIUM), shrinkTowards = Alignment.Start, clip = false),
        ) { ClearFiltersButton(onClearFilters) } // clip = false: the button's 48dp target spills past the circle.
        PickerChip(f.period.label, "Period", onClick = { openSheet(SpendSheet.Period) })
        PickerChip(state.cardLabel, "Card", onClick = { openSheet(SpendSheet.Card) }, active = f.instrumentId != null)
        PickerChip(state.railLabel, "Paid by", onClick = { openSheet(SpendSheet.Rail) }, active = f.rail != null)
    }
}

/**
 * One tap back to every card and rail: a surface-2 square as tall as a chip, in a 48dp round target that sinks when
 * pressed. It lays out as wide as the circle, so the circle sits on the gutter and the next chip is the usual 8dp away.
 */
@Composable
private fun ClearFiltersButton(onClick: () -> Unit) {
    val s = MaterialTheme.colorScheme
    Box(
        Modifier
            .layout { measurable, constraints ->
                val p = measurable.measure(constraints.copy(minWidth = 0))
                val visual = Sizes.chip.roundToPx()
                layout(visual, p.height) { p.place(-(p.width - visual) / 2, 0) }
            }
            .size(Sizes.touch)
            .clip(ControlShape)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { contentDescription = "Clear filters, show all cards and rails" },
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.size(Sizes.chip).clip(ControlShape).background(s.surfaceContainer), contentAlignment = Alignment.Center) {
            Icon(CcIcons.Close, contentDescription = null, Modifier.size(Sizes.iconSmall), tint = s.onSurface)
        }
    }
}

// ----- Transactions ---------------------------------------------------------------------------------------------------

/**
 * A day above its transactions: the day in the card-title style on the left, the day's net on the right (counting to
 * its new value when a filter changes). A heading, so TalkBack users can jump from day to day.
 */
@Composable
private fun DayHeader(day: SpendDay, modifier: Modifier = Modifier) {
    Row(
        modifier.fillMaxWidth().gutter().padding(top = Spacing.xl, bottom = Spacing.xs).heightIn(min = Sizes.touch - Spacing.sm)
            .semantics(mergeDescendants = true) { heading() },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            day.label,
            Modifier.weight(1f).padding(end = Spacing.md),
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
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
 * One transaction, straight on the canvas (no card, no hairline): merchant monogram; merchant over "category · card"
 * (or "category · time" with one card picked); amount over its rail. The category label cross-fades when corrected.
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
            .then(if (onClick != null) Modifier.clickable(onClickLabel = "Change category", onClick = onClick) else Modifier)
            .semantics(mergeDescendants = true) {}
            .heightIn(min = Sizes.rowTwoLine)
            .padding(horizontal = Spacing.sm, vertical = Spacing.md),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Monogram(t.title)
        Spacer(Modifier.width(Spacing.md))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Spacing.xxs)) {
            Text(t.title, style = MaterialTheme.typography.bodyLarge, color = s.onSurface, maxLines = 2, overflow = TextOverflow.Ellipsis)
            // The whole line cross-fades when the category changes; the card half is identical, so only the
            // category visibly swaps. One line while it fits; else the card moves whole to a second line, and its last
            // four never ellipsize.
            ContentSwap(t.categoryLabel, label = "category") { category ->
                LeadNameDigits(
                    category, t.detailName, t.detailDigits,
                    style = MaterialTheme.typography.bodyMedium,
                    leadColor = s.onSurfaceVariant,
                    color = CcTheme.colors.inkFaint,
                )
            }
        }
        Spacer(Modifier.width(Spacing.md))
        Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(Spacing.xxs)) {
            MoneyText(t.amount, tone = if (t.refund) AmountTone.Credit else AmountTone.Default)
            if (t.rail.isNotEmpty()) {
                Text(t.rail, style = MaterialTheme.typography.bodySmall, color = CcTheme.colors.inkFaint, maxLines = 1, softWrap = false)
            }
        }
    }
}

// ----- Sheets ---------------------------------------------------------------------------------------------------------

@Composable
internal fun PeriodSheet(state: SpendUiState, onPick: (SpendPeriod) -> Unit) {
    PickerSheetContent(title = "Period") {
        items(state.periodChoices, key = { it.period.name }, contentType = { "choice" }) { c ->
            ChoiceRow(c.label, selected = state.filters.period == c.period, onClick = { onPick(c.period) }, supporting = c.window)
        }
    }
}

@Composable
internal fun CardSheet(state: SpendUiState, onPick: (InstrumentId?) -> Unit) {
    PickerSheetContent(title = "Card or account", supporting = "UPI paid from a credit card counts under that card.") {
        item(key = "all", contentType = "choice") {
            ChoiceRow("All cards and accounts", selected = state.filters.instrumentId == null, onClick = { onPick(null) })
        }
        items(state.cardChoices, key = { it.id.value }, contentType = { "choice" }) { c ->
            ChoiceRow(c.name, selected = state.filters.instrumentId == c.id, onClick = { onPick(c.id) })
        }
    }
}

@Composable
internal fun RailSheet(state: SpendUiState, onPick: (Rail?) -> Unit) {
    PickerSheetContent(title = "Paid by") {
        item(key = "all", contentType = "choice") {
            ChoiceRow("All rails", selected = state.filters.rail == null, onClick = { onPick(null) }, supporting = "Every way you paid")
        }
        items(state.railChoices, key = { it.name }, contentType = { "choice" }) { r ->
            ChoiceRow(Format.rail(r), selected = state.filters.rail == r, onClick = { onPick(r) }, supporting = railHint(r))
        }
    }
}

private fun railHint(r: Rail): String = when (r) {
    Rail.CARD -> "Swipe, tap or online card payments"
    Rail.UPI -> "Any UPI app, including UPI on a credit card"
    Rail.BANK_TRANSFER -> "NEFT, IMPS and RTGS"
    Rail.ATM -> "Cash withdrawals"
    Rail.OTHER -> "Anything else"
}

/**
 * The category correction (P1). A fixed header recalls the transaction (monogram, amount, card or time, rail); the
 * current category is selected. A pick moves the selection first, holds it for [PICK_HOLD_MS] so the change reads,
 * then hands it on and the sheet closes; the row's label then cross-fades and a snackbar (with a confirm haptic)
 * says it stuck. Picking the current category just closes.
 */
@Composable
internal fun CategorySheet(txn: SpendTxn, choices: List<CategoryChoice>, onPick: (String?) -> Unit) {
    var picked by remember(txn.id) { mutableStateOf(txn.categoryId) }
    var done by remember(txn.id) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val choose: (String?) -> Unit = { id ->
        if (!done) {
            done = true
            picked = id
            scope.launch {
                if (id != txn.categoryId) delay(PICK_HOLD_MS)
                onPick(id)
            }
        }
    }
    PickerSheetContent(
        title = txn.title,
        supporting = "It applies to every ${txn.title} transaction, past and future, and stays on this phone.",
        header = { CategorySheetHeader(txn) },
    ) {
        // Categories the user's spends already carry first, then the rest A to Z; labels only when both groups exist.
        val (used, rest) = choices.partition { it.used }
        val grouped = used.isNotEmpty() && rest.isNotEmpty()
        if (grouped) pickerGroupLabel("used", "Used before")
        items(used, key = { it.id }, contentType = { "choice" }) { c ->
            ChoiceRow(c.label, selected = picked == c.id, onClick = { choose(c.id) })
        }
        if (grouped) pickerGroupLabel("rest", "Other categories")
        items(rest, key = { it.id }, contentType = { "choice" }) { c ->
            ChoiceRow(c.label, selected = picked == c.id, onClick = { choose(c.id) })
        }
        item(key = "none", contentType = "choice") {
            ChoiceRow("No category", selected = picked == null, onClick = { choose(null) }, supporting = "Counted as Uncategorised")
        }
    }
}

/** The transaction being corrected, on a surface-2 tile: monogram, amount, and where and how it was paid. */
@Composable
private fun CategorySheetHeader(txn: SpendTxn) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(Radii.md)).background(MaterialTheme.colorScheme.surfaceContainer)
            .padding(horizontal = Spacing.lg, vertical = Spacing.md),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Monogram(txn.title)
        Spacer(Modifier.width(Spacing.md))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Spacing.xxs)) {
            MoneyText(txn.amount, tone = if (txn.refund) AmountTone.Credit else AmountTone.Default)
            Text(
                txn.caption,
                style = MaterialTheme.typography.bodySmall,
                color = CcTheme.colors.inkFaint,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

// ----- Loading --------------------------------------------------------------------------------------------------------

/** Skeleton shaped like the populated screen: filter pills, hero, the split under it, the breakdown switch, then rows. */
@Composable
private fun SpendSkeleton(modifier: Modifier = Modifier) {
    val pill = ControlShape
    Column(
        modifier.fillMaxWidth().clearAndSetSemantics { contentDescription = "Loading spend" },
        verticalArrangement = Arrangement.spacedBy(Spacing.lg),
    ) {
        Row(Modifier.gutter().padding(vertical = (Sizes.touch - Sizes.chip) / 2), horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            listOf(104, 96, 92).forEach { w -> Box(Modifier.width(w.dp).height(Sizes.chip).skeleton(pill)) }
        }
        Column(Modifier.gutter().padding(top = Spacing.md), verticalArrangement = Arrangement.spacedBy(Spacing.md)) {
            SkeletonLine(0.34f, height = 14.dp)
            SkeletonLine(0.56f, height = 44.dp)
            SkeletonLine(0.62f, height = 12.dp)
        }
        Column(Modifier.gutter().padding(top = Spacing.md), verticalArrangement = Arrangement.spacedBy(Spacing.lg)) {
            Box(Modifier.fillMaxWidth().height(8.dp).skeleton(pill))
            repeat(2) { i ->
                Row(Modifier.height(Spacing.xl), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(10.dp).skeleton(RoundedCornerShape(Radii.xs)))
                    Spacer(Modifier.width(Spacing.md))
                    SkeletonLine(if (i == 0) 0.3f else 0.2f, Modifier.weight(1f), height = 14.dp)
                    Box(Modifier.width(72.dp).height(14.dp).skeleton())
                }
            }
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
