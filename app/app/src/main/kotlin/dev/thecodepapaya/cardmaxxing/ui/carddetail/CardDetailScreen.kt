package dev.thecodepapaya.cardmaxxing.ui.carddetail

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.zIndex
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.text.style.TextAlign
import dev.thecodepapaya.cardmaxxing.theme.Radii
import dev.thecodepapaya.cardmaxxing.ui.design.AnimatedReveal
import dev.thecodepapaya.cardmaxxing.ui.design.CardPlate
import dev.thecodepapaya.cardmaxxing.ui.design.CardPlateHeight
import dev.thecodepapaya.cardmaxxing.ui.design.CardPlateWidth
import dev.thecodepapaya.cardmaxxing.ui.design.CardShape
import dev.thecodepapaya.cardmaxxing.ui.design.DisclosureRow
import dev.thecodepapaya.cardmaxxing.ui.design.dealIn
import dev.thecodepapaya.cardmaxxing.ui.design.skeleton
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.thecodepapaya.cardmaxxing.shell.LocalShellNavigator
import dev.thecodepapaya.cardmaxxing.theme.CcTheme
import dev.thecodepapaya.cardmaxxing.theme.Spacing
import dev.thecodepapaya.cardmaxxing.ui.common.BalanceRow
import dev.thecodepapaya.cardmaxxing.ui.design.AnimatedMoneyText
import dev.thecodepapaya.cardmaxxing.ui.design.BalanceLine
import dev.thecodepapaya.cardmaxxing.ui.design.Banner
import dev.thecodepapaya.cardmaxxing.ui.design.CardGroup
import dev.thecodepapaya.cardmaxxing.ui.design.CcCard
import dev.thecodepapaya.cardmaxxing.ui.design.CcIcons
import dev.thecodepapaya.cardmaxxing.ui.design.CcPreviews
import dev.thecodepapaya.cardmaxxing.ui.design.DateBadge
import dev.thecodepapaya.cardmaxxing.ui.design.EmptyState
import dev.thecodepapaya.cardmaxxing.ui.design.ErrorState
import dev.thecodepapaya.cardmaxxing.ui.design.Hairline
import dev.thecodepapaya.cardmaxxing.ui.design.InlineEmpty
import dev.thecodepapaya.cardmaxxing.ui.design.KeyValueRow
import dev.thecodepapaya.cardmaxxing.ui.design.MoneyHeadline
import dev.thecodepapaya.cardmaxxing.ui.design.MoneyText
import dev.thecodepapaya.cardmaxxing.ui.design.PreviewSurface
import dev.thecodepapaya.cardmaxxing.ui.design.ProgressBar
import dev.thecodepapaya.cardmaxxing.ui.design.ScreenScaffold
import dev.thecodepapaya.cardmaxxing.ui.design.SkeletonLine
import dev.thecodepapaya.cardmaxxing.ui.design.StatTile
import dev.thecodepapaya.cardmaxxing.ui.design.StatTileRow
import dev.thecodepapaya.cardmaxxing.ui.design.StatusChip
import dev.thecodepapaya.cardmaxxing.ui.design.Tone
import dev.thecodepapaya.cardmaxxing.ui.design.TransactionRow
import dev.thecodepapaya.cardmaxxing.ui.design.colors
import dev.thecodepapaya.cardmaxxing.ui.design.gap
import dev.thecodepapaya.cardmaxxing.ui.design.groupedItems
import dev.thecodepapaya.cardmaxxing.ui.design.gutter
import dev.thecodepapaya.cardmaxxing.ui.design.sectionHeader
import dev.thecodepapaya.cardmaxxing.ui.design.tile
import dev.thecodepapaya.cardmaxxing.ui.preview.CardDetailSamples
import dev.thecodepapaya.cardmaxxing.ui.source.LocalUiEnv
import dev.thecodepapaya.cardmaxxing.ui.source.envFactory
import dev.thecodepapaya.cardmaxxing.core.model.BenefitType
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentId
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentKind

@Composable
fun CardDetailRoute(instrumentId: InstrumentId, onMapCard: () -> Unit) {
    val env = LocalUiEnv.current
    val nav = LocalShellNavigator.current
    val vm: CardDetailViewModel = viewModel(key = "card-" + instrumentId.value, factory = envFactory(env) { CardDetailViewModel(it, instrumentId) })
    val state by vm.state.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(state.message) {
        state.message?.let { snackbar.showSnackbar(it); vm.messageShown() }
    }
    CardDetailScreen(
        state,
        onLogUse = vm::logUse,
        onMapCard = onMapCard,
        onBack = nav.back,
        onRetry = vm::retry,
        snackbarHostState = snackbar,
    )
}

/**
 * One card or account in depth (ui-design.md patterns): the card glyph by the name, the cycle's spend as the hero (an
 * account's balance, for a bank account), unbilled and the predicted
 * statement beside each other, the bill and how it stands, limit or balance with provenance, benefits with their
 * explanations and progress, then recent activity. Loading, error and "gone" states keep the same frame.
 */
@Composable
fun CardDetailScreen(
    state: CardDetailUiState,
    onLogUse: (BenefitType) -> Unit = {},
    onMapCard: () -> Unit = {},
    onBack: (() -> Unit)? = null,
    onRetry: () -> Unit = {},
    snackbarHostState: SnackbarHostState? = null,
    /** Opens the payment card's "Statement details" at first (screenshots). */
    paymentDetailsOpen: Boolean = false,
) {
    val ready = !state.loading && !state.error && !state.notFound
    ScreenScaffold(
        // While nothing is known the large title is blank and the state below is drawn into its place.
        title = if (ready) state.title.ifEmpty { state.name } else " ",
        // The subtitle is drawn below as the identity row, beside the card glyph.
        subtitle = null,
        onBack = onBack,
        snackbarHostState = snackbarHostState,
    ) {
        when {
            state.loading -> item(key = "loading", contentType = "loading") { CardDetailSkeleton(Modifier.intoTitleSlot()) }
            state.error -> item(key = "error", contentType = "state") {
                ErrorState(
                    title = "Could not open this card",
                    body = "Something went wrong reading it from this phone. Your messages and history are safe.",
                    modifier = Modifier.intoTitleSlot().padding(top = Spacing.xxl),
                    onRetry = onRetry,
                )
            }
            state.notFound -> item(key = "not-found", contentType = "state") {
                EmptyState(
                    title = "This card is no longer here",
                    body = "It may have been removed or merged with another card. Nothing else has changed.",
                    modifier = Modifier.intoTitleSlot().padding(top = Spacing.xxl),
                    icon = CcIcons.Cards,
                    actionLabel = if (onBack != null) "Go back" else null,
                    onAction = onBack,
                )
            }
            else -> {
                item(key = "identity", contentType = "identity") { Identity(state, Modifier.underTitle()) }
                content(state, onLogUse, onMapCard, paymentDetailsOpen)
            }
        }
    }
}

private fun LazyListScope.content(state: CardDetailUiState, onLogUse: (BenefitType) -> Unit, onMapCard: () -> Unit, paymentDetailsOpen: Boolean) {
    notices(state, onMapCard)

    val cycle = state.cycle
    if (cycle != null) {
        item(key = "hero", contentType = "hero") { CycleHero(cycle, Modifier.animateItem().padding(top = Spacing.sm)) }
        gap("hero", Spacing.xl)
        item(key = "tiles", contentType = "tiles") {
            Column(Modifier.animateItem()) {
                CycleTiles(cycle)
                // Bottom padding plus the header's own top padding give the 24dp section rhythm.
                cycle.caveat?.let { Footnote(it, Modifier.gutter().padding(top = Spacing.md, bottom = Spacing.md)) }
            }
        }
        if (cycle.dueDate != null) {
            sectionHeader("payment", "Payment")
            item(key = "payment", contentType = "payment") {
                // Drawn above the items after it: while "Statement details" springs open, the list below slides down
                // on its own placement spring a moment behind, and passes under the growing card instead of over it.
                PaymentCard(cycle, Modifier.zIndex(1f).animateItem().gutter(), initiallyOpen = paymentDetailsOpen)
            }
        }
    } else if (state.kind == InstrumentKind.BANK_ACCOUNT && state.balances.isNotEmpty()) {
        // A bank account is opened for its balance: that is the hero, the month's spend is the detail.
        val balance = state.balances.first()
        item(key = "hero", contentType = "hero") {
            MoneyHeadline(
                label = balance.label,
                amount = balance.amount,
                caption = balance.provenance,
                estimated = balance.estimated,
                tag = if (balance.estimated) ({ StatusChip("Estimated") }) else null,
                modifier = Modifier.animateItem().gutter().padding(top = Spacing.sm),
            )
        }
        state.monthSpend?.let { spend ->
            gap("hero", Spacing.xl)
            item(key = "month", contentType = "month") {
                MonthSpendCard(spend, state.monthWindow, Modifier.animateItem().gutter())
            }
        }
    } else {
        // Statement day unknown (D23: no cycle certainty here) or a debit card: this month's spend is the hero.
        state.monthSpend?.let { spend ->
            item(key = "hero", contentType = "hero") {
                MoneyHeadline(
                    label = "Spent this month",
                    amount = spend,
                    caption = state.monthWindow,
                    modifier = Modifier.animateItem().gutter().padding(top = Spacing.sm),
                )
            }
            gap("hero", Spacing.md)
        }
    }

    val otherBalances = if (state.kind == InstrumentKind.BANK_ACCOUNT) state.balances.drop(1) else state.balances
    if (otherBalances.isNotEmpty()) {
        sectionHeader(
            "balance",
            when {
                state.isCreditCard -> "Credit limit"
                state.kind == InstrumentKind.BANK_ACCOUNT -> "Other balances"
                else -> "Balance"
            },
        )
        item(key = "balances", contentType = "balances") { Balances(otherBalances, Modifier.animateItem().gutter()) }
    }

    if (state.showsBenefits) {
        sectionHeader("benefits", "Benefits")
        if (state.benefits.isEmpty()) {
            item(key = "benefits-empty", contentType = "inline-empty") {
                InlineEmpty(
                    when {
                        state.catalogMissing -> "Benefits appear here once the card catalog has downloaded."
                        state.needsMapping -> "Choose which card this is to see its lounge visits, milestones and fee waiver."
                        else -> "The catalog lists no tracked benefits for this card."
                    },
                    Modifier.animateItem().gutter(),
                )
            }
        } else {
            state.benefits.forEachIndexed { i, row ->
                item(key = "benefit-" + row.ruleId, contentType = "benefit") {
                    BenefitRowCard(
                        row,
                        Modifier.animateItem().gutter().padding(top = if (i == 0) 0.dp else Spacing.md),
                        cardName = state.name,
                        onLogUse = { onLogUse(row.type) },
                    )
                }
            }
        }
    }

    sectionHeader("recent", "Recent activity")
    if (state.recent.isEmpty()) {
        item(key = "recent-empty", contentType = "inline-empty") {
            InlineEmpty("Spends, refunds and payments on this card appear here as their SMS arrive.", Modifier.animateItem().gutter())
        }
    } else {
        groupedItems(state.recent, key = { "txn-" + it.key }, contentType = "txn") { t ->
            TransactionRow(t.title, t.subtitle, t.amount, credit = t.credit)
        }
    }
}

/** Setup notices that sit between the title and the figures. */
private fun LazyListScope.notices(state: CardDetailUiState, onMapCard: () -> Unit) {
    if (state.catalogMissing) {
        item(key = "notice-catalog", contentType = "banner") {
            Banner(
                title = "Card catalog not downloaded yet",
                body = "Card names and benefits fill in once it arrives. Spend and dues are already tracked.",
                tone = Tone.Neutral,
                icon = CcIcons.Info,
                modifier = Modifier.animateItem().gutter().padding(bottom = Spacing.xl),
            )
        }
    } else if (state.needsMapping) {
        item(key = "notice-mapping", contentType = "banner") {
            Banner(
                title = "Which card is this?",
                body = "Pick the product so its benefits can be tracked.",
                tone = Tone.Warning,
                actionLabel = "Choose",
                onAction = onMapCard,
                modifier = Modifier.animateItem().gutter().padding(bottom = Spacing.xl),
            )
        }
    }
}

/**
 * The hero: what this cycle has cost so far, then the cycle itself as a bar that fills to today (it fills from empty
 * as the screen enters) with its first day, the days left and its last day under it. One TalkBack stop for the bar.
 */
@Composable
private fun CycleHero(cycle: CycleSection, modifier: Modifier = Modifier) {
    Column(modifier.gutter().padding(top = Spacing.sm)) {
        MoneyHeadline(label = "Spent this cycle", amount = cycle.spendThisCycle)
        Spacer(Modifier.height(Spacing.lg))
        Column(
            Modifier.fillMaxWidth().clearAndSetSemantics {
                contentDescription = "Statement cycle ${cycle.window}, ${cycle.daysLeft.lowercase()}"
                progressBarRangeInfo = ProgressBarRangeInfo(cycle.cycleFraction, 0f..1f)
            },
            verticalArrangement = Arrangement.spacedBy(Spacing.sm),
        ) {
            ProgressBar(cycle.cycleFraction, tone = Tone.Accent)
            if (cycle.cycleStartShort.isNotEmpty() && cycle.cycleEndShort.isNotEmpty()) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(cycle.cycleStartShort, style = MaterialTheme.typography.bodySmall, color = CcTheme.colors.inkFaint, maxLines = 1, softWrap = false)
                    Text(
                        cycle.daysLeft,
                        Modifier.weight(1f).padding(horizontal = Spacing.sm),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        maxLines = 1,
                        softWrap = false,
                    )
                    Text(cycle.cycleEndShort, style = MaterialTheme.typography.bodySmall, color = CcTheme.colors.inkFaint, maxLines = 1, softWrap = false)
                }
            } else {
                Text(cycle.window + " · " + cycle.daysLeft, style = MaterialTheme.typography.bodySmall, color = CcTheme.colors.inkFaint)
            }
        }
    }
}

/**
 * The bill, kept calm: the amount leads with how it stands (a chip) beside it, then when it is due. The statement's
 * figures (total, minimum, paid) wait behind "Statement details", which springs open in place.
 */
@Composable
private fun PaymentCard(cycle: CycleSection, modifier: Modifier = Modifier, initiallyOpen: Boolean = false) {
    val urgencyTone = when (cycle.urgency) {
        DueUrgency.CALM -> Tone.Neutral
        DueUrgency.SOON -> Tone.Warning
        DueUrgency.OVERDUE -> Tone.Negative
    }
    val predicted = cycle.standing == PaymentStanding.PREDICTED
    val chip: Pair<String, Tone>? = when (cycle.standing) {
        // "Predicted" is already the amount's label.
        PaymentStanding.PREDICTED -> null
        PaymentStanding.UNPAID -> "Not paid" to urgencyTone
        PaymentStanding.PART_PAID -> "Part paid" to urgencyTone
        PaymentStanding.MINIMUM_PAID -> "Minimum paid" to Tone.Neutral
        PaymentStanding.PAYMENT_SEEN -> "Payment seen" to Tone.Neutral
        // Overdue already reads in red in the due line ("Overdue by 3 days"); a chip would repeat it.
        PaymentStanding.OVERDUE -> null
    }
    val amount = if (predicted) cycle.predictedStatement else cycle.dueAmount
    val amountLabel = if (predicted) "Predicted bill" else "Left to pay"
    val dueText = (cycle.dueWhen ?: "").replaceFirstChar { it.uppercase() }
    val dueColor = if (urgencyTone == Tone.Neutral) MaterialTheme.colorScheme.onSurface else urgencyTone.colors().content
    val support = when {
        predicted -> "After the ${cycle.predictedStatementShort} statement"
        cycle.statementDate != null -> "Statement of ${cycle.statementDate}"
        else -> "From a payment reminder"
    }
    val details = !predicted && (cycle.statementTotal != null || cycle.minimumDue != null || cycle.paidSoFar != null)
    // An overdue bill opens with its figures showing: the minimum due is what to act on.
    var open by rememberSaveable { mutableStateOf(initiallyOpen || cycle.standing == PaymentStanding.OVERDUE) }
    CcCard(
        modifier,
        spacing = Spacing.lg,
        contentPadding = if (details) PaddingValues(start = Spacing.lg, end = Spacing.lg, top = Spacing.lg, bottom = Spacing.xs) else PaddingValues(Spacing.lg),
    ) {
        if (amount != null) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
                Column(Modifier.weight(1f).semantics(mergeDescendants = true) {}, verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                    Text(amountLabel, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    AnimatedMoneyText(amount, style = CcTheme.numbers.large, estimated = predicted)
                }
                chip?.let { (label, tone) -> StatusChip(label, Modifier.padding(start = Spacing.sm), tone = tone) }
            }
        }
        Row(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}, verticalAlignment = Alignment.CenterVertically) {
            if (cycle.dueDay != null && cycle.dueMonth != null) {
                DateBadge(cycle.dueDay, cycle.dueMonth, urgencyTone)
                Spacer(Modifier.width(Spacing.md))
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(dueText, style = MaterialTheme.typography.titleSmall, color = dueColor, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(support, style = MaterialTheme.typography.bodySmall, color = CcTheme.colors.inkFaint, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
        if (details) {
            Column {
                Hairline()
                DisclosureRow("Statement details", expanded = open, onToggle = { open = !open }, modifier = Modifier.testTag(PAYMENT_DETAILS_TAG))
                AnimatedReveal(open) {
                    // How the amount above was reached: the statement, its minimum, what has been paid.
                    Column(Modifier.padding(bottom = Spacing.md), verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                        cycle.statementTotal?.let { KeyValueRow("Statement total", it) }
                        cycle.minimumDue?.let { KeyValueRow("Minimum due", it) }
                        cycle.paidSoFar?.let { KeyValueRow("Paid so far", it) }
                    }
                }
            }
        }
    }
}

/** Test tag of the payment card's "Statement details" toggle (filmstrips). */
internal const val PAYMENT_DETAILS_TAG = "payment-details"

/**
 * Unbilled and the predicted statement as two stat tiles side by side; at large font sizes (where "≈ ₹12,699" no
 * longer fits half the width) they stack, so no figure is clipped.
 */
@Composable
private fun CycleTiles(cycle: CycleSection) {
    val stacked = LocalDensity.current.fontScale >= 1.2f
    val unbilled: @Composable (Modifier) -> Unit = { m -> StatTile("Unbilled", cycle.unbilled, m, supporting = "Not yet billed") }
    val next: @Composable (Modifier) -> Unit = { m ->
        StatTile("Next statement", cycle.predictedStatement, m, supporting = "Predicted · ${cycle.predictedStatementShort}", estimated = true)
    }
    if (stacked) {
        Column(Modifier.gutter(), verticalArrangement = Arrangement.spacedBy(Spacing.md)) {
            unbilled(Modifier.fillMaxWidth())
            next(Modifier.fillMaxWidth())
        }
    } else {
        StatTileRow {
            unbilled(tile())
            next(tile())
        }
    }
}

/** A bank account's spend this month, as one quiet row under the balance hero. */
@Composable
private fun MonthSpendCard(spend: String, window: String?, modifier: Modifier = Modifier) {
    CcCard(modifier) {
        Row(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}, verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).padding(end = Spacing.md), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text("Spent this month", style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface)
                window?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = CcTheme.colors.inkFaint) }
            }
            MoneyText(spend)
        }
    }
}

/**
 * The card itself, under the title: its plate in the colour the lists give this card (an account's plate carries the
 * bank glyph), dealt onto the screen as it opens, with the kind and issuer stacked beside it. The plate carries the
 * last four digits, so the text does not repeat them.
 */
@Composable
private fun Identity(state: CardDetailUiState, modifier: Modifier = Modifier) {
    val id = state.id ?: return
    Row(
        modifier.fillMaxWidth().gutter().semantics(mergeDescendants = true) {},
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CardPlate(
            state.last4,
            id,
            Modifier.dealIn(),
            icon = if (state.kind == InstrumentKind.BANK_ACCOUNT) CcIcons.Bank else null,
        )
        Spacer(Modifier.width(Spacing.lg))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            state.kindLabel?.let { Text(it, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurface) }
            state.issuer?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
    }
}

@Composable
private fun Balances(rows: List<BalanceRow>, modifier: Modifier = Modifier) {
    CardGroup(rows, modifier) { b -> BalanceLine(b.label, b.amount, b.provenance, b.estimated) }
}

/** A small caveat under the figures it qualifies. */
@Composable
private fun Footnote(text: String, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth().semantics(mergeDescendants = true) {}, verticalAlignment = Alignment.Top) {
        Icon(CcIcons.Info, contentDescription = null, Modifier.padding(top = 1.dp).size(14.dp), tint = CcTheme.colors.inkFaint)
        Spacer(Modifier.width(Spacing.sm))
        Text(text, style = MaterialTheme.typography.bodySmall, color = CcTheme.colors.inkFaint)
    }
}

/** Loading: the title, the plate, the hero, its cycle bar and the two tiles as skeletons, where the real ones will appear. */
@Composable
private fun CardDetailSkeleton(modifier: Modifier = Modifier) {
    Column(modifier.fillMaxWidth().clearAndSetSemantics { contentDescription = "Loading card" }) {
        SkeletonLine(0.72f, Modifier.gutter().padding(top = Spacing.xs), height = 28.dp)
        Row(Modifier.gutter().padding(top = Spacing.lg), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(CardPlateWidth, CardPlateHeight).skeleton(RoundedCornerShape(Radii.md)))
            Spacer(Modifier.width(Spacing.lg))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                SkeletonLine(0.7f, height = 14.dp)
                SkeletonLine(0.45f, height = 12.dp)
            }
        }
        Column(Modifier.gutter().padding(top = Spacing.xxl), verticalArrangement = Arrangement.spacedBy(Spacing.md)) {
            SkeletonLine(0.32f, height = 12.dp)
            SkeletonLine(0.5f, height = 40.dp)
            SkeletonLine(1f, Modifier.padding(top = Spacing.sm), height = 6.dp)
        }
        Row(Modifier.gutter().padding(top = Spacing.xxl), horizontalArrangement = Arrangement.spacedBy(Spacing.md)) {
            Box(Modifier.weight(1f).height(104.dp).skeleton(CardShape))
            Box(Modifier.weight(1f).height(104.dp).skeleton(CardShape))
        }
    }
}

/**
 * Draws a state into the space of the (blank) large title above it, so loading, error and "gone" states sit where the
 * content would start instead of under an empty gap.
 */
@Composable
private fun Modifier.intoTitleSlot(): Modifier {
    val density = LocalDensity.current
    val lineHeight = MaterialTheme.typography.headlineLarge.lineHeight
    val pullPx = with(density) { (lineHeight.toDp() + Spacing.xs + Spacing.lg).roundToPx() }
    return layout { measurable, constraints ->
        val p = measurable.measure(constraints)
        layout(p.width, (p.height - pullPx).coerceAtLeast(0)) { p.place(0, -pullPx) }
    }
}

/**
 * Pulls the identity row a little into the large title's bottom padding (the plate then sits 12dp under the title)
 * and gives the padding back below it.
 */
private fun Modifier.underTitle(): Modifier = layout { measurable, constraints ->
    val pull = Spacing.xs.roundToPx()
    val after = Spacing.lg.roundToPx()
    val p = measurable.measure(constraints)
    layout(p.width, (p.height - pull + after).coerceAtLeast(0)) { p.place(0, -pull) }
}

@CcPreviews
@Composable
private fun CardDetailPreview() {
    PreviewSurface { Box(Modifier.height(1400.dp)) { CardDetailScreen(CardDetailSamples.credit, onBack = {}) } }
}

@Preview(widthDp = 360, heightDp = 1200)
@Composable
private fun CardDetailGatePreview() {
    PreviewSurface { CardDetailScreen(CardDetailSamples.estimated, onBack = {}) }
}

@Preview(widthDp = 360, heightDp = 800)
@Composable
private fun CardDetailLoadingPreview() {
    PreviewSurface { CardDetailScreen(CardDetailSamples.loading, onBack = {}) }
}
