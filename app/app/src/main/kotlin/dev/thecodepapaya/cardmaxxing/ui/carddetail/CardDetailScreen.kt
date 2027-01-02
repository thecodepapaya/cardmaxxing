package dev.thecodepapaya.cardmaxxing.ui.carddetail

import dev.thecodepapaya.cardmaxxing.ui.design.SwitchRow
import dev.thecodepapaya.cardmaxxing.ui.design.GroupPosition
import dev.thecodepapaya.cardmaxxing.ui.design.GroupSlice
import dev.thecodepapaya.cardmaxxing.ui.cards.HIDDEN_NOTE
import dev.thecodepapaya.cardmaxxing.theme.Sizes
import dev.thecodepapaya.cardmaxxing.ui.common.accountKindLabel
import dev.thecodepapaya.cardmaxxing.ui.design.showUsed
import dev.thecodepapaya.cardmaxxing.ui.design.icon
import dev.thecodepapaya.cardmaxxing.ui.design.GroupLabel
import dev.thecodepapaya.cardmaxxing.ui.benefits.LoungesOfCardRow
import dev.thecodepapaya.cardmaxxing.ui.benefits.LoungeFinderSheet
import dev.thecodepapaya.cardmaxxing.core.model.EventId
import dev.thecodepapaya.cardmaxxing.ui.design.ForeignNote
import dev.thecodepapaya.cardmaxxing.ui.format.Format
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.text.style.TextAlign
import dev.thecodepapaya.cardmaxxing.theme.Radii
import dev.thecodepapaya.cardmaxxing.ui.common.OnLeave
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
import androidx.compose.foundation.layout.offset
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
import androidx.compose.runtime.rememberUpdatedState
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
import dev.thecodepapaya.cardmaxxing.ui.cards.CardAnswer
import dev.thecodepapaya.cardmaxxing.ui.cards.MappingSheet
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
import dev.thecodepapaya.cardmaxxing.ui.design.EndOrBelow
import dev.thecodepapaya.cardmaxxing.ui.design.TileRowInset
import dev.thecodepapaya.cardmaxxing.ui.design.rememberHaptics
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
import dev.thecodepapaya.cardmaxxing.ui.design.StatusChip
import dev.thecodepapaya.cardmaxxing.ui.design.TextAction
import dev.thecodepapaya.cardmaxxing.ui.design.Tone
import dev.thecodepapaya.cardmaxxing.ui.common.OwnMove
import dev.thecodepapaya.cardmaxxing.ui.design.CcBottomSheet
import dev.thecodepapaya.cardmaxxing.ui.design.ListRow
import dev.thecodepapaya.cardmaxxing.ui.design.IconTile
import dev.thecodepapaya.cardmaxxing.ui.settings.StatementDaySheet
import dev.thecodepapaya.cardmaxxing.ui.design.colors
import dev.thecodepapaya.cardmaxxing.ui.design.gap
import dev.thecodepapaya.cardmaxxing.ui.design.groupedItems
import dev.thecodepapaya.cardmaxxing.ui.design.gutter
import dev.thecodepapaya.cardmaxxing.ui.design.sectionHeader
import dev.thecodepapaya.cardmaxxing.ui.preview.CardDetailSamples
import dev.thecodepapaya.cardmaxxing.ui.source.CardDetails
import dev.thecodepapaya.cardmaxxing.ui.source.LocalUiEnv
import dev.thecodepapaya.cardmaxxing.ui.source.envFactory
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentId

/**
 * [onMoved] is told when the card this screen was opened for has become one with another, and which card it shows now
 * (from, to), so whoever holds [instrumentId] can open the card that was kept next time.
 */
@Composable
fun CardDetailRoute(instrumentId: InstrumentId, onMapCard: () -> Unit, onMoved: (InstrumentId, InstrumentId) -> Unit = { _, _ -> }) {
    val env = LocalUiEnv.current
    val nav = LocalShellNavigator.current
    val vm: CardDetailViewModel = viewModel(key = "card-" + instrumentId.value, factory = envFactory(env) { CardDetailViewModel(it, instrumentId) })
    val state by vm.state.collectAsStateWithLifecycle()
    val shown by vm.shownId.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val haptics = rememberHaptics()
    val moved by rememberUpdatedState(onMoved)
    val before = remember { mutableStateOf(instrumentId) }
    LaunchedEffect(shown) {
        if (shown != before.value) {
            moved(before.value, shown)
            before.value = shown
        }
    }
    LaunchedEffect(state.messageId, state.message) {
        state.message?.let {
            if (state.messageFailed) haptics.reject() else haptics.confirm()
            val undo = state.undo
            val undoMove = state.undoMove
            val undoHide = state.undoHide
            if (snackbar.showUsed(it, undo != null || undoMove != null || undoHide != null)) {
                undoHide?.let(vm::undoHide)
                undo?.let(vm::removeUse)
                undoMove?.let(vm::undoMove)
            }
            vm.messageShown()
        }
    }
    val askAgain by vm.askAgain.collectAsStateWithLifecycle()
    CardDetailScreen(
        state,
        onMarkUsed = vm::markUsed,
        onRemoveUse = vm::removeUse,
        onMapCard = onMapCard,
        onBack = nav.back,
        onRetry = vm::retry,
        onAnswer = vm::answer,
        onHide = vm::hide,
        onShow = vm::show,
        onCountInSpend = vm::countInSpend,
        onSetBillDay = vm::setBillDay,
        onSetPayBy = vm::setPayBy,
        onSaveDetails = vm::saveDetails,
        onCountSender = vm::countSender,
        onSayMove = vm::sayMove,
        // The card on screen now, which an answer may have merged into another.
        onSeeAll = { nav.openActivity(vm.current.value) },
        snackbarHostState = snackbar,
        askAgain = askAgain,
        onAskedAgain = vm::askedAgain,
    )
}

/**
 * One card or account in depth (ui-design.md patterns). For a credit card the bill leads (what is left to pay and
 * when), then what was spent since the last one; a debit card leads with the month's spend, an account with its balance.
 * Then the limit or balance, what the card gives (usable first), and recent activity. "Which card is this?" opens here
 * as a sheet, never on the Cards tab ([onMapCard] is only the way out for a card with nothing to ask about). A card
 * the list does not have reads the same, with one line where its benefits would be, "Is it listed now? Choose your
 * card", and "Card details" to change what the user typed. Loading, error and "gone" states keep the same frame.
 */
@Composable
fun CardDetailScreen(
    state: CardDetailUiState,
    onMarkUsed: (BenefitRow) -> Unit = {},
    onRemoveUse: (EventId) -> Unit = {},
    onMapCard: () -> Unit = {},
    onBack: (() -> Unit)? = null,
    onRetry: () -> Unit = {},
    snackbarHostState: SnackbarHostState? = null,
    /** Opens the payment card's "Bill details" at first (screenshots). */
    paymentDetailsOpen: Boolean = false,
    /** The user said which card this is. */
    onAnswer: (CardAnswer) -> Unit = {},
    onHide: () -> Unit = {},
    /** "Show again" on a hidden one. */
    onShow: () -> Unit = {},
    /** "Count in my spending", on a card or account of another country. */
    onCountInSpend: (Boolean) -> Unit = {},
    /** The user said which day of the month the bill comes; null goes back to the estimate. */
    onSetBillDay: (Int?) -> Unit = {},
    /** "Pay by" from the bill date sheet: the day of the month the bill is paid by; null clears it. */
    onSetPayBy: (Int?) -> Unit = {},
    /** "Card details" saved. */
    onSaveDetails: (CardDetails) -> Unit = {},
    /** "Count" or "Stop counting" beside a sender. */
    onCountSender: (senderKey: String, counted: Boolean) -> Unit = { _, _ -> },
    /** "This was a spend", or that it went to the user's own card, account or wallet after all. */
    onSayMove: (OwnMove) -> Unit = {},
    /** "See all" beside "Recent activity". */
    onSeeAll: () -> Unit = {},
    /** An answer that was not saved because it makes this card one with another nobody had asked about: asked now. */
    askAgain: CardAnswer? = null,
    onAskedAgain: () -> Unit = {},
) {
    var choosing by rememberSaveable { mutableStateOf(false) }
    var again by rememberSaveable(stateSaver = CardAnswer.Saver) { mutableStateOf(null) }
    val askedAgain by rememberUpdatedState(onAskedAgain)
    LaunchedEffect(askAgain) {
        if (askAgain != null) {
            again = askAgain
            choosing = true
            askedAgain()
        }
    }
    // Applied once the sheet has slid away, so the screen changes in view.
    var answered by rememberSaveable(stateSaver = CardAnswer.Saver) { mutableStateOf(null) }
    var hide by rememberSaveable { mutableStateOf(false) }
    var settingBillDay by rememberSaveable { mutableStateOf(false) }
    var findingLounge by rememberSaveable { mutableStateOf(false) }
    var editingDetails by rememberSaveable { mutableStateOf(false) }
    var movedKey by rememberSaveable { mutableStateOf<String?>(null) }
    val haptics = rememberHaptics()
    val settle by rememberUpdatedState {
        val answer = answered
        if (answer != null) onAnswer(answer) else if (hide) onHide()
        choosing = false
        answered = null
        hide = false
        again = null
    }
    // Leaving the screen with a decision made but the sheet still open or closing: keep the decision.
    OnLeave { if (answered != null || hide) settle() }
    var expanded by rememberSaveable { mutableStateOf(emptyList<String>()) }
    val pick = if (state.picker != null) ({ choosing = true }) else onMapCard
    val onToggle: (String) -> Unit = remember { { id -> expanded = if (id in expanded) expanded - id else expanded + id } }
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
            state.loading -> item(key = "loading", contentType = "loading") { CardDetailSkeleton(Modifier.animateItem().intoTitleSlot()) }
            state.error -> item(key = "error", contentType = "state") {
                ErrorState(
                    title = "We couldn't open this card",
                    body = "Try again. If it keeps happening, close the app and open it again.",
                    modifier = Modifier.animateItem().intoTitleSlot().padding(top = Spacing.xxl),
                    onRetry = onRetry,
                )
            }
            state.notFound -> item(key = "not-found", contentType = "state") {
                EmptyState(
                    title = "This card is no longer here",
                    body = "Your other cards are in Cards.",
                    modifier = Modifier.animateItem().intoTitleSlot().padding(top = Spacing.xxl),
                    actionLabel = if (onBack != null) "Go back" else null,
                    onAction = onBack,
                )
            }
            else -> {
                item(key = "identity", contentType = "identity") { Identity(state, Modifier.underTitle()) }
                content(state, onMarkUsed, onRemoveUse, { findingLounge = true }, pick, { settingBillDay = true }, { editingDetails = true }, onCountSender, { movedKey = it.key }, onSeeAll, paymentDetailsOpen, expanded, onToggle, onHide, onShow, onCountInSpend)
            }
        }
    }

    LoungeFinderSheet(findingLounge, state.lounges, onDismiss = { findingLounge = false }, card = state.id)
    MappingSheet(
        row = state.picker?.takeIf { choosing },
        onDismiss = { settle() },
        onAnswer = { answered = it },
        onHide = { hide = true },
        perks = state.perks,
        again = again,
    )
    CcBottomSheet(item = state.billDate?.takeIf { settingBillDay }, onDismiss = { settingBillDay = false }) { row ->
        val save: (Int?) -> Unit = { day ->
            onSetBillDay(day)
            haptics.confirm()
            settingBillDay = false
        }
        StatementDaySheet(row, onSave = save, onUseEstimate = { save(null) }, onPayBy = onSetPayBy)
    }
    OwnMoveSheetHost(state.recent.firstOrNull { it.key == movedKey }, onDismiss = { movedKey = null }, onSay = onSayMove)
    CcBottomSheet(item = state.details?.takeIf { editingDetails }, onDismiss = { editingDetails = false }) { form ->
        CardDetailsSheet(
            form,
            onSave = { details ->
                onSaveDetails(details)
                haptics.confirm()
                editingDetails = false
            },
        )
    }
}

/** The way to the lounges this card opens, and what to say for a visit no lounge is known for. */
private fun LazyListScope.loungeAccess(access: LoungeAccessSection, onFindLounge: () -> Unit) {
    item(key = "lounge-access", contentType = "lounge-access") {
        Column(Modifier.animateItem().gutter().padding(top = Spacing.md), verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            access.summary?.let { LoungesOfCardRow(it, onFindLounge) }
            access.notes.forEach { note ->
                val find = openTerms(note.findUrl)
                Column {
                    Text(note.text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    // The button's own inner padding is pulled back so its label lines up with the text.
                    if (find != null) TextAction("Find one", find, Modifier.offset(x = -Spacing.md))
                }
            }
        }
    }
}

private fun LazyListScope.content(
    state: CardDetailUiState,
    onMarkUsed: (BenefitRow) -> Unit,
    onRemoveUse: (EventId) -> Unit,
    onFindLounge: () -> Unit,
    onPick: () -> Unit,
    onSetBillDay: () -> Unit,
    onEditDetails: () -> Unit,
    onCountSender: (String, Boolean) -> Unit,
    onOpenMove: (TxnRow) -> Unit,
    onSeeAll: () -> Unit,
    paymentDetailsOpen: Boolean,
    expanded: List<String>,
    onToggle: (String) -> Unit,
    onHide: () -> Unit,
    onShow: () -> Unit,
    onCountInSpend: (Boolean) -> Unit,
) {
    notices(state, onPick, onSetBillDay)

    val cycle = state.cycle
    if (cycle != null) {
        val billShown = cycle.dueDate != null
        if (billShown) {
            item(key = "payment", contentType = "payment") {
                // While "Bill details" springs open, the reveal holds the scaffold's ListFold: the items below
                // follow the card's growing edge exactly instead of sliding over it.
                PaymentCard(cycle, Modifier.animateItem().gutter().padding(top = Spacing.sm), initiallyOpen = paymentDetailsOpen)
            }
            gap("payment", Spacing.lg)
        }
        item(key = "cycle", contentType = "cycle") {
            // The expected bill is one figure on this screen: in the bill card when that is what it shows, else here.
            CycleCard(cycle, showNextBill = !billShown || cycle.standing != PaymentStanding.PREDICTED, Modifier.animateItem().gutter())
        }
    } else if (state.holdsMoney && state.balances.isNotEmpty()) {
        // A bank account or a wallet is opened for its balance: that is the hero, the month's spend is the detail.
        val balance = state.balances.first()
        item(key = "hero", contentType = "hero") {
            MoneyHeadline(
                label = balance.label,
                amount = balance.amount,
                caption = balance.provenance.ifEmpty { null },
                estimated = balance.estimated,
                tag = if (balance.estimated) ({ StatusChip("Estimated") }) else null,
                modifier = Modifier.animateItem().gutter().padding(top = Spacing.sm),
            )
        }
        state.monthSpend?.let { spend ->
            gap("hero", Spacing.xl)
            item(key = "month", contentType = "month") {
                MonthSpendCard(spend, state.monthWindow, state.monthForeignNote, Modifier.animateItem().gutter())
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
                    note = state.monthForeignNote,
                    modifier = Modifier.animateItem().gutter().padding(top = Spacing.sm),
                )
            }
            gap("hero", Spacing.md)
        }
    }

    val otherBalances = if (state.holdsMoney) state.balances.drop(1) else state.balances
    if (otherBalances.isNotEmpty() || state.creditLimit != null) {
        sectionHeader(
            "balance",
            when {
                state.isCreditCard -> "Credit limit"
                state.holdsMoney -> "Other balances"
                else -> "Balance"
            },
        )
        item(key = "balances", contentType = "balances") { Balances(otherBalances, state.creditLimit, Modifier.animateItem().gutter()) }
    }

    state.countsInSpend?.let { counts ->
        item(key = "count-in-spend", contentType = "switch") {
            GroupSlice(GroupPosition.Only, Modifier.animateItem().gutter().padding(top = Spacing.xl)) {
                SwitchRow(
                    "Count in my spending",
                    counts,
                    onCountInSpend,
                    supporting = if (counts) "Added to your totals in\u00A0rupees" else "Left out of your totals",
                )
            }
        }
    }

    // Always there for a card, except while something at the top already stands in for it: the notice asking which
    // card this is (an empty section would only ask again), or the one saying to connect.
    if (state.showsBenefits && !state.needsMapping) {
        sectionHeader("benefits", "Benefits")
        if (state.benefits.isEmpty()) {
            item(key = "benefits-empty", contentType = "inline-empty") {
                Column(Modifier.animateItem().gutter()) {
                    InlineEmpty(Format.NO_CARD_BENEFITS)
                    // The list of cards grows: a card that was not on it can be looked for again, here.
                    if (state.canLookAgain) {
                        TextAction("Is it listed now? Choose your card", onPick, Modifier.padding(top = Spacing.xs).offset(x = -Spacing.md + Spacing.lg))
                    }
                }
            }
        } else {
            val (also, listed) = state.benefits.partition { it.stage == BenefitStage.ALSO }
            val lounges = listed.count { it.isLounge }
            listed.forEachIndexed { i, row ->
                item(key = "benefit-" + row.ruleId, contentType = "benefit") {
                    BenefitRowItem(
                        row,
                        expanded = row.ruleId in expanded,
                        onToggle = { onToggle(row.ruleId) },
                        modifier = Modifier.animateItem().gutter().padding(top = if (i == 0) 0.dp else Spacing.md),
                        cardName = state.name,
                        onLogUse = { onMarkUsed(row) },
                        logging = row.series in state.loggingUse,
                        onRemoveUse = onRemoveUse,
                    )
                }
                // Under the lounge visits, and above what follows them.
                if (i == lounges - 1) state.loungeAccess?.let { loungeAccess(it, onFindLounge) }
            }
            if (also.isNotEmpty()) {
                item(key = "also", contentType = "group-label") { GroupLabel("Also with this card", Modifier.animateItem()) }
                groupedItems(also, key = { "also-" + it.ruleId }, contentType = "also", dividerInset = Spacing.lg + Sizes.leading + Spacing.md) { row ->
                    DescribedBenefitRow(row, row.title, row.ruleId in expanded, { onToggle(row.ruleId) }) { IconTile(row.type.icon()) }
                }
            }
        }
        listOfNotNull(state.notEarnedOn, state.forexLine).forEachIndexed { i, line ->
            item(key = "benefits-line-$i", contentType = "note") {
                Text(
                    line,
                    Modifier.animateItem().gutter().padding(top = if (i == 0) Spacing.md else Spacing.sm),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }

    sectionHeader("recent", "Recent activity", actionLabel = if (state.moreActivity) "See all" else null, onAction = onSeeAll)
    if (state.recent.isEmpty()) {
        item(key = "recent-empty", contentType = "inline-empty") {
            InlineEmpty("Payments show up here as your bank messages you about them.", Modifier.animateItem().gutter())
        }
    } else {
        groupedItems(state.recent, key = { "txn-" + it.key }, contentType = "txn", dividerInset = TileRowInset) { t ->
            ActivityRow(t, onOpenMove)
        }
    }

    if (state.recent.any { it.move?.saidSpend == false }) {
        item(key = "recent-note", contentType = "note") { OwnMoveHint(Modifier.animateItem().gutter().padding(top = Spacing.sm)) }
    }

    state.senders?.let { senders ->
        sectionHeader("senders", "Who tells us about this card")
        groupedItems(senders.rows, key = { "sender-" + it.key }, contentType = "sender") { r ->
            ListRow(
                r.key,
                supporting = r.status,
                caption = r.messages,
                trailing = r.action?.let { action -> { TextAction(action, { onCountSender(r.key, !r.counts) }) } },
            )
        }
        item(key = "senders-note", contentType = "note") {
            Text(
                senders.note,
                Modifier.animateItem().gutter().padding(top = Spacing.sm),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }

    if (state.details != null) {
        item(key = "card-details", contentType = "action") {
            // The button's own 12dp inner padding is pulled back, so its label starts on the page's margin.
            TextAction("Card details", onEditDetails, Modifier.animateItem().gutter().padding(top = Spacing.lg).offset(x = -Spacing.md), tone = Tone.Neutral)
        }
    }
    // A card that is not listed has its own way back to the list, under Benefits.
    if (state.picker != null && !state.needsMapping && !state.unlisted) {
        item(key = "change-card", contentType = "action") {
            TextAction("Wrong card? Change it", onPick, Modifier.animateItem().gutter().padding(top = Spacing.lg).offset(x = -Spacing.md), tone = Tone.Neutral)
        }
    }
    val afterAction = state.details != null || (state.picker != null && !state.needsMapping && !state.unlisted)
    item(key = "hide", contentType = "action") {
        // The buttons' own height already parts two of them.
        Column(Modifier.animateItem().gutter().padding(top = if (afterAction) 0.dp else Spacing.lg)) {
            TextAction(if (state.hidden) "Show again" else "Hide this ${state.noun}", if (state.hidden) onShow else onHide, Modifier.offset(x = -Spacing.md), tone = Tone.Neutral)
            if (state.hidden) Text(HIDDEN_NOTE, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** What still needs the user, between the title and the figures. */
private fun LazyListScope.notices(state: CardDetailUiState, onPick: () -> Unit, onSetBillDay: () -> Unit) {
    // Shown only while the card needs an answer (ui-design.md "Card detail").
    if (state.needsMapping) {
        item(key = "notice-mapping", contentType = "banner") {
            Banner(
                title = state.issuer?.let { "Which $it card is this?" } ?: "Which card is this?",
                body = "Choose it to see its benefits.",
                tone = Tone.Accent,
                actionLabel = "Choose",
                onAction = onPick,
                modifier = Modifier.animateItem().gutter().padding(bottom = Spacing.xl),
            )
        }
    }
    state.cycleMissingHint?.let { hint ->
        item(key = "notice-cycle", contentType = "note") {
            Column(Modifier.animateItem().gutter().padding(bottom = if (state.billDate == null) Spacing.lg else Spacing.xs)) {
                Footnote(hint)
                // Lined up with the note's text: past its 14dp icon and gap, less the button's inner padding.
                if (state.billDate != null) TextAction("Set bill date", onSetBillDay, Modifier.offset(x = 14.dp + Spacing.sm - Spacing.md))
            }
        }
    }
}

/**
 * What was spent since the last bill, then the time to the next one as a bar that fills to today, with its first and
 * last day. [showNextBill] adds what the next bill is expected to come to, when that is anything. An expected amount always says so, and is
 * never added to a real one.
 */
@Composable
private fun CycleCard(cycle: CycleSection, showNextBill: Boolean, modifier: Modifier = Modifier) {
    CcCard(modifier, spacing = Spacing.md) {
        Column(Modifier.semantics(mergeDescendants = true) {}, verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
            Text("Spent since your last bill", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            AnimatedMoneyText(cycle.spendThisCycle, style = CcTheme.numbers.large)
            cycle.foreignNote?.let { ForeignNote(it) }
        }
        Column(
            Modifier.fillMaxWidth().clearAndSetSemantics {
                contentDescription = "${cycle.window}, ${cycle.daysLeft.lowercase()}"
                progressBarRangeInfo = ProgressBarRangeInfo(cycle.cycleFraction, 0f..1f)
            },
            verticalArrangement = Arrangement.spacedBy(Spacing.sm),
        ) {
            ProgressBar(cycle.cycleFraction, tone = Tone.Accent, segmented = true)
            if (cycle.cycleStartShort.isNotEmpty() && cycle.cycleEndShort.isNotEmpty()) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(cycle.cycleStartShort, style = MaterialTheme.typography.bodySmall, color = CcTheme.colors.inkFaint, maxLines = 1, softWrap = false)
                    // Wraps between the two dates at large font sizes rather than being cut.
                    Text(
                        cycle.daysLeft,
                        Modifier.weight(1f).padding(horizontal = Spacing.sm),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                    Text(cycle.cycleEndShort, style = MaterialTheme.typography.bodySmall, color = CcTheme.colors.inkFaint, maxLines = 1, softWrap = false)
                }
            } else {
                Text(cycle.window + " · " + cycle.daysLeft, style = MaterialTheme.typography.bodySmall, color = CcTheme.colors.inkFaint)
            }
        }
        if (showNextBill && cycle.predictedStatement != null) {
            Hairline()
            KeyValueRow("Expected bill on ${cycle.predictedStatementShort}", cycle.predictedStatement, estimated = true)
        }
        cycle.caveat?.let { Footnote(it) }
    }
}

/**
 * The bill, the hero of a credit card: what is left to pay leads with how it stands (a chip) beside it, then when it is
 * due. How that figure came about (total, minimum, paid) waits behind "Bill details", which springs open in place.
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
        // "Expected" is already the amount's label.
        PaymentStanding.PREDICTED -> null
        PaymentStanding.UNPAID -> "Not paid" to urgencyTone
        PaymentStanding.PART_PAID -> "Part paid" to urgencyTone
        PaymentStanding.MINIMUM_PAID -> "Minimum paid" to Tone.Neutral
        PaymentStanding.PAYMENT_SEEN -> "Payment received" to Tone.Neutral
        // The due line already says it in red ("Was due 3 days ago"); a chip would repeat it.
        PaymentStanding.OVERDUE -> null
    }
    val amount = if (predicted) cycle.predictedStatement else cycle.dueAmount
    val amountLabel = if (predicted) "Expected bill" else "Left to pay"
    val dueText = (cycle.dueWhen ?: "").replaceFirstChar { it.uppercase() }
    val dueColor = if (urgencyTone == Tone.Neutral) MaterialTheme.colorScheme.onSurface else urgencyTone.colors().content
    val support = when {
        predicted -> "Your bill comes on ${cycle.predictedStatementShort}"
        cycle.statementDate != null -> "Bill of ${cycle.statementDate}"
        else -> "From a reminder your bank sent"
    }
    val details = !predicted && (cycle.statementTotal != null || cycle.minimumDue != null || cycle.paidSoFar != null)
    // An overdue bill opens with its figures showing: the minimum due is what to act on.
    var open by rememberSaveable { mutableStateOf(initiallyOpen || cycle.standing == PaymentStanding.OVERDUE) }
    CcCard(
        modifier,
        spacing = Spacing.lg,
        contentPadding = if (details) PaddingValues(start = Spacing.lg, end = Spacing.lg, top = Spacing.lg, bottom = Spacing.xs) else PaddingValues(Spacing.lg),
    ) {
        Column(Modifier.semantics(mergeDescendants = true) {}, verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
            // The chip shares the label's line, so a lakh amount has the full width.
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(amountLabel, Modifier.weight(1f), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                chip?.let { (label, tone) -> StatusChip(label, Modifier.padding(start = Spacing.sm), tone = tone) }
            }
            if (amount != null) AnimatedMoneyText(amount, style = CcTheme.numbers.hero, estimated = predicted)
            else Text("Amount not known", style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onSurface)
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
                DisclosureRow("Bill details", expanded = open, onToggle = { open = !open }, modifier = Modifier.testTag(PAYMENT_DETAILS_TAG))
                AnimatedReveal(open) {
                    // How the amount above was reached: the bill, its minimum, what has been paid.
                    Column(Modifier.padding(bottom = Spacing.md), verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                        cycle.statementTotal?.let { KeyValueRow("Total bill", it) }
                        cycle.minimumDue?.let { KeyValueRow("Minimum due", it) }
                        cycle.paidSoFar?.let { KeyValueRow("Paid so far", it) }
                    }
                }
            }
        }
    }
}

/** Test tag of the payment card's "Bill details" toggle (filmstrips). */
internal const val PAYMENT_DETAILS_TAG = "payment-details"

/** A bank account's spend this month, as one quiet row under the balance hero. */
@Composable
private fun MonthSpendCard(spend: String, window: String?, foreignNote: String?, modifier: Modifier = Modifier) {
    CcCard(modifier) {
        // A large amount takes its own line instead of squeezing the label.
        EndOrBelow(endAlign = Alignment.End, modifier = Modifier.semantics(mergeDescendants = true) {}) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text("Spent this month", style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface)
                window?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = CcTheme.colors.inkFaint) }
                foreignNote?.let { ForeignNote(it) }
            }
            MoneyText(spend)
        }
    }
}

/**
 * The card itself, under the title: its plate in the colour the lists give this card (an account's or a wallet's plate
 * carries its glyph), dealt onto the screen as it opens, with the kind and issuer stacked beside it. The plate carries the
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
            icon = CcIcons.ofKind(state.kind),
        )
        Spacer(Modifier.width(Spacing.lg))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            state.kindLabel?.let { Text(it, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurface) }
            state.issuerLine?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            state.accountKind?.let { Text(accountKindLabel(it), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
    }
}

@Composable
private fun Balances(rows: List<BalanceRow>, typedLimit: String?, modifier: Modifier = Modifier) {
    // The limit the user typed stands beside what the bank's messages give; neither is worked out from the other.
    val lines = rows.map { BalanceLineUi(it.label, it.amount, it.provenance, it.estimated) } +
        listOfNotNull(typedLimit?.let { BalanceLineUi("Credit limit", it, "Set by you", estimated = false) })
    CardGroup(lines, modifier) { b -> BalanceLine(b.label, b.amount, b.provenance, b.estimated) }
}

private data class BalanceLineUi(val label: String, val amount: String, val provenance: String, val estimated: Boolean)

/** A small caveat under the figures it qualifies. */
@Composable
private fun Footnote(text: String, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth().semantics(mergeDescendants = true) {}, verticalAlignment = Alignment.Top) {
        Icon(CcIcons.Info, contentDescription = null, Modifier.padding(top = 1.dp).size(14.dp), tint = CcTheme.colors.inkFaint)
        Spacer(Modifier.width(Spacing.sm))
        Text(text, style = MaterialTheme.typography.bodySmall, color = CcTheme.colors.inkFaint)
    }
}

/** Loading: the title, the plate, the bill and the spending under it as skeletons, where the real ones will appear. */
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
        Column(Modifier.gutter().padding(top = Spacing.xxl), verticalArrangement = Arrangement.spacedBy(Spacing.lg)) {
            Box(Modifier.fillMaxWidth().height(176.dp).skeleton(CardShape))
            Box(Modifier.fillMaxWidth().height(128.dp).skeleton(CardShape))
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
