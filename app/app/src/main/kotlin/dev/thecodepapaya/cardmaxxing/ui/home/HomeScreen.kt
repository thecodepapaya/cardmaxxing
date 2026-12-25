package dev.thecodepapaya.cardmaxxing.ui.home

import dev.thecodepapaya.cardmaxxing.theme.TileShape
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentId
import dev.thecodepapaya.cardmaxxing.shell.LocalShellNavigator
import dev.thecodepapaya.cardmaxxing.shell.TopLevelDestination
import dev.thecodepapaya.cardmaxxing.theme.CcTheme
import dev.thecodepapaya.cardmaxxing.theme.LocalReduceMotion
import dev.thecodepapaya.cardmaxxing.theme.Motion
import dev.thecodepapaya.cardmaxxing.theme.Sizes
import dev.thecodepapaya.cardmaxxing.theme.Spacing
import dev.thecodepapaya.cardmaxxing.ui.design.AnimatedCount
import dev.thecodepapaya.cardmaxxing.ui.design.AnimatedReveal
import dev.thecodepapaya.cardmaxxing.ui.design.Banner
import dev.thecodepapaya.cardmaxxing.ui.design.CardGlyph
import dev.thecodepapaya.cardmaxxing.ui.design.CardGlyphRow
import dev.thecodepapaya.cardmaxxing.ui.design.CcCard
import dev.thecodepapaya.cardmaxxing.ui.design.DisclosureRow
import androidx.compose.ui.graphics.RectangleShape
import dev.thecodepapaya.cardmaxxing.ui.design.CcIcons
import dev.thecodepapaya.cardmaxxing.ui.design.DueLine
import dev.thecodepapaya.cardmaxxing.ui.design.EmptyState
import dev.thecodepapaya.cardmaxxing.ui.design.ErrorState
import dev.thecodepapaya.cardmaxxing.ui.design.GlyphFace
import dev.thecodepapaya.cardmaxxing.ui.design.GlyphRowInset
import dev.thecodepapaya.cardmaxxing.ui.design.Hairline
import dev.thecodepapaya.cardmaxxing.ui.design.IconTile
import dev.thecodepapaya.cardmaxxing.ui.design.IconAction
import dev.thecodepapaya.cardmaxxing.ui.design.InlineEmpty
import dev.thecodepapaya.cardmaxxing.ui.design.ListRow
import dev.thecodepapaya.cardmaxxing.ui.design.MoneyHeadline
import dev.thecodepapaya.cardmaxxing.ui.design.ProgressBar
import dev.thecodepapaya.cardmaxxing.ui.design.LevelMeter
import dev.thecodepapaya.cardmaxxing.ui.design.ScreenScaffold
import dev.thecodepapaya.cardmaxxing.ui.design.ReadingProgress
import dev.thecodepapaya.cardmaxxing.ui.design.ReadingUi
import dev.thecodepapaya.cardmaxxing.ui.design.SkeletonLine
import dev.thecodepapaya.cardmaxxing.ui.design.SkeletonRow
import dev.thecodepapaya.cardmaxxing.ui.design.TextAction
import dev.thecodepapaya.cardmaxxing.ui.design.TileRowInset
import dev.thecodepapaya.cardmaxxing.ui.design.Tone
import dev.thecodepapaya.cardmaxxing.ui.design.gap
import dev.thecodepapaya.cardmaxxing.ui.design.groupedItems
import dev.thecodepapaya.cardmaxxing.ui.design.gutter
import dev.thecodepapaya.cardmaxxing.ui.design.icon
import dev.thecodepapaya.cardmaxxing.ui.design.raisedSurface
import dev.thecodepapaya.cardmaxxing.ui.design.sectionHeader
import dev.thecodepapaya.cardmaxxing.ui.design.skeleton
import dev.thecodepapaya.cardmaxxing.ui.common.rememberSmsAccess
import dev.thecodepapaya.cardmaxxing.ui.format.Format
import dev.thecodepapaya.cardmaxxing.ui.common.LocalOnline
import dev.thecodepapaya.cardmaxxing.ui.source.LocalUiEnv
import dev.thecodepapaya.cardmaxxing.ui.source.envFactory

/**
 * Home with its data and the SMS access check. Access can be turned off (or never given), and then nothing new can
 * arrive, so Home says so and asks for it here ([rememberSmsAccess]). [onOpenReview] opens the messages behind "2
 * messages not counted"; without one the shell's own screen for them opens. [onAskCard] opens "Which card is this?"
 * for one card (the "Now listed" row); without one the Cards tab opens.
 */
@Composable
fun HomeRoute(
    onOpenCard: (InstrumentId) -> Unit,
    onOpenCards: () -> Unit,
    onOpenBenefits: () -> Unit,
    onOpenSpend: () -> Unit,
    onOpenSettings: () -> Unit,
    onAddCard: () -> Unit = onOpenCards,
    onOpenReview: (() -> Unit)? = null,
    onAskCard: (InstrumentId) -> Unit = { onOpenCards() },
) {
    val env = LocalUiEnv.current
    val nav = LocalShellNavigator.current
    val vm: HomeViewModel = viewModel(factory = envFactory(env) { HomeViewModel(it) })
    val state by vm.state.collectAsStateWithLifecycle()
    val sms = rememberSmsAccess(vm::smsAllowed)
    HomeScreen(
        state = state,
        onOpenCard = onOpenCard,
        onOpenCards = onOpenCards,
        onOpenBenefits = onOpenBenefits,
        onOpenSpend = onOpenSpend,
        onOpenSettings = onOpenSettings,
        onRetry = vm::retry,
        smsOff = sms.off,
        onTurnOnSms = sms.turnOn,
        onAddCard = onAddCard,
        onOpenReview = onOpenReview ?: { nav.openTab(TopLevelDestination.REVIEW) },
        onAskCard = onAskCard,
    )
}

/** Bills shown before "See all". */
private const val BILLS_PREVIEW = 3

/**
 * The three answers people open the app for, in order: what they have spent this month (the one hero), which card bills
 * are due and when, and what their cards give them right now (left out when every card is answered and none has benefits
 * on the list of cards: Home does not ask again and does not explain). Below them at most one thing only the user can supply, and
 * one benefit that is almost unlocked. A bill the app only expects follows the ones the bank has stated, as an estimate, and is
 * never added to them. With SMS access off and no spending ever seen there is no money to lead with, so the benefits of
 * the cards added by hand come first. Settings opens from the top bar; its dot says some bank messages could not be read. Loading, empty, error and
 * "card details not here yet" are states of the same scaffold, so the title never jumps.
 *
 * [benefitsExpanded] is only the starting state of the "Which cards" breakdown (screenshots).
 */
@Composable
fun HomeScreen(
    state: HomeUiState,
    onOpenCard: (InstrumentId) -> Unit = {},
    onOpenCards: () -> Unit = {},
    onOpenBenefits: () -> Unit = {},
    onOpenSpend: () -> Unit = {},
    onOpenSettings: () -> Unit = {},
    onRetry: () -> Unit = {},
    smsOff: Boolean = false,
    onTurnOnSms: () -> Unit = {},
    onAddCard: () -> Unit = {},
    onOpenReview: () -> Unit = {},
    modifier: Modifier = Modifier,
    listState: LazyListState = rememberLazyListState(),
    benefitsExpanded: Boolean = false,
    /** "Now listed": opens "Which card is this?" for that card. */
    onAskCard: (InstrumentId) -> Unit = { onOpenCards() },
) {
    var expanded by rememberSaveable { mutableStateOf(benefitsExpanded) }
    var allBills by rememberSaveable { mutableStateOf(false) }
    ScreenScaffold(
        title = "Home",
        subtitle = state.dateLine.ifEmpty { null },
        modifier = modifier,
        actions = { SettingsAction(state.reviewCount, onOpenSettings) },
        listState = listState,
    ) {
        when {
            state.loading -> item(key = "loading", contentType = "loading") { HomeSkeleton(Modifier.animateItem()) }
            state.error != null -> item(key = "error", contentType = "error") {
                ErrorState(
                    title = "Couldn't load this page",
                    body = state.error,
                    onRetry = onRetry,
                    modifier = Modifier.animateItem().padding(top = Spacing.xxl),
                )
            }
            !state.hasInstruments -> item(key = "empty", contentType = "empty") {
                HomeEmpty(state.readingMessages, state.reading, smsOff, onTurnOnSms, onAddCard, Modifier.animateItem().padding(top = Spacing.xxl))
            }
            smsOff && !state.hasActivity && state.hasCards -> {
                if (state.showBenefits) benefits(state, expanded, { expanded = it }, onOpenCard, onOpenCards, onOpenBenefits)
                smsOffNote(onTurnOnSms)
                if (state.dues.isNotEmpty()) bills(state, smsOff, allBills, { allBills = !allBills }, onOpenCard)
                nextSteps(state, onOpenCard, onOpenCards, onOpenSettings, onAskCard)
            }
            else -> {
                spent(state, onOpenSpend, onOpenReview)
                if (smsOff) smsOffNote(onTurnOnSms)
                if (state.hasCreditCards) bills(state, smsOff, allBills, { allBills = !allBills }, onOpenCard)
                if (state.hasCards && state.showBenefits) benefits(state, expanded, { expanded = it }, onOpenCard, onOpenCards, onOpenBenefits)
                nextSteps(state, onOpenCard, onOpenCards, onOpenSettings, onAskCard)
            }
        }
    }
}

/** Settings, with a quiet dot while bank messages the user could help with are waiting (they are listed in Settings). */
@Composable
private fun SettingsAction(unread: Int, onOpenSettings: () -> Unit) {
    val description = when {
        unread <= 0 -> "Settings"
        unread == 1 -> "Settings, 1 bank message we couldn't read"
        else -> "Settings, $unread bank messages we couldn't read"
    }
    IconAction(
        CcIcons.Settings,
        description,
        onOpenSettings,
        badge = if (unread > 0) {
            {
                // Touching the glyph's own corner, not floating in the corner of the 48dp target.
                Box(
                    Modifier.align(Alignment.TopEnd).padding(Spacing.md + Spacing.xxs).size(Spacing.sm)
                        .clip(CircleShape).background(MaterialTheme.colorScheme.primary),
                )
            }
        } else null,
    )
}

/** Nothing found yet: what will show here, and what the user can do about it. */
@Composable
private fun HomeEmpty(
    readingMessages: Boolean,
    reading: ReadingUi?,
    smsOff: Boolean,
    onTurnOnSms: () -> Unit,
    onAddCard: () -> Unit,
    modifier: Modifier = Modifier,
) {
    when {
        smsOff -> Column(modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            EmptyState(
                title = "See what you spend, owe and\u00A0get",
                body = "Allow SMS access and your bank's texts fill this\u00A0in.",
                actionLabel = "Turn on SMS access",
                onAction = onTurnOnSms,
            )
            // Pulled up into the empty state's own bottom padding, so the two actions read as a pair.
            TextAction("Add a card", onAddCard, Modifier.offset(y = -Spacing.xl), tone = Tone.Neutral)
        }
        readingMessages -> Column(modifier.fillMaxWidth()) {
            EmptyState(
                title = "Finding your cards",
                body = "We're reading your bank messages. Your cards and spends will show\u00A0here.",
            )
            ReadingProgress(reading, Modifier.padding(horizontal = Spacing.xxl))
        }
        else -> EmptyState(
            title = "No cards found yet",
            body = "Your spends and bills will show here when your bank texts\u00A0you.",
            actionLabel = "Add a card",
            onAction = onAddCard,
            modifier = modifier,
        )
    }
}

// ----- Spent this month ---------------------------------------------------------------------------------------------

private fun LazyListScope.spent(state: HomeUiState, onOpenSpend: () -> Unit, onOpenReview: () -> Unit) {
    val spent = state.spent ?: return
    item(key = "spent-hero", contentType = "hero") { SpentHero(spent, state.readingMessages, state.reading, onOpenSpend, onOpenReview, Modifier.animateItem()) }
}

private fun LazyListScope.smsOffNote(onTurnOnSms: () -> Unit) {
    item(key = "sms-off", contentType = "note") {
        Banner(
            title = "SMS access is off",
            body = "Turn it on to see your spending and bills\u00A0automatically.",
            tone = Tone.Warning,
            actionLabel = "Turn on SMS access",
            onAction = onTurnOnSms,
            modifier = Modifier.animateItem().gutter().padding(top = Spacing.sm),
        )
    }
}

/**
 * The screen's hero, straight on the canvas: this month's spend counting up, what it means, and the ways on: to the
 * detail, and to the messages it may be short of.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SpentHero(
    spent: SpentThisMonth,
    readingMessages: Boolean,
    reading: ReadingUi?,
    onOpenSpend: () -> Unit,
    onOpenReview: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier.fillMaxWidth().gutter().padding(top = Spacing.xs)) {
        Column(Modifier.fillMaxWidth().semantics(mergeDescendants = true) { heading() }) {
            MoneyHeadline(label = "Spent this month", amount = spent.amount, caption = spent.caption, note = spent.foreignNote)
        }
        if (readingMessages) ReadingProgress(reading, Modifier.padding(top = Spacing.md, bottom = Spacing.xs))
        // Pulled back by the button's own padding, so its label lines up with the figure.
        FlowRow(Modifier.offset(x = -Spacing.md)) {
            TextAction("See where it went", onOpenSpend)
            spent.note?.let { TextAction(it, onOpenReview, tone = Tone.Neutral) }
        }
    }
}

// ----- Bills --------------------------------------------------------------------------------------------------------

private fun LazyListScope.bills(state: HomeUiState, smsOff: Boolean, showAll: Boolean, onToggleAll: () -> Unit, onOpenCard: (InstrumentId) -> Unit) {
    val more = state.dues.size > BILLS_PREVIEW
    sectionHeader("bills", "Bills to pay", actionLabel = if (more) (if (showAll) "Show less" else "See all") else null, onAction = if (more) onToggleAll else null)
    // Bills the bank has not sent yet end the same card, called expected.
    val shown = (if (showAll) state.dues else state.dues.take(BILLS_PREVIEW)) + state.laterBills
    if (shown.isEmpty()) {
        item(key = "bills-empty", contentType = "inline-empty") {
            InlineEmpty(noBills(smsOff, state.readingMessages), Modifier.animateItem().gutter())
        }
    }
    // Each bill is its own item, so one that arrives or is paid slides in or out instead of popping.
    groupedItems(shown, key = { "due-${it.instrumentId.value}-${it.dueDate}" }, contentType = "due", dividerInset = GlyphRowInset) { d ->
        DueLine(
            name = d.shortName,
            day = d.day,
            month = d.month,
            whenText = d.whenText,
            amount = d.amount,
            minimumDue = d.minimumDue,
            predicted = d.predicted,
            urgency = d.urgency,
            onClick = { onOpenCard(d.instrumentId) },
            minimumPaid = d.minimumPaid,
            spokenName = d.instrumentName,
        )
    }
}

/** Why there is no bill to show. "No bills" is only true when the messages that would say so can be read, and have been. */
internal fun noBills(smsOff: Boolean, reading: Boolean): String = when {
    smsOff -> "Turn on SMS access to see your bills\u00A0here."
    reading -> "Still reading your bank messages. Any bills will show\u00A0here."
    else -> "No bills right now. They show here when your bank texts\u00A0you."
}

// ----- Benefits -----------------------------------------------------------------------------------------------------

private fun LazyListScope.benefits(
    state: HomeUiState,
    expanded: Boolean,
    onExpand: (Boolean) -> Unit,
    onOpenCard: (InstrumentId) -> Unit,
    onOpenCards: () -> Unit,
    onOpenBenefits: () -> Unit,
) {
    sectionHeader("benefits", "Ready to use", actionLabel = "See all".takeIf { state.catalogReady }, onAction = onOpenBenefits)
    val headline = state.headline
    when {
        !state.catalogReady -> item(key = "catalog-pending", contentType = "note") {
            InlineEmpty(Format.noCardList(LocalOnline.current), Modifier.animateItem().gutter())
        }
        headline == null && state.unmappedCards > 0 -> item(key = "benefits-empty", contentType = "benefit-empty") {
            WhichCardCard(state.unmappedCards, onOpenCards, Modifier.animateItem().gutter())
        }
        headline == null -> item(key = "benefits-none", contentType = "inline-empty") {
            InlineEmpty("Nothing to use right\u00A0now.", Modifier.animateItem().gutter())
        }
        else -> {
            item(key = "benefit-headline", contentType = "benefit-headline") {
                HeadlineCard(headline, expanded, onExpand, onOpenCard, Modifier.animateItem().gutter())
            }
            if (state.moreAvailable.isNotEmpty()) {
                gap("more-available")
                groupedItems(state.moreAvailable, key = { "more-${it.type}" }, contentType = "more-available", dividerInset = TileRowInset) { t ->
                    ListRow(
                        headline = t.label,
                        supporting = t.summary,
                        leading = { IconTile(t.type.icon(), tone = Tone.Accent) },
                        trailing = { AnimatedCount(t.available.toString(), style = CcTheme.numbers.row, color = MaterialTheme.colorScheme.onSurface) },
                        onClick = onOpenBenefits,
                        onClickLabel = "Open benefits",
                    )
                }
            }
        }
    }
}

/**
 * How many of the leading benefit can be used now, and across which cards. With more than one card the per-card
 * rows (each with why it applies) fold under a "Which cards" row that shows the cards' faces; it opens in place.
 * Each card row opens that card.
 */
@Composable
private fun HeadlineCard(
    total: BenefitTotalRow,
    expanded: Boolean,
    onExpand: (Boolean) -> Unit,
    onOpenCard: (InstrumentId) -> Unit,
    modifier: Modifier = Modifier,
) {
    val available = total.available > 0
    val foldable = total.byCard.size > 1
    CcCard(modifier, contentPadding = PaddingValues(0.dp), spacing = 0.dp) {
        Row(
            Modifier
                .fillMaxWidth()
                .clearAndSetSemantics { contentDescription = "${total.available} ${total.unit} ready to use. ${total.summary}" }
                .padding(Spacing.lg),
            verticalAlignment = Alignment.Top,
        ) {
            IconTile(total.type.icon(), tone = if (available) Tone.Accent else Tone.Neutral)
            Spacer(Modifier.width(Spacing.md))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Spacing.xxs)) {
                // The figure leads: the count with its level meter on the same baseline, available of the period's
                // quota (D84); then what it counts and across which cards, on the full width.
                Row {
                    AnimatedCount(
                        total.available.toString(),
                        Modifier.alignByBaseline(),
                        style = CcTheme.numbers.large,
                        color = if (available) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (Format.showsMeter(total.quota)) {
                        Spacer(Modifier.width(Spacing.sm + Spacing.xxs))
                        LevelMeter(total.available, total.quota, Modifier.alignBy { it.measuredHeight })
                    }
                }
                Spacer(Modifier.height(Spacing.xxs))
                Text(total.label, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface)
                Text(total.summary, style = MaterialTheme.typography.bodySmall, color = CcTheme.colors.inkFaint)
            }
        }
        when {
            foldable -> {
                Hairline(Modifier.padding(horizontal = Spacing.lg))
                ByCardToggle(total.faces, expanded, onExpand)
                AnimatedReveal(expanded) {
                    Column {
                        total.byCard.forEach { c ->
                            Hairline(Modifier.padding(start = GlyphRowInset, end = Spacing.lg))
                            ContributionLine(c, showCount = true, onClick = { onOpenCard(c.instrumentId) })
                        }
                    }
                }
            }
            total.byCard.size == 1 -> {
                Hairline(Modifier.padding(horizontal = Spacing.lg))
                ContributionLine(total.byCard.single(), showCount = false, onClick = { onOpenCard(total.byCard.single().instrumentId) })
            }
        }
    }
}

/**
 * The fold of the headline card: "Which cards", the contributing cards' faces, and the chevron of every disclosure.
 * The faces fade out while open (the rows below show them), in the draw phase only.
 */
@Composable
private fun ByCardToggle(faces: List<GlyphFace>, expanded: Boolean, onExpand: (Boolean) -> Unit) {
    val shown = animateFloatAsState(if (expanded) 0f else 1f, if (LocalReduceMotion.current) snap() else Motion.standard(Motion.SHORT), label = "byCardFaces")
    DisclosureRow(
        "Which cards",
        expanded,
        onToggle = { onExpand(!expanded) },
        expandLabel = "Show cards",
        collapseLabel = "Hide cards",
        contentPadding = PaddingValues(horizontal = Spacing.lg, vertical = Spacing.md),
        shape = RectangleShape,
        trailing = { CardGlyphRow(faces, Modifier.graphicsLayer { alpha = shown.value }) },
    )
}

/** One card's share of the headline: glyph, card, why it gives it, and its count over its unit (`2` / `visits`). */
@Composable
private fun ContributionLine(c: ContributionRow, showCount: Boolean, onClick: () -> Unit) {
    ListRow(
        headline = c.shortName,
        supporting = c.reason,
        caption = c.caption,
        leading = { Glyph(c.last4, c.instrumentId) },
        trailing = if (showCount) {
            {
                // Stacked, so the unit costs no width the reason needs at large text.
                Column(horizontalAlignment = Alignment.End) {
                    AnimatedCount(c.available.toString(), style = CcTheme.numbers.row, color = MaterialTheme.colorScheme.onSurface)
                    Text(
                        c.availableUnit,
                        style = MaterialTheme.typography.bodySmall,
                        color = CcTheme.colors.inkFaint,
                        maxLines = 1,
                        softWrap = false,
                    )
                }
            }
        } else null,
        onClick = onClick,
        onClickLabel = "Open card",
        showChevron = false,
    )
}

/** The app knows a card's number but not which card it is, so it cannot say what it gives: ask, with the reward stated. */
@Composable
private fun WhichCardCard(unmappedCards: Int, onOpenCards: () -> Unit, modifier: Modifier = Modifier) {
    CcCard(modifier, contentPadding = PaddingValues(start = Spacing.lg, end = Spacing.lg, top = Spacing.lg, bottom = Spacing.xs), spacing = Spacing.sm) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconTile(CcIcons.Sparkle, tone = Tone.Accent)
            Spacer(Modifier.width(Spacing.md))
            Text("See your cards' benefits", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface)
        }
        Text(
            if (unmappedCards == 1) "Tell us which card you have to see its lounge visits and other\u00A0benefits."
            else "Tell us which cards you have to see their lounge visits and other\u00A0benefits.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        // Pulled back by the button's own padding, so its label lines up with the text above.
        TextAction(if (unmappedCards == 1) "Choose your card" else "Choose your cards", onOpenCards, Modifier.offset(x = -Spacing.md))
    }
}

// ----- Next steps ---------------------------------------------------------------------------------------------------

/**
 * At most one thing to fill in (which card is this, a card the list has since gained, a bill date: the first that
 * applies) and one benefit within reach. Neither has anything to say on most days.
 */
private fun LazyListScope.nextSteps(
    state: HomeUiState,
    onOpenCard: (InstrumentId) -> Unit,
    onOpenCards: () -> Unit,
    onOpenSettings: () -> Unit,
    onAskCard: (InstrumentId) -> Unit,
) {
    state.attention.firstOrNull()?.let { a ->
        sectionHeader("attention", "Finish setting up")
        groupedItems(listOf(a), key = { "attention-${it.kind}" }, contentType = "attention", dividerInset = TileRowInset) {
            val setup = it.kind == AttentionKind.NEEDS_SETUP
            val card = it.card
            ListRow(
                headline = it.title,
                supporting = it.body,
                // "Now listed" is about one card, so it shows that card; the other two are about a kind of thing.
                leading = { if (card != null) Glyph(card.last4, card.id) else IconTile(if (setup) CcIcons.Calendar else CcIcons.Cards, tone = Tone.Accent) },
                // "Now listed" asks about one card, so it opens the question for that card, not the Cards tab.
                onClick = when {
                    setup -> onOpenSettings
                    it.kind == AttentionKind.NOW_LISTED && card != null -> ({ onAskCard(card.id) })
                    else -> onOpenCards
                },
                onClickLabel = when {
                    setup -> "Open settings"
                    it.kind == AttentionKind.NOW_LISTED -> "Choose which card this is"
                    else -> "Open cards"
                },
                // "We now list Northwind cards. Is yours one of them?" is read to the end, at any text size.
                supportingMaxLines = 6,
            )
        }
    }
    state.gatesInProgress.firstOrNull()?.let { g ->
        sectionHeader("gates", "Spend to unlock")
        item(key = "gate-${g.instrumentId.value}-${g.ruleId}", contentType = "gate") {
            GateCard(g, onClick = { onOpenCard(g.instrumentId) }, modifier = Modifier.animateItem().gutter())
        }
    }
}

/** A benefit within reach: how much more to spend and by when, what that gives, on which card, and how far along it is. */
@Composable
private fun GateCard(g: GateWatchRow, onClick: () -> Unit, modifier: Modifier = Modifier) {
    // The card is the one button, so it speaks for the row inside it: a row of its own would be a second TalkBack stop.
    val spoken = "${g.ask}. ${g.reward}. ${g.cardName}"
    CcCard(
        modifier.semantics(mergeDescendants = true) {
            role = Role.Button
            contentDescription = spoken
        },
        onClick = onClick,
        onClickLabel = "Open card",
        contentPadding = PaddingValues(0.dp),
        spacing = 0.dp,
    ) {
        ListRow(
            modifier = Modifier.clearAndSetSemantics {},
            headline = g.ask,
            supporting = g.reward,
            caption = g.cardName,
            leading = { IconTile(g.type.icon(), tone = Tone.Accent) },
        )
        ProgressBar(g.gate.fraction, Modifier.padding(start = Spacing.lg, end = Spacing.lg, bottom = Spacing.lg), segmented = true)
    }
}

/**
 * The card face, coloured by the instrument id so a card has the same colour on every screen. The digits are part
 * of the picture, so they keep their size at large font scales; TalkBack hears "ending 4 4 0 1".
 */
@Composable
private fun Glyph(last4: String, id: InstrumentId) {
    CardGlyph(last4, id)
}

// ----- Loading ------------------------------------------------------------------------------------------------------

/** Skeleton laid out like the populated screen: the hero on the canvas, the bills, then the benefit headline. */
@Composable
internal fun HomeSkeleton(modifier: Modifier = Modifier) {
    Column(modifier.fillMaxWidth().clearAndSetSemantics { contentDescription = "Loading your spends and bills" }) {
        Column(Modifier.gutter().padding(top = Spacing.xs), verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            SkeletonLine(0.3f, height = 14.dp)
            SkeletonLine(0.55f, height = 44.dp)
            SkeletonLine(0.6f, height = 12.dp)
            // Where "See where it went" sits.
            Box(Modifier.height(Sizes.touch), contentAlignment = Alignment.CenterStart) { SkeletonLine(0.4f, height = 12.dp) }
        }
        SkeletonLine(0.3f, Modifier.gutter().padding(top = Spacing.xl, bottom = Spacing.md), height = 12.dp)
        Column(Modifier.gutter().raisedSurface().padding(vertical = Spacing.xs)) {
            repeat(2) {
                if (it > 0) Hairline(Modifier.padding(start = GlyphRowInset, end = Spacing.lg))
                SkeletonRow(seed = it)
            }
        }
        SkeletonLine(0.3f, Modifier.gutter().padding(top = Spacing.xxl, bottom = Spacing.md), height = 12.dp)
        Column(Modifier.gutter().raisedSurface().padding(Spacing.lg), verticalArrangement = Arrangement.spacedBy(Spacing.md)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(Sizes.leading).skeleton(TileShape))
                Spacer(Modifier.width(Spacing.md))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                    SkeletonLine(0.8f, height = 20.dp)
                    SkeletonLine(0.45f, height = 10.dp)
                }
            }
        }
    }
}

// ----- Previews -----------------------------------------------------------------------------------------------------

@Preview(name = "Home", widthDp = 360, heightDp = 1600)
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

@Preview(name = "Home, cards not listed", widthDp = 360, heightDp = 800)
@Composable
private fun HomeUnlistedPreview() = HomePreviewStates.Frame { HomeScreen(HomePreviewStates.unlistedOnly()) }

@Preview(name = "Home, now listed", widthDp = 360, heightDp = 1400)
@Composable
private fun HomeNowListedPreview() = HomePreviewStates.Frame { HomeScreen(HomePreviewStates.nowListed()) }
