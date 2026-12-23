package app.cccompare.android.ui.spend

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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import app.cccompare.android.theme.CcTheme
import app.cccompare.android.theme.Spacing
import app.cccompare.android.ui.design.AmountTone
import app.cccompare.android.ui.design.Banner
import app.cccompare.android.ui.design.BreakdownRow
import app.cccompare.android.ui.design.CardGlyph
import app.cccompare.android.ui.design.CardGroup
import app.cccompare.android.ui.design.CcBottomSheet
import app.cccompare.android.ui.design.CcCard
import app.cccompare.android.ui.design.CcIcons
import app.cccompare.android.ui.design.ChipRow
import app.cccompare.android.ui.design.ChoiceRow
import app.cccompare.android.ui.design.EmptyState
import app.cccompare.android.ui.design.ErrorState
import app.cccompare.android.ui.design.GroupLabel
import app.cccompare.android.ui.design.IconTile
import app.cccompare.android.ui.design.ListRow
import app.cccompare.android.ui.design.MoneyHeadline
import app.cccompare.android.ui.design.MoneyText
import app.cccompare.android.ui.design.Monogram
import app.cccompare.android.ui.design.PickerChip
import app.cccompare.android.ui.design.PreviewSurface
import app.cccompare.android.ui.design.ScreenScaffold
import app.cccompare.android.ui.design.SheetContent
import app.cccompare.android.ui.design.SkeletonLine
import app.cccompare.android.ui.design.SkeletonRow
import app.cccompare.android.ui.design.SplitBar
import app.cccompare.android.ui.design.SplitLegendRow
import app.cccompare.android.ui.design.SplitSegment
import app.cccompare.android.ui.design.Tone
import app.cccompare.android.ui.design.gap
import app.cccompare.android.ui.design.gutter
import app.cccompare.android.ui.design.sectionHeader
import app.cccompare.android.ui.design.skeleton
import app.cccompare.android.ui.format.Format
import app.cccompare.android.ui.preview.FakeData
import app.cccompare.android.ui.source.LocalUiEnv
import app.cccompare.android.ui.source.envFactory
import app.cccompare.core.model.InstrumentId
import app.cccompare.core.model.Rail

@Composable
fun SpendRoute() {
    val env = LocalUiEnv.current
    val vm: SpendViewModel = viewModel(factory = envFactory(env) { SpendViewModel(it) })
    val state by vm.state.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(state.message) {
        state.message?.let {
            vm.messageShown()
            snackbar.showSnackbar(it)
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

/** How many breakdown rows show before "See all". */
private const val BREAKDOWN_PREVIEW = 5

/**
 * Spend by period, card, rail and category, then the transactions by day (ui-design.md). The total is the hero;
 * the three filters sit above it as picker chips; breakdown rows drill into a card or rail. Tapping a transaction
 * corrects its merchant's category for good (P1).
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
) {
    var sheet by rememberSaveable { mutableStateOf<SpendSheet?>(null) }
    var categoryTxnId by rememberSaveable { mutableStateOf<String?>(null) }
    var allCategories by rememberSaveable { mutableStateOf(false) }
    var allCards by rememberSaveable { mutableStateOf(false) }

    ScreenScaffold(title = "Spend", snackbarHostState = snackbarHostState) {
        when {
            state.loading -> item(key = "loading", contentType = "loading") { SpendSkeleton() }
            state.error -> item(key = "error", contentType = "state") {
                ErrorState(
                    title = "Spend didn't load",
                    body = "Something went wrong reading your transactions. Nothing was lost; they're still on this phone.",
                    onRetry = onRetry,
                    modifier = Modifier.animateItem(),
                )
            }
            !state.hasAnyActivity -> item(key = "first-run", contentType = "state") {
                EmptyState(
                    title = "Your spending shows up here",
                    body = "Card and UPI spends from your bank SMS appear here, split by card, payment rail and category.",
                    icon = CcIcons.Spend,
                    modifier = Modifier.animateItem().padding(top = Spacing.xxl),
                )
            }
            else -> populated(
                state,
                openSheet = { sheet = it },
                openCategory = { categoryTxnId = it.id; sheet = SpendSheet.Category },
                onInstrument = onInstrument,
                onRail = onRail,
                onClearFilters = onClearFilters,
                allCategories = allCategories,
                onToggleCategories = { allCategories = !allCategories },
                allCards = allCards,
                onToggleCards = { allCards = !allCards },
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
            val txn = state.transactions.firstOrNull { it.id == categoryTxnId }
            if (txn == null) close() else CcBottomSheet(close) {
                CategorySheet(txn, state.categoryChoices) { onSetCategory(txn, it); close() }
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
    allCategories: Boolean,
    onToggleCategories: () -> Unit,
    allCards: Boolean,
    onToggleCards: () -> Unit,
) {
    val f = state.filters
    item(key = "filters", contentType = "filters") {
        ChipRow(Modifier.animateItem()) {
            PickerChip(f.period.label, "Period", { openSheet(SpendSheet.Period) })
            PickerChip(state.cardLabel, "Card", { openSheet(SpendSheet.Card) }, active = f.instrumentId != null)
            PickerChip(state.railLabel, "Paid by", { openSheet(SpendSheet.Rail) }, active = f.rail != null)
        }
    }
    if (state.catalogMissing) {
        item(key = "catalog-missing", contentType = "banner") {
            Banner(
                title = "Categories are on their way",
                body = "Card names and spend categories fill in once the card catalog downloads. Your totals are already right.",
                tone = Tone.Neutral,
                icon = CcIcons.Info,
                modifier = Modifier.animateItem().gutter().padding(top = Spacing.sm),
            )
        }
    }
    item(key = "hero", contentType = "hero") {
        MoneyHeadline(
            label = state.heroLabel,
            amount = state.total,
            caption = state.heroCaption,
            modifier = Modifier.animateItem().gutter().padding(top = Spacing.lg, bottom = Spacing.xs),
        )
    }

    if (state.transactions.isEmpty()) {
        item(key = "period-empty", contentType = "state") {
            EmptyState(
                title = "Nothing spent here",
                body = if (state.filtered) "No spends or refunds match these filters in ${state.window}."
                else "No spends or refunds in ${state.window}. Try a longer period.",
                icon = CcIcons.Spend,
                actionLabel = if (state.filtered) "Show all cards and rails" else null,
                onAction = if (state.filtered) onClearFilters else null,
                modifier = Modifier.animateItem(),
            )
        }
        footnote()
        return
    }

    if (f.rail == null && state.byRail.isNotEmpty()) {
        sectionHeader("rail", "How you paid")
        item(key = "rail", contentType = "split") {
            CcCard(Modifier.animateItem().gutter(), contentPadding = PaddingValues(start = Spacing.lg, end = Spacing.sm, top = Spacing.lg, bottom = Spacing.sm), spacing = Spacing.sm) {
                SplitBar(
                    state.byRail.map { SplitSegment(it.key, it.label, it.shareOfTotal, it.seriesIndex) },
                    Modifier.padding(end = Spacing.sm, bottom = Spacing.xs),
                )
                state.byRail.forEach { r ->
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
    }

    if (state.byCategory.isNotEmpty()) {
        val more = state.byCategory.size > BREAKDOWN_PREVIEW
        sectionHeader(
            "category", "By category",
            actionLabel = if (more) (if (allCategories) "Show less" else "See all") else null,
            onAction = if (more) onToggleCategories else null,
        )
        item(key = "category", contentType = "breakdown") {
            val rows = if (allCategories) state.byCategory else state.byCategory.take(BREAKDOWN_PREVIEW)
            CardGroup(rows, Modifier.animateItem().gutter()) { r ->
                BreakdownRow(r.label, r.amount, r.fraction, r.seriesIndex, share = r.share)
            }
        }
    }

    if (f.instrumentId == null && state.byCard.size > 1) {
        val more = state.byCard.size > BREAKDOWN_PREVIEW
        sectionHeader(
            "card", "By card",
            actionLabel = if (more) (if (allCards) "Show less" else "See all") else null,
            onAction = if (more) onToggleCards else null,
        )
        item(key = "card", contentType = "breakdown") {
            val rows = if (allCards) state.byCard else state.byCard.take(BREAKDOWN_PREVIEW)
            CardGroup(rows, Modifier.animateItem().gutter()) { r ->
                BreakdownRow(
                    r.label, r.amount, r.fraction, r.seriesIndex, share = r.share,
                    modifier = Modifier.clickableRow("Show only ${r.label}") { onInstrument(InstrumentId(r.key)) },
                )
            }
        }
    }

    sectionHeader("transactions", "Transactions")
    state.days.forEach { day ->
        item(key = "day-label-${day.key}", contentType = "day-label") {
            GroupLabel(day.label, Modifier.animateItem(), trailing = day.total, trailingCredit = day.credit)
        }
        item(key = "day-${day.key}", contentType = "day") {
            CardGroup(day.transactions, Modifier.animateItem().gutter().padding(bottom = Spacing.sm), dividerInset = 68.dp) { t ->
                TxnRow(t, onClick = if (t.canRecategorise) ({ openCategory(t) }) else null)
            }
        }
    }
    if (state.hiddenCount > 0) {
        item(key = "more", contentType = "note") {
            Text(
                "Showing the latest ${SpendPresenter.MAX_TRANSACTIONS}. Pick a shorter period or one card to see the other ${state.hiddenCount}.",
                Modifier.animateItem().fillMaxWidth().gutter().padding(top = Spacing.sm),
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
            "Totals are spends minus refunds. Bill payments, fees and transfers to yourself are not counted as spend.",
            Modifier.animateItem().fillMaxWidth().padding(horizontal = Spacing.xxl).padding(top = Spacing.xl),
            style = MaterialTheme.typography.bodySmall,
            color = CcTheme.colors.inkFaint,
            textAlign = TextAlign.Center,
        )
    }
}

private fun Modifier.clickableRow(label: String, onClick: () -> Unit): Modifier =
    this.then(Modifier.clickable(onClickLabel = label, onClick = onClick))

/** One transaction: merchant monogram, merchant, category and card, rail and time, amount (refunds green with +). */
@Composable
private fun TxnRow(t: SpendTxn, onClick: (() -> Unit)?) {
    ListRow(
        headline = t.title,
        supporting = t.subtitle,
        caption = t.caption,
        leading = { Monogram(t.title) },
        trailing = { MoneyText(t.amount, tone = if (t.refund) AmountTone.Credit else AmountTone.Default) },
        onClick = onClick,
        onClickLabel = "Change category",
        showChevron = false,
    )
}

// ----- Sheets ---------------------------------------------------------------------------------------------------------

@Composable
internal fun PeriodSheet(state: SpendUiState, onPick: (SpendPeriod) -> Unit) {
    SheetContent(title = "Period") {
        SheetChoices {
            state.periodChoices.forEach { c ->
                ChoiceRow(c.label, selected = state.filters.period == c.period, onClick = { onPick(c.period) }, supporting = c.window)
            }
        }
    }
}

@Composable
internal fun CardSheet(state: SpendUiState, onPick: (InstrumentId?) -> Unit) {
    SheetContent(title = "Card or account", supporting = "UPI paid from a credit card counts under that card.") {
        SheetChoices {
            ChoiceRow(
                "All cards and accounts",
                selected = state.filters.instrumentId == null,
                onClick = { onPick(null) },
                leading = { IconTile(CcIcons.Cards) },
            )
            state.cardChoices.forEach { c ->
                ChoiceRow(
                    c.name,
                    selected = state.filters.instrumentId == c.id,
                    onClick = { onPick(c.id) },
                    leading = {
                        if (c.account) IconTile(CcIcons.Bank)
                        else Box(Modifier.size(40.dp), contentAlignment = androidx.compose.ui.Alignment.Center) { CardGlyph(c.last4, c.id.value) }
                    },
                )
            }
        }
    }
}

@Composable
internal fun RailSheet(state: SpendUiState, onPick: (Rail?) -> Unit) {
    SheetContent(title = "Paid by") {
        SheetChoices {
            ChoiceRow("All rails", selected = state.filters.rail == null, onClick = { onPick(null) }, supporting = "Every way you paid")
            state.railChoices.forEach { r ->
                ChoiceRow(Format.rail(r), selected = state.filters.rail == r, onClick = { onPick(r) }, supporting = railHint(r))
            }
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

/** The category correction (P1): the current category is checked; picking one applies it to the whole merchant. */
@Composable
internal fun CategorySheet(txn: SpendTxn, choices: List<CategoryChoice>, onPick: (String?) -> Unit) {
    SheetContent(
        title = txn.title,
        supporting = "Choose a category. It applies to every ${txn.title} transaction, past and future, and stays on this phone.",
    ) {
        SheetChoices {
            choices.forEach { c ->
                ChoiceRow(c.label, selected = txn.categoryId == c.id, onClick = { onPick(c.id) })
            }
            ChoiceRow("No category", selected = txn.categoryId == null, onClick = { onPick(null) }, supporting = "Counted as Uncategorised")
        }
    }
}

/** Choice rows bleed 12dp into the sheet padding so their text lines up with the title. */
@Composable
private fun SheetChoices(content: @Composable () -> Unit) {
    Column(
        Modifier.fillMaxWidth().padding(bottom = Spacing.sm).layout { measurable, constraints ->
            val bleed = Spacing.md.roundToPx()
            val wide = constraints.copy(minWidth = constraints.minWidth + 2 * bleed, maxWidth = constraints.maxWidth + 2 * bleed)
            val p = measurable.measure(wide)
            layout(constraints.maxWidth, p.height) { p.place(-bleed, 0) }
        },
    ) { content() }
}

// ----- Loading --------------------------------------------------------------------------------------------------------

/** Skeleton shaped like the populated screen: filter pills, hero, the rail split card, then a day of rows. */
@Composable
private fun SpendSkeleton() {
    Column(
        Modifier.fillMaxWidth().clearAndSetSemantics { contentDescription = "Loading spend" },
        verticalArrangement = Arrangement.spacedBy(Spacing.lg),
    ) {
        Row(Modifier.gutter().padding(vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            listOf(104, 96, 92).forEach { w -> Box(Modifier.width(w.dp).height(36.dp).skeleton(RoundedCornerShape(percent = 50))) }
        }
        Column(Modifier.gutter().padding(top = Spacing.sm), verticalArrangement = Arrangement.spacedBy(Spacing.md)) {
            SkeletonLine(0.34f, height = 14.dp)
            SkeletonLine(0.52f, height = 40.dp)
            SkeletonLine(0.62f, height = 12.dp)
        }
        SkeletonLine(0.32f, Modifier.gutter().padding(top = Spacing.md), height = 16.dp)
        CcCard(Modifier.gutter(), spacing = Spacing.md) {
            Box(Modifier.fillMaxWidth().height(10.dp).skeleton(RoundedCornerShape(percent = 50)))
            repeat(2) { i ->
                Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    Box(Modifier.size(10.dp).skeleton(RoundedCornerShape(3.dp)))
                    Spacer(Modifier.width(Spacing.md))
                    SkeletonLine(if (i == 0) 0.3f else 0.2f, Modifier.weight(1f), height = 14.dp)
                    Box(Modifier.width(64.dp).height(14.dp).skeleton())
                }
            }
        }
        SkeletonLine(0.36f, Modifier.gutter().padding(top = Spacing.md), height = 16.dp)
        CcCard(Modifier.gutter(), contentPadding = PaddingValues(vertical = Spacing.xs), spacing = 0.dp) {
            repeat(4) { SkeletonRow(seed = it) }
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
