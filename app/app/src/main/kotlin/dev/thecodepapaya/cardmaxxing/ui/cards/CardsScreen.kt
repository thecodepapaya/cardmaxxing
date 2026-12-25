package dev.thecodepapaya.cardmaxxing.ui.cards

import androidx.compose.ui.platform.LocalDensity
import dev.thecodepapaya.cardmaxxing.ui.format.Format
import dev.thecodepapaya.cardmaxxing.ui.common.Names
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.togetherWith
import dev.thecodepapaya.cardmaxxing.theme.LocalReduceMotion
import androidx.compose.foundation.background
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentId
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentKind
import dev.thecodepapaya.cardmaxxing.theme.CcTheme
import dev.thecodepapaya.cardmaxxing.theme.Motion
import dev.thecodepapaya.cardmaxxing.theme.Sizes
import dev.thecodepapaya.cardmaxxing.theme.Spacing
import dev.thecodepapaya.cardmaxxing.ui.common.LocalOnline
import dev.thecodepapaya.cardmaxxing.ui.common.OnLeave
import dev.thecodepapaya.cardmaxxing.ui.carddetail.DueUrgency
import dev.thecodepapaya.cardmaxxing.ui.design.CardBalanceRow
import dev.thecodepapaya.cardmaxxing.ui.design.CardFace
import dev.thecodepapaya.cardmaxxing.ui.design.CardFaceRow
import dev.thecodepapaya.cardmaxxing.ui.design.CardFaceRowInset
import dev.thecodepapaya.cardmaxxing.ui.design.CardGlyph
import dev.thecodepapaya.cardmaxxing.ui.design.ListRow
import dev.thecodepapaya.cardmaxxing.ui.design.CcCard
import dev.thecodepapaya.cardmaxxing.ui.design.DisclosureRow
import dev.thecodepapaya.cardmaxxing.ui.design.rememberHaptics
import dev.thecodepapaya.cardmaxxing.ui.design.CcIcons
import dev.thecodepapaya.cardmaxxing.ui.design.EmptyState
import dev.thecodepapaya.cardmaxxing.ui.design.ErrorState
import dev.thecodepapaya.cardmaxxing.ui.design.GroupPosition
import dev.thecodepapaya.cardmaxxing.ui.design.PreviewSurface
import dev.thecodepapaya.cardmaxxing.ui.design.ScreenScaffold
import dev.thecodepapaya.cardmaxxing.ui.design.SecondaryButton
import dev.thecodepapaya.cardmaxxing.ui.design.SkeletonLine
import dev.thecodepapaya.cardmaxxing.ui.design.TextAction
import dev.thecodepapaya.cardmaxxing.ui.design.Tone
import dev.thecodepapaya.cardmaxxing.ui.design.colors
import dev.thecodepapaya.cardmaxxing.ui.design.GroupSlice
import dev.thecodepapaya.cardmaxxing.ui.design.FollowHeight
import dev.thecodepapaya.cardmaxxing.ui.design.gutter
import dev.thecodepapaya.cardmaxxing.ui.design.sectionHeader
import dev.thecodepapaya.cardmaxxing.ui.design.skeleton
import dev.thecodepapaya.cardmaxxing.ui.source.AddCardSpec
import dev.thecodepapaya.cardmaxxing.ui.source.BankRef
import dev.thecodepapaya.cardmaxxing.ui.source.LocalUiEnv
import dev.thecodepapaya.cardmaxxing.ui.source.envFactory

/**
 * [askAbout] is a card another screen wants "Which card is this?" opened for (Home's "Now listed" row); [onAsked] says
 * it has been taken up, whether or not there was still something to ask. [onMoved] is told when an answer given here
 * made a card one with another, so a page left open on the first shows the one that was kept.
 */
@Composable
fun CardsRoute(
    onOpenCard: (InstrumentId) -> Unit,
    askAbout: String? = null,
    onAsked: () -> Unit = {},
    onMoved: (from: InstrumentId, to: InstrumentId) -> Unit = { _, _ -> },
) {
    val env = LocalUiEnv.current
    val vm: CardsViewModel = viewModel(factory = envFactory(env) { CardsViewModel(it) })
    val state by vm.state.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val haptics = rememberHaptics()
    val moves by vm.moves.collectAsStateWithLifecycle()
    val moved by rememberUpdatedState(onMoved)
    LaunchedEffect(moves) {
        if (moves.isNotEmpty()) {
            moves.forEach { (from, to) -> moved(from, to) }
            vm.movesTold(moves)
        }
    }
    LaunchedEffect(state.messageId, state.message) {
        state.message?.let {
            if (state.messageFailed) haptics.reject() else haptics.confirm()
            snackbar.showSnackbar(it)
            vm.messageShown()
        }
    }
    CardsScreen(
        state,
        onOpenCard,
        onMap = vm::map,
        onUnlisted = vm::markUnlisted,
        onDecline = vm::decline,
        onArchive = { vm.setArchived(it, true) },
        onRestore = { vm.setArchived(it, false) },
        onRetry = vm::retry,
        onAdd = { spec -> vm.addCard(spec) },
        onAddClosed = vm::addClosed,
        snackbarHostState = snackbar,
        askAbout = askAbout,
        onAsked = onAsked,
    )
}

/**
 * Cards and accounts (ui-design.md patterns). A newly found card is the hero: a large card face that asks which card it
 * is. Then credit and debit cards, each with its bill, what was spent and what it gives now, bank accounts with their
 * balance (D46), and "Add a card", which is always there; hidden ones fold away at the bottom. A card the list does not
 * have is a card like any other, under its kind with its bill and spending. Above everything, at most one quiet row
 * when the list has gained a card that could be one of those. Sheets: [MappingSheet], [AddCardSheet].
 *
 * Every instrument is one lazy item keyed by its id in every section, so a card that is set up, hidden or restored
 * travels to its new section (animated placement) while its look cross-fades from one form to the other.
 *
 * [initialMappingId] and [initialHiddenExpanded] only exist so previews and screenshots can show those states.
 */
@Composable
fun CardsScreen(
    state: CardsUiState,
    onOpenCard: (InstrumentId) -> Unit = {},
    onMap: (InstrumentId, String) -> Unit = { _, _ -> },
    onArchive: (InstrumentId) -> Unit = {},
    onRestore: (InstrumentId) -> Unit = {},
    onRetry: () -> Unit = {},
    initialMappingId: String? = null,
    initialHiddenExpanded: Boolean = false,
    onAdd: (AddCardSpec) -> Unit = {},
    /** The "Add a card" sheet has gone, whether or not a card was added. */
    onAddClosed: () -> Unit = {},
    snackbarHostState: SnackbarHostState? = null,
    /** "My card isn't listed" for a found card: the name on it and its bank, when they were given. */
    onUnlisted: (InstrumentId, cardName: String?, bank: BankRef?) -> Unit = { _, _, _ -> },
    /** "None of these" for the cards a "Now listed" row offered. */
    onDecline: (InstrumentId, productIds: List<String>) -> Unit = { _, _ -> },
    /** A card to open "Which card is this?" for as soon as the cards are read, asked for from another screen. */
    askAbout: String? = null,
    onAsked: () -> Unit = {},
) {
    var adding by rememberSaveable { mutableStateOf(false) }
    var mappingId by rememberSaveable { mutableStateOf(initialMappingId) }
    // What the sheet decided, applied once it has slid away, so the card's move into its section happens in view.
    var chosenProduct by rememberSaveable { mutableStateOf<String?>(null) }
    var hideChosen by rememberSaveable { mutableStateOf(false) }
    // "My card isn't listed", and what was said with it, in plain parts so the answer survives rotation.
    var unlistedChosen by rememberSaveable { mutableStateOf(false) }
    var unlistedName by rememberSaveable { mutableStateOf<String?>(null) }
    var unlistedBankId by rememberSaveable { mutableStateOf<String?>(null) }
    var unlistedBankName by rememberSaveable { mutableStateOf<String?>(null) }
    // "None of these": the ids of the cards that were on offer, one a line.
    var declined by rememberSaveable { mutableStateOf<String?>(null) }
    var hiddenExpanded by rememberSaveable { mutableStateOf(initialHiddenExpanded) }
    // A card the phone already had, to open once "Add a card" has slid away.
    var openAfterAdd by rememberSaveable { mutableStateOf<String?>(null) }
    val mapping = remember(state, mappingId) { mappingId?.let(state::asking) }

    val settle by rememberUpdatedState {
        val id = mappingId?.let(::InstrumentId)
        val product = chosenProduct
        val none = declined
        if (id != null) {
            when {
                product != null -> onMap(id, product)
                unlistedChosen -> onUnlisted(id, unlistedName, bankRef(unlistedBankId, unlistedBankName))
                none != null -> onDecline(id, none.lines().filter { it.isNotEmpty() })
                hideChosen -> onArchive(id)
            }
        }
        mappingId = null
        chosenProduct = null
        unlistedChosen = false
        unlistedName = null
        unlistedBankId = null
        unlistedBankName = null
        declined = null
        hideChosen = false
    }
    // Asked for from another screen: open the question for that card once, if there is still something to ask.
    val asked by rememberUpdatedState(onAsked)
    LaunchedEffect(askAbout, state.loading) {
        if (askAbout != null && !state.loading) {
            if (mappingId == null && state.asking(askAbout) != null) mappingId = askAbout
            asked()
        }
    }
    // The card was answered for or hidden elsewhere: the sheet has nothing left to ask.
    LaunchedEffect(mapping, state.loading) { if (mappingId != null && mapping == null && !state.loading) settle() }
    // Leaving the screen with a decision made but the sheet still closing: keep the decision.
    OnLeave { if (chosenProduct != null || unlistedChosen || declined != null || hideChosen) settle() }

    val latestOpen by rememberUpdatedState(onOpenCard)
    val latestRestore by rememberUpdatedState(onRestore)
    val actions = remember {
        RowActions(setUp = { mappingId = it.id.value }, open = { latestOpen(it.id) }, restore = { latestRestore(it.id) })
    }

    val online = LocalOnline.current
    ScreenScaffold(title = "Cards", snackbarHostState = snackbarHostState) {
        when {
            state.loading -> item(key = "loading", contentType = "loading") { CardsSkeleton(Modifier.animateItem()) }
            state.error -> item(key = "error", contentType = "state") {
                ErrorState(
                    title = "We couldn't open your cards",
                    body = "Try again. If it keeps happening, close the app and open it again.",
                    modifier = Modifier.animateItem().padding(top = Spacing.xxl),
                    onRetry = onRetry,
                )
            }
            state.isEmpty -> item(key = "empty", contentType = "state") {
                // Adding a card never waits for the list of cards or the internet.
                EmptyState(
                    title = "No cards yet",
                    body = "Add one yourself, or turn on SMS access and we'll find them.",
                    modifier = Modifier.animateItem().padding(top = Spacing.xxl),
                    actionLabel = "Add a card",
                    onAction = { adding = true },
                )
            }
            else -> {
                state.nowListed?.let { nowListedRow(it) { mappingId = it.id.value } }
                newCardsSection(state, online, actions)
                instrumentSection("credit", "Credit cards", state.creditCards, actions)
                instrumentSection("debit", "Debit cards", state.debitCards, actions)
                instrumentSection("accounts", "Bank accounts", state.bankAccounts, actions)
                item(key = "add-card", contentType = "action") {
                    SecondaryButton("Add a card", { adding = true }, Modifier.animateItem().gutter().padding(top = Spacing.xl).fillMaxWidth(), icon = CcIcons.Plus)
                }
                hiddenSection(state.archived, hiddenExpanded, onToggle = { hiddenExpanded = !hiddenExpanded }, actions)
            }
        }
    }

    // Both sheets stay composed, so they slide away instead of vanishing when their reason goes.
    MappingSheet(
        row = mapping,
        catalogReady = state.catalogReady,
        onDismiss = { settle() },
        onConfirm = { productId -> chosenProduct = productId },
        onHide = { hideChosen = true },
        perks = state.perks,
        onUnlisted = { answer ->
            val bank = answer.bank
            unlistedName = answer.cardName
            unlistedBankId = (bank as? BankRef.Listed)?.issuerId
            unlistedBankName = (bank as? BankRef.Typed)?.name
            unlistedChosen = true
        },
        onNoneOfThese = { declined = mapping?.offered.orEmpty().joinToString("\n") },
    )
    AddCardSheet(
        visible = adding,
        banks = state.banks,
        onDismiss = {
            adding = false
            onAddClosed()
            openAfterAdd?.let { onOpenCard(InstrumentId(it)) }
            openAfterAdd = null
        },
        onAdd = onAdd,
        onOpen = { openAfterAdd = it.value },
        outcome = state.added,
        adding = state.adding,
        attempt = state.addAttempt,
        perks = state.perks,
    )
}

/** The bank of a "My card isn't listed" answer, from its saved parts. */
private fun bankRef(issuerId: String?, typed: String?): BankRef? = issuerId?.let(BankRef::Listed) ?: typed?.let(BankRef::Typed)

// ----- Sections -----------------------------------------------------------------------------------------------------

/** The form an instrument item takes; switching form cross-fades in place while the item moves. */
private enum class Form { New, Held, Hidden }

@Immutable
private data class Slot(val form: Form, val position: GroupPosition)

/** What a row can do; built once per screen, so rows stay skippable. */
@Immutable
private class RowActions(val setUp: (InstrumentRow) -> Unit, val open: (InstrumentRow) -> Unit, val restore: (InstrumentRow) -> Unit)

/**
 * "Now listed": one quiet row, the card's glyph and a chevron, that opens "Which card is this?" for that card. No
 * banner, no badge; it goes once the user has answered either way.
 */
private fun LazyListScope.nowListedRow(row: NowListedRow, onClick: () -> Unit) {
    item(key = "now-listed", contentType = "now-listed") {
        GroupSlice(GroupPosition.Only, Modifier.animateItem().gutter().padding(top = Spacing.lg)) {
            ListRow(
                row.found,
                supporting = row.ask,
                leading = { CardGlyph(row.last4, row.id) },
                onClick = onClick,
                onClickLabel = "Choose which card this is",
                // The sentence is the whole row: it wraps, and is never cut.
                headlineMaxLines = SENTENCE_LINES,
                supportingMaxLines = SENTENCE_LINES,
            )
        }
    }
}

/** Enough lines for a one-sentence row at font scale 2 on a 320dp phone. */
private const val SENTENCE_LINES = 6

private fun LazyListScope.newCardsSection(state: CardsUiState, online: Boolean, actions: RowActions) {
    val rows = state.newlyDetected
    if (rows.isEmpty()) return
    sectionHeader("new", if (rows.size == 1) "New card found" else "${rows.size} new cards found")
    rows.forEach { row -> instrumentItem(row, Slot(Form.New, GroupPosition.Only), actions) }
    // Only while connecting is what is missing; Cards is not where missing benefits are explained.
    if (!state.catalogReady && !online) {
        item(key = "new-note", contentType = "note") {
            Text(
                Format.noCardList(online = false),
                Modifier.animateItem().gutter(),
                style = MaterialTheme.typography.bodySmall,
                color = CcTheme.colors.inkFaint,
            )
        }
    }
}

private fun LazyListScope.instrumentSection(key: String, title: String, rows: List<InstrumentRow>, actions: RowActions) {
    if (rows.isEmpty()) return
    sectionHeader(key, title)
    rows.forEachIndexed { i, row -> instrumentItem(row, Slot(Form.Held, GroupPosition.of(i, rows.size)), actions) }
}

private fun LazyListScope.hiddenSection(rows: List<InstrumentRow>, expanded: Boolean, onToggle: () -> Unit, actions: RowActions) {
    if (rows.isEmpty()) return
    item(key = "header-hidden", contentType = "section-header") { HiddenHeader(rows.size, expanded, onToggle, Modifier.animateItem()) }
    if (expanded) {
        rows.forEachIndexed { i, row -> instrumentItem(row, Slot(Form.Hidden, GroupPosition.of(i, rows.size)), actions) }
    } else {
        item(key = "hidden-note", contentType = "note") {
            Text(
                "Not counted in your spending or benefits.",
                Modifier.animateItem().gutter(),
                style = MaterialTheme.typography.bodySmall,
                color = CcTheme.colors.inkFaint,
            )
        }
    }
}

/**
 * One instrument, keyed by its id whichever section it is in. A grouped row draws its slice of the section's card
 * ([groupSlice]); a new card is a standalone card. When the form changes (set up, hidden, restored) the old look fades
 * out and the new one in while the size springs, and the lazy list slides the item to its new place.
 */
private fun LazyListScope.instrumentItem(row: InstrumentRow, slot: Slot, actions: RowActions) {
    item(key = "i-${row.id.value}", contentType = "instrument") {
        // The row travels with its form: the outgoing look keeps the row it was drawn with (a new card does not show
        // its product name in the old hero while it leaves), the incoming one gets the new row.
        FormSwap(slot.form, row, Modifier.animateItem().gutter()) { form, shown ->
            when (form) {
                Form.New -> Box(Modifier.padding(bottom = Spacing.md)) { NewCardHero(shown) { actions.setUp(shown) } }
                Form.Held -> GroupSlice(slot.position, dividerInset = CardFaceRowInset) {
                    InstrumentRowView(shown) { actions.open(shown) }
                }
                Form.Hidden -> GroupSlice(slot.position, dividerInset = CardFaceRowInset) {
                    CardBalanceRow(
                        name = if (shown.kind == InstrumentKind.BANK_ACCOUNT) shown.name else shown.title,
                        leading = { Leading(shown, blank = true) },
                        detail = shown.detail.ifBlank { null },
                        trailing = {
                            TextAction("Show again", { actions.restore(shown) }, Modifier.semantics { contentDescription = "Show ${shown.name} again" })
                        },
                        contentPadding = PaddingValues(start = Spacing.lg, end = Spacing.xs, top = Spacing.md, bottom = Spacing.md),
                    )
                }
            }
        }
    }
}

/**
 * [ContentSwap] tuned for an item that changes form while it travels: the old look leaves in 90ms, the new one fades
 * in only once the move is mostly done (after 200ms), so a card never ghosts over the rows it passes. Size springs.
 * The swap is keyed by [form] only; each side is drawn with the [row] it had when it was the target.
 */
@Composable
private fun FormSwap(form: Form, row: InstrumentRow, modifier: Modifier = Modifier, content: @Composable (Form, InstrumentRow) -> Unit) {
    val reduce = LocalReduceMotion.current
    FollowHeight(form)
    AnimatedContent(
        targetState = FormOf(form, row),
        modifier = modifier,
        contentKey = { it.form },
        transitionSpec = {
            if (reduce) ContentTransform(EnterTransition.None, ExitTransition.None, sizeTransform = null)
            else (fadeIn(Motion.enter(Motion.MEDIUM, delay = 200)) + scaleIn(Motion.enter(Motion.MEDIUM, delay = 200), initialScale = 0.98f))
                .togetherWith(fadeOut(Motion.exit(90)))
                .using(SizeTransform(clip = false) { _, _ -> Motion.gentle() })
        },
        label = "instrumentForm",
    ) { content(it.form, it.row) }
}

@Immutable
private data class FormOf(val form: Form, val row: InstrumentRow)

/** "Hidden · 2": the app's one disclosure row, so the whole header is the toggle. */
@Composable
private fun HiddenHeader(count: Int, expanded: Boolean, onToggle: () -> Unit, modifier: Modifier = Modifier) {
    DisclosureRow("Hidden · $count", expanded, onToggle, modifier.gutter().padding(top = Spacing.xl))
}

// ----- Rows ---------------------------------------------------------------------------------------------------------

/**
 * A newly found card, the hero of the screen: a large face that shines once as it arrives, the question, where and when
 * it was found, and the way to answer. The whole card is one target that sinks when pressed. It can always be
 * answered: with no list of cards the sheet still has "My card isn't listed".
 */
@Composable
private fun NewCardHero(row: InstrumentRow, onClick: () -> Unit) {
    CcCard(
        Modifier.semantics { role = Role.Button },
        onClick = onClick,
        onClickLabel = "Choose which card this is",
        contentPadding = PaddingValues(Spacing.lg),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            // At the largest text sizes the face gives width to the question, so a bank's name is not broken mid-word.
            CardFace(row.last4, row.id, width = if (LocalDensity.current.fontScale > 1.5f) HeroFaceLargeText else HeroFace, sheen = true)
            Spacer(Modifier.width(Spacing.lg))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Spacing.xxs)) {
                // The question is never cut: it wraps at large text sizes.
                Text(row.issuer?.let { "Which $it card is this?" } ?: "Which card is this?", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface)
                (row.foundCaption ?: row.senderCaption)?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = CcTheme.colors.inkFaint) }
                Spacer(Modifier.height(Spacing.xs))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    val cue = MaterialTheme.colorScheme.primary
                    Text("Choose your card", Modifier.weight(1f, fill = false), style = MaterialTheme.typography.labelLarge, color = cue)
                    Icon(CcIcons.ChevronRight, contentDescription = null, Modifier.size(18.dp), tint = cue)
                }
            }
        }
    }
}

private val HeroFace = 96.dp
private val HeroFaceLargeText = 64.dp

/** A held card with its few lines ([CardGlance]), or an account with its balance and how fresh that is. */
@Composable
private fun InstrumentRowView(row: InstrumentRow, onClick: () -> Unit) {
    val b = row.balance
    val glance = row.glance
    CardBalanceRow(
        name = if (row.kind == InstrumentKind.BANK_ACCOUNT) Names.keepEnding(row.name) else row.title,
        leading = { Leading(row) },
        label = b?.label,
        amount = b?.amount,
        provenance = b?.provenance,
        estimated = b?.estimated == true,
        detail = row.detail.ifBlank { null },
        onClick = onClick,
        onClickLabel = "Open details",
        footer = if (glance != null) ({ GlanceLines(glance) }) else null,
    )
}

@Composable
private fun GlanceLines(g: CardGlance) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Column(verticalArrangement = Arrangement.spacedBy(Spacing.xxs)) {
        g.bill?.let {
            val color = when (g.billUrgency) {
                DueUrgency.CALM -> MaterialTheme.colorScheme.onSurface
                DueUrgency.SOON -> Tone.Warning.colors().content
                DueUrgency.OVERDUE -> Tone.Negative.colors().content
            }
            Text(it, style = MaterialTheme.typography.bodyMedium, color = color)
        }
        g.spend?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = muted) }
        g.limit?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = muted) }
        g.benefit?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = if (g.benefitReady) MaterialTheme.colorScheme.primary else muted) }
    }
}

/**
 * Leading slot: a card face for cards, a bank tile of the same size and shape for accounts. Reads as
 * "ending 4 4 0 1" to TalkBack.
 */
@Composable
private fun Leading(row: InstrumentRow, blank: Boolean = false) {
    if (row.kind == InstrumentKind.BANK_ACCOUNT) {
        Box(
            Modifier
                .clearAndSetSemantics { contentDescription = "ending ${row.last4.toCharArray().joinToString(" ")}" }
                .size(width = CardFaceRow, height = CardFaceRow / 1.586f)
                .background(Tone.Neutral.colors().container, RoundedCornerShape(CardFaceRow * 0.06f)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(CcIcons.Bank, contentDescription = null, Modifier.size(Sizes.icon - 2.dp), tint = MaterialTheme.colorScheme.onSurface)
        }
    } else {
        CardFace(row.last4, row.id, blank = blank)
    }
}

// ----- Loading ------------------------------------------------------------------------------------------------------

/** A hero card and a section of card rows, laid out like the real list so nothing jumps when data arrives. */
@Composable
private fun CardsSkeleton(modifier: Modifier = Modifier) {
    Column(modifier.fillMaxWidth().clearAndSetSemantics { contentDescription = "Loading cards" }) {
        SkeletonLine(0.32f, Modifier.gutter().padding(top = Spacing.xl, bottom = Spacing.md), height = 14.dp)
        CcCard(Modifier.gutter(), contentPadding = PaddingValues(Spacing.lg), spacing = Spacing.lg) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(width = HeroFace, height = HeroFace / 1.586f).skeleton(RoundedCornerShape(HeroFace * 0.06f)))
                Spacer(Modifier.width(Spacing.lg))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                    SkeletonLine(0.8f, height = 14.dp)
                    SkeletonLine(0.5f, height = 10.dp)
                }
            }
            SkeletonLine(0.6f, height = 12.dp)
        }
        SkeletonLine(0.4f, Modifier.gutter().padding(top = Spacing.xl + Spacing.md, bottom = Spacing.md), height = 14.dp)
        CcCard(Modifier.gutter(), contentPadding = PaddingValues(vertical = Spacing.xs), spacing = 0.dp) {
            repeat(3) { i -> SkeletonCardRow(seed = i) }
        }
    }
}

@Composable
private fun SkeletonCardRow(seed: Int) {
    val widths = floatArrayOf(0.7f, 0.55f, 0.64f, 0.5f, 0.6f)
    Row(
        Modifier.fillMaxWidth().height(88.dp).padding(horizontal = Spacing.lg),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(width = CardFaceRow, height = CardFaceRow / 1.586f).skeleton(RoundedCornerShape(CardFaceRow * 0.06f)))
        Spacer(Modifier.width(Spacing.md))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            SkeletonLine(widths[seed % widths.size], height = 14.dp)
            Row {
                SkeletonLine(widths[(seed + 2) % widths.size] * 0.6f, Modifier.weight(1f), height = 10.dp)
                Spacer(Modifier.width(Spacing.lg))
                Box(Modifier.width(64.dp).height(12.dp).skeleton())
            }
        }
    }
}

@Preview(name = "Cards light", widthDp = 360, heightDp = 800)
@Preview(name = "Cards dark", widthDp = 360, heightDp = 800, uiMode = android.content.res.Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun CardsPreview() = PreviewSurface { CardsScreen(CardsPreviewStates.populated) }

@Preview(name = "Cards loading", widthDp = 360, heightDp = 800)
@Composable
private fun CardsLoadingPreview() = PreviewSurface { CardsScreen(CardsUiState()) }

@Preview(name = "Cards empty", widthDp = 360, heightDp = 800)
@Composable
private fun CardsEmptyPreview() = PreviewSurface { CardsScreen(CardsPreviewStates.empty) }
