package app.cccompare.android.ui.carddetail

import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.runtime.CompositionLocalProvider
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
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import app.cccompare.android.shell.LocalShellNavigator
import app.cccompare.android.theme.CcTheme
import app.cccompare.android.theme.Spacing
import app.cccompare.android.ui.common.BalanceRow
import app.cccompare.android.ui.design.AnimatedMoneyText
import app.cccompare.android.ui.design.BalanceLine
import app.cccompare.android.ui.design.Banner
import app.cccompare.android.ui.design.CardGlyph
import app.cccompare.android.ui.design.CardGroup
import app.cccompare.android.ui.design.CcCard
import app.cccompare.android.ui.design.CcIcons
import app.cccompare.android.ui.design.CcPreviews
import app.cccompare.android.ui.design.DateBadge
import app.cccompare.android.ui.design.EmptyState
import app.cccompare.android.ui.design.ErrorState
import app.cccompare.android.ui.design.Hairline
import app.cccompare.android.ui.design.IconTile
import app.cccompare.android.ui.design.InlineEmpty
import app.cccompare.android.ui.design.KeyValueRow
import app.cccompare.android.ui.design.MoneyHeadline
import app.cccompare.android.ui.design.MoneyText
import app.cccompare.android.ui.design.PreviewSurface
import app.cccompare.android.ui.design.ProgressBar
import app.cccompare.android.ui.design.ScreenScaffold
import app.cccompare.android.ui.design.ScreenSkeleton
import app.cccompare.android.ui.design.SkeletonLine
import app.cccompare.android.ui.design.StatTile
import app.cccompare.android.ui.design.StatTileRow
import app.cccompare.android.ui.design.StatusChip
import app.cccompare.android.ui.design.ThresholdProgress
import app.cccompare.android.ui.design.Tone
import app.cccompare.android.ui.design.TransactionRow
import app.cccompare.android.ui.design.colors
import app.cccompare.android.ui.design.gap
import app.cccompare.android.ui.design.groupedItems
import app.cccompare.android.ui.design.gutter
import app.cccompare.android.ui.design.icon
import app.cccompare.android.ui.design.sectionHeader
import app.cccompare.android.ui.design.tile
import app.cccompare.android.ui.design.tone
import app.cccompare.android.ui.preview.CardDetailSamples
import app.cccompare.android.ui.source.LocalUiEnv
import app.cccompare.android.ui.source.envFactory
import app.cccompare.core.model.BenefitType
import app.cccompare.core.model.InstrumentId
import app.cccompare.core.model.InstrumentKind
import app.cccompare.android.ui.design.BenefitCard as DesignBenefitCard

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
 * One benefit of one card, as the Benefits tab shows it: gutter-padded [DesignBenefitCard] with its progress and, for
 * an available lounge benefit, a "Log a visit" action.
 */
@Composable
fun BenefitCard(row: BenefitRow, onLogUse: ((BenefitType) -> Unit)?) {
    BenefitBlock(row, onLogUse, Modifier.gutter().padding(vertical = 6.dp))
}

@Composable
private fun BenefitBlock(row: BenefitRow, onLogUse: ((BenefitType) -> Unit)?, modifier: Modifier = Modifier) {
    val gate = row.gate
    val earn = row.earn
    DesignBenefitCard(
        title = row.title,
        status = row.statusLabel,
        explanation = row.explanation,
        modifier = modifier,
        statusTone = row.status.tone(),
        icon = row.type.icon(),
        subtitle = row.period,
        headline = row.headline,
        usage = row.headlineCaption,
        progress = when {
            gate != null -> {
                { ThresholdProgress(gate.spent, gate.threshold, gate.fraction, gate.met, remaining = gate.remaining, window = gate.window) }
            }
            earn != null -> {
                {
                    Column(verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                        Text(earn, style = CcTheme.numbers.small, color = MaterialTheme.colorScheme.onSurface)
                        row.earnFraction?.let { ProgressBar(it, tone = if (it >= 1f) Tone.Warning else Tone.Accent) }
                    }
                }
            }
            else -> null
        },
        actionLabel = if (row.canLogUse && onLogUse != null) "Log a visit" else null,
        onAction = if (row.canLogUse && onLogUse != null) ({ onLogUse(row.type) }) else null,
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
                content(state, onLogUse, onMapCard)
            }
        }
    }
}

private fun LazyListScope.content(state: CardDetailUiState, onLogUse: (BenefitType) -> Unit, onMapCard: () -> Unit) {
    notices(state, onMapCard)

    val cycle = state.cycle
    if (cycle != null) {
        item(key = "hero", contentType = "hero") { CycleHero(cycle, Modifier.animateItem()) }
        gap("hero", Spacing.xl)
        item(key = "tiles", contentType = "tiles") {
            Column(Modifier.animateItem()) {
                StatTileRow {
                    StatTile("Unbilled", cycle.unbilled, tile(), supporting = "Not yet billed")
                    StatTile(
                        "Next statement",
                        cycle.predictedStatement,
                        tile(),
                        supporting = "Predicted · ${cycle.predictedStatementShort}",
                        estimated = true,
                    )
                }
                // Bottom padding plus the header's own top padding give the 24dp section rhythm.
                cycle.caveat?.let { Footnote(it, Modifier.gutter().padding(top = Spacing.md, bottom = Spacing.md)) }
            }
        }
        if (cycle.dueDate != null) {
            sectionHeader("payment", "Payment")
            item(key = "payment", contentType = "payment") { PaymentCard(cycle, Modifier.animateItem().gutter()) }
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
                    BenefitBlock(row, onLogUse, Modifier.animateItem().gutter().padding(top = if (i == 0) 0.dp else Spacing.md))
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

/** The hero: what this cycle has cost so far, with the cycle's dates and how much of it has run. */
@Composable
private fun CycleHero(cycle: CycleSection, modifier: Modifier = Modifier) {
    Column(modifier.gutter().padding(top = Spacing.sm)) {
        MoneyHeadline(label = "Spent this cycle", amount = cycle.spendThisCycle, caption = cycle.window + " · " + cycle.daysLeft)
        Spacer(Modifier.height(Spacing.md))
        ProgressBar(
            cycle.cycleFraction,
            Modifier.semantics { contentDescription = "Statement cycle, ${cycle.daysLeft.lowercase()}" },
            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f),
            height = 4.dp,
        )
    }
}

/**
 * The bill. The amount leads (left to pay, or the predicted bill with its `≈` as Home shows it), then when it is due
 * and how it stands, then the statement's figures as detail.
 */
@Composable
private fun PaymentCard(cycle: CycleSection, modifier: Modifier = Modifier) {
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
    CcCard(modifier, spacing = Spacing.lg) {
        if (amount != null) {
            Column(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}, verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                Text(amountLabel, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                AnimatedMoneyText(amount, style = CcTheme.numbers.large, estimated = predicted)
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
                // Under the text, not beside it, so the due line keeps the width at large font sizes.
                chip?.let { (label, tone) -> StatusChip(label, Modifier.padding(top = Spacing.xs), tone = tone) }
            }
        }
        val details = !predicted && (cycle.statementTotal != null || cycle.minimumDue != null || cycle.paidSoFar != null)
        if (details) {
            Hairline()
            // How the amount above was reached: the statement, its minimum, what has been paid.
            Column(verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                cycle.statementTotal?.let { KeyValueRow("Statement total", it) }
                cycle.minimumDue?.let { KeyValueRow("Minimum due", it) }
                cycle.paidSoFar?.let { KeyValueRow("Paid so far", it) }
            }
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
 * The line under the title: the card glyph in the colour the lists give this card (an account gets the bank tile),
 * then kind and issuer. The glyph carries the last four digits, so the text does not repeat them.
 */
@Composable
private fun Identity(state: CardDetailUiState, modifier: Modifier = Modifier) {
    val digits = state.last4.takeIf { it.isNotEmpty() }
    val text = remember(state.subtitle, digits) {
        if (digits == null) state.subtitle else state.subtitle.removeSuffix("•• $digits").removeSuffix(" · ").trim()
    }
    val spokenDigits = digits?.toCharArray()?.joinToString(" ")
    Row(
        modifier.fillMaxWidth().gutter().semantics(mergeDescendants = true) {},
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val glyphModifier = Modifier.clearAndSetSemantics { if (spokenDigits != null) contentDescription = "ending $spokenDigits" }
        val density = LocalDensity.current
        // The glyph is a drawing, not text: it keeps its size at large font scales, as it does in the Cards list.
        CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 1f)) {
            when {
                state.kind == InstrumentKind.BANK_ACCOUNT -> IconTile(CcIcons.Bank, glyphModifier, size = 32.dp)
                digits != null -> CardGlyph(digits, seed = state.id?.value ?: state.name, modifier = glyphModifier)
            }
        }
        if (text.isNotEmpty()) {
            Spacer(Modifier.width(Spacing.md))
            Text(text, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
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

/** Loading: the title, hero, tiles and a card of rows as skeletons, where the real ones will appear. */
@Composable
private fun CardDetailSkeleton(modifier: Modifier = Modifier) {
    Column(modifier.fillMaxWidth().clearAndSetSemantics { contentDescription = "Loading card" }) {
        Column(Modifier.gutter().padding(top = Spacing.xs, bottom = Spacing.lg), verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            SkeletonLine(0.72f, height = 28.dp)
            SkeletonLine(0.5f, height = 12.dp)
        }
        ScreenSkeleton(rows = 3, hero = true)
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
 * Pulls the identity row up into the large title's bottom padding, so it sits where a subtitle would, and gives the
 * padding back below it.
 */
private fun Modifier.underTitle(): Modifier = layout { measurable, constraints ->
    val pull = (Spacing.lg - Spacing.xs).roundToPx()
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
