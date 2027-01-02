package dev.thecodepapaya.cardmaxxing.ui.cards

import dev.thecodepapaya.cardmaxxing.ui.format.Format
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentKind
import dev.thecodepapaya.cardmaxxing.theme.CcTheme
import dev.thecodepapaya.cardmaxxing.theme.Spacing
import dev.thecodepapaya.cardmaxxing.ui.design.CardFace
import dev.thecodepapaya.cardmaxxing.ui.design.CcBottomSheet
import dev.thecodepapaya.cardmaxxing.ui.design.ChoiceRow
import dev.thecodepapaya.cardmaxxing.ui.design.ContentSwap
import dev.thecodepapaya.cardmaxxing.ui.design.LocalSheetClose
import dev.thecodepapaya.cardmaxxing.ui.design.PickerSheetContent
import dev.thecodepapaya.cardmaxxing.ui.design.PrimaryButton
import dev.thecodepapaya.cardmaxxing.ui.design.SearchField
import dev.thecodepapaya.cardmaxxing.ui.design.TextAction
import dev.thecodepapaya.cardmaxxing.ui.design.Tone
import dev.thecodepapaya.cardmaxxing.ui.design.isTight
import dev.thecodepapaya.cardmaxxing.ui.design.pickerGroupLabel
import dev.thecodepapaya.cardmaxxing.ui.design.rememberHaptics
import dev.thecodepapaya.cardmaxxing.ui.design.reflowItem
import dev.thecodepapaya.cardmaxxing.ui.design.SlantTick
import dev.thecodepapaya.cardmaxxing.ui.common.Names
import dev.thecodepapaya.cardmaxxing.ui.design.DisclosureRow
import dev.thecodepapaya.cardmaxxing.ui.design.SecondaryButton
import dev.thecodepapaya.cardmaxxing.ui.design.SheetContent
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentId
import androidx.compose.foundation.layout.PaddingValues

/**
 * "Which card is this?" for a card found in messages, one whose earlier choice was wrong, or one the list may now have
 * (ui-design.md "All banks", D114). A choice is confirmed with the button, never on first tap, so a mis-tap in a long
 * list costs nothing; the sheet then shows the card and what it gives ([CardReveal]). It opens on the cards of the card's
 * bank, with "Show all banks" under them, or on all banks while the bank is not known. A bank's cards end with "It's a
 * different Northwind credit card", so there is an answer with no cards to pick from.
 * A card found in a known bank's messages opens with that bank suggested ([SuggestedBank], P76) and the only card that
 * fits already picked. An answer that would make this card one with another is asked about first ([MergeStep]).
 * "Hide this card" hides it instead: that is for a card the user does not want in the app, never the way out for one that is not here.
 *
 * [onAnswer] and [onHide] record the outcome; the caller applies it in [onDismiss] (which every way of closing ends in),
 * so the card moves into its section after the sheet has gone, in view. Compose it always: it is open while [row] is not
 * null.
 */
@Composable
fun MappingSheet(
    row: InstrumentRow?,
    onDismiss: () -> Unit,
    onAnswer: (CardAnswer) -> Unit,
    onHide: () -> Unit,
    /** What each card in the catalog gives, for the end of the sheet. */
    perks: CardPerks? = null,
    /** An answer that was not saved because it makes two cards one ([AskAgain]): the sheet opens on that question. */
    again: CardAnswer? = null,
) {
    CcBottomSheet(item = row, onDismiss = onDismiss) { shown ->
        MappingSheetContent(
            shown, onAnswer, onHide, onDone = onDismiss, perks = perks,
            initialStage = again?.let { MappingStage.Merge }, initialBank = again?.issuerId ?: shown.bankId, initialAnswer = again?.copy(mergeWith = null),
        )
    }
}

/** Where "Which card is this?" is. */
enum class MappingStage {
    /** "Which bank is it from?": every bank, and by search every card. */
    Banks,

    /** The cards of one bank, and "It's a different Northwind credit card". */
    Cards,

    /** "Make these one card?" */
    Merge,

    /** The card, and what it gives. */
    Reveal,
}

/**
 * The inside of [MappingSheet]: a [PickerSheetContent] that cross-fades into [CardReveal] once the card is answered for.
 * Also rendered on its own by previews and screenshots ([initialStage], [initialBank], [initialAnswer], [initialQuery],
 * [initialBothKinds]). While the search field has focus or text the sheet holds its full height, so it does not shrink
 * and grow under the user's fingers as results narrow.
 */
@Composable
fun MappingSheetContent(
    row: InstrumentRow,
    onAnswer: (CardAnswer) -> Unit,
    onHide: () -> Unit,
    modifier: Modifier = Modifier,
    onDone: () -> Unit = {},
    perks: CardPerks? = null,
    initialStage: MappingStage? = null,
    initialBank: String? = row.bankId,
    initialAnswer: CardAnswer? = null,
    initialQuery: String = "",
    initialBothKinds: Boolean = false,
) {
    fun bank(id: String?) = row.banks.firstOrNull { it.issuerId == id }
    /** What is picked when [bank] is shown: the card's own or suggested product, or the one thing there is to pick. */
    fun pickedAt(bank: AddCardBank): CardAnswer? {
        val product = (row.productId ?: row.suggestedProduct)?.let { id -> bank.cards.firstOrNull { it.productId == id } }
        return when {
            product != null -> CardAnswer(bank.issuerId, product.kind, product.productId)
            row.cardsOf(bank).isEmpty() && !row.kindGuessed -> CardAnswer(bank.issuerId, row.kind, null)
            else -> null
        }
    }
    val first = rememberSaveable(row.id.value) { if (bank(row.bankId) == null) MappingStage.Banks else MappingStage.Cards }
    var stage by rememberSaveable(row.id.value) { mutableStateOf(initialStage ?: first) }
    var bankId by rememberSaveable(row.id.value) { mutableStateOf(initialBank) }
    // Set when a bank is opened: a message read meanwhile can change the row, never what is picked in front of the user.
    var picked by rememberSaveable(row.id.value, stateSaver = CardAnswer.Saver) { mutableStateOf(initialAnswer ?: bank(initialBank)?.let(::pickedAt)) }
    val opened by rememberSaveable(row.id.value) { mutableStateOf(picked?.productId) }
    /** The banks were shown, so "Back" from a bank's cards goes there. */
    var fromBanks by rememberSaveable(row.id.value) { mutableStateOf(first == MappingStage.Banks) }
    /** The cards of the other kind are shown too. */
    var bothKinds by rememberSaveable(row.id.value) { mutableStateOf(initialBothKinds) }
    /** The card the picked answer would make this one with; it can come, or go, while the sheet is open. */
    val same = picked?.let(row::becomesOneWith)
    // Nothing to ask about (yet), or the bank has gone from the list: the step before.
    val at = when {
        stage == MappingStage.Merge && same == null -> MappingStage.Cards
        else -> stage
    }.let { if (it == MappingStage.Cards && bank(bankId) == null) MappingStage.Banks else it }
    val haptics = rememberHaptics()
    val focusManager = LocalFocusManager.current
    val sheetClose = LocalSheetClose.current
    val finish by rememberUpdatedState { sheetClose?.invoke() ?: onDone() }
    val bankList = rememberLazyListState()
    val open: (AddCardBank, CardAnswer?) -> Unit = { bank, answer ->
        focusManager.clearFocus()
        bankId = bank.issuerId
        picked = answer
        bothKinds = answer != null && answer.kind != row.kind
        stage = MappingStage.Cards
    }
    // [with] is the card the user has just agreed to make this one with; null when they were not asked.
    val save: (with: InstrumentId?) -> Unit = { with ->
        picked?.let {
            haptics.confirm()
            onAnswer(it.copy(mergeWith = with))
            stage = MappingStage.Reveal
        }
    }
    val hide: () -> Unit = {
        haptics.confirm()
        onHide()
        finish()
    }
    val toBanks: () -> Unit = {
        fromBanks = true
        stage = MappingStage.Banks
    }
    // The step before this one; null where the sheet opened, and at its end.
    val back: (() -> Unit)? = when (at) {
        MappingStage.Banks -> if (first == MappingStage.Banks) null else ({
            bank(row.bankId)?.let { open(it, pickedAt(it)) }
            fromBanks = false
        })
        MappingStage.Cards -> toBanks.takeIf { fromBanks }
        MappingStage.Merge -> ({ stage = MappingStage.Cards })
        MappingStage.Reveal -> null
    }
    BackHandler(enabled = back != null) { back?.invoke() }

    ContentSwap(targetState = at, modifier, label = "mapping") { shown ->
        when (shown) {
            MappingStage.Banks -> BankPickStep(
                row.banks,
                title = TITLE,
                onPick = { open(it, pickedAt(it)) },
                onPickCard = { b, c -> open(b, CardAnswer(b.issuerId, c.kind, c.productId)) },
                suggested = bank(row.bankId).takeIf { row.fromBankMessages },
                cardFits = { row.kindGuessed || it.kind == row.kind },
                initialQuery = initialQuery,
                listState = bankList,
                about = { DetectedCard(row, null) },
                onHide = hide.takeIf { first == MappingStage.Banks },
                onBack = back,
            )
            MappingStage.Cards -> bank(bankId)?.let { bank ->
                MappingPicker(
                    row,
                    bank,
                    picked,
                    onPick = { picked = it },
                    suggestedIsPicked = row.suggestedProduct != null && row.suggestedProduct == opened,
                    bothKinds = bothKinds,
                    onBothKinds = { bothKinds = it },
                    initialQuery = initialQuery,
                    onUse = {
                        focusManager.clearFocus()
                        if (same != null) stage = MappingStage.Merge else save(null)
                    },
                    onAllBanks = toBanks.takeIf { !fromBanks },
                    onHide = hide.takeIf { !fromBanks },
                    onBack = back,
                )
            }
            MappingStage.Merge -> same?.let { other ->
                MergeStep(row, other, onCancel = { stage = MappingStage.Cards }, onMerge = { save(other.card.id) })
            }
            MappingStage.Reveal -> {
                val answer = picked
                // Another card of a bank, which is one with a card that has its product: that product stays.
                val product = answer?.productId ?: same?.card?.productId
                CardReveal(
                    row.last4,
                    row.id,
                    when {
                        product != null -> bank(answer?.issuerId)?.cards?.firstOrNull { it.productId == product }?.name ?: row.title
                        row.nickname != null -> row.nickname
                        else -> Format.describedCardName(bank(answer?.issuerId)?.name, row.cardName, answer?.kind ?: row.kind)
                    },
                    remember(perks, product) { product?.let { perks?.of(it) }.orEmpty() },
                    onDone = { finish() },
                    tracked = product == null || perks?.byNameOnly(product) != false,
                )
            }
        }
    }
}

private const val TITLE = "Which card is this?"

/** "credit" or "debit". */
private val InstrumentKind.word: String get() = if (this == InstrumentKind.DEBIT_CARD) "debit" else "credit"

@Composable
private fun MappingPicker(
    row: InstrumentRow,
    bank: AddCardBank,
    picked: CardAnswer?,
    onPick: (CardAnswer) -> Unit,
    /** The one card that fits was picked when the sheet opened. */
    suggestedIsPicked: Boolean,
    bothKinds: Boolean,
    onBothKinds: (Boolean) -> Unit,
    initialQuery: String,
    onUse: () -> Unit,
    onAllBanks: (() -> Unit)?,
    onHide: (() -> Unit)?,
    onBack: (() -> Unit)?,
) {
    var query by rememberSaveable(row.id.value, bank.issuerId) { mutableStateOf(initialQuery) }
    var searchFocused by remember { mutableStateOf(false) }
    val list = rememberLazyListState()
    // A new search starts at the top; the position is otherwise kept, also across rotation.
    var listQuery by rememberSaveable(row.id.value, bank.issuerId) { mutableStateOf(initialQuery) }
    LaunchedEffect(query) {
        if (query != listQuery) {
            listQuery = query
            list.scrollToItem(0)
        }
    }
    val otherKind = if (row.kind == InstrumentKind.DEBIT_CARD) InstrumentKind.CREDIT_CARD else InstrumentKind.DEBIT_CARD
    val cards = remember(row, bank) { row.cardsOf(bank) }
    val otherCards = remember(row, bank) { if (row.kindGuessed) row.cardsOf(bank, otherKind) else emptyList() }
    val shown = remember(cards, query) { searchCards(cards, query) }
    val shownOther = remember(otherCards, query) { searchCards(otherCards, query) }
    val searching = query.isNotBlank()
    val searchable = cards.size + otherCards.size > SEARCH_THRESHOLD
    val suggested = row.fromBankMessages && bank.issuerId == row.bankId
    val noneListed = "We don't list its ${row.kind.word} cards yet.".takeIf { cards.isEmpty() }
    val pickedName = picked?.let { p -> bank.cards.firstOrNull { it.productId == p.productId }?.name }

    PickerSheetContent(
        title = TITLE,
        // With large text the suggested bank needs the room, or the first of its cards starts out of view.
        supporting = "Pick the name printed on your card.".takeUnless { cards.isEmpty() || (suggested && isTight()) },
        holdHeight = searchable && (searchFocused || query.isNotEmpty()),
        listState = list,
        about = { DetectedCard(row, pickedName) },
        header = if (!searchable) null else ({
            SearchField(query, { query = it }, placeholder = "Search ${bank.name} cards", modifier = Modifier.onFocusChanged { searchFocused = it.hasFocus })
        }),
        footer = onAllBanks?.let { all -> { StepRow("Show all banks", onClick = all) } },
        actions = {
            PrimaryButton(
                "This is my card",
                onClick = onUse,
                modifier = Modifier.fillMaxWidth(),
                enabled = picked != null && (picked.productId == null || picked.productId != row.productId),
            )
            onHide?.let { HideAction(it) }
            onBack?.let { TextAction("Back", it, Modifier.fillMaxWidth(), tone = Tone.Neutral) }
        },
    ) {
        fun cardRows(cards: List<ProductOption>) = items(cards, key = { it.productId }, contentType = { "choice" }) { o ->
            ChoiceRow(o.name, picked?.productId == o.productId, onClick = { onPick(CardAnswer(bank.issuerId, o.kind, o.productId)) }, reflowItem(), supporting = o.facts)
        }
        // Last under the cards of its kind, and still there when a search finds none of them.
        fun otherCard(kind: InstrumentKind, others: Boolean) = item(key = "other-$kind", contentType = "choice") {
            val answer = CardAnswer(bank.issuerId, kind, null)
            ChoiceRow(Format.otherCard(bank.name, kind.word, others), picked == answer, onClick = { onPick(answer) }, reflowItem())
        }

        if (suggested && !searching) {
            item(key = "suggested-bank", contentType = "suggested-bank") {
                SuggestedBank(Format.fromBankMessages(bank.name), noneListed ?: SUGGESTED_ASK.takeIf { suggestedIsPicked }, reflowItem())
            }
        } else if (!searching) {
            pickerGroupLabel("bank", "From ${bank.name}")
        }
        when {
            searching && shown.isEmpty() && shownOther.isEmpty() -> item(key = "no-match", contentType = "notice") { Notice(noMatch(query), reflowItem()) }
            noneListed != null && !suggested && !searching -> item(key = "none-listed", contentType = "notice") { Notice(noneListed, reflowItem()) }
        }
        cardRows(shown)
        otherCard(row.kind, cards.isNotEmpty())
        if (row.kindGuessed) {
            val label = Format.instrumentKind(otherKind) + "s"
            if (searching) {
                if (shownOther.isNotEmpty()) pickerGroupLabel("other-kind", label)
            } else {
                item(key = "other-kind", contentType = "disclosure") {
                    DisclosureRow(
                        label, bothKinds, onToggle = { onBothKinds(!bothKinds) }, reflowItem(),
                        contentPadding = PaddingValues(horizontal = Spacing.sm, vertical = Spacing.md), shape = MaterialTheme.shapes.medium,
                    )
                }
            }
            if (searching || bothKinds) cardRows(shownOther)
            if (!searching && bothKinds) otherCard(otherKind, otherCards.isNotEmpty())
        }
    }
}

private const val SUGGESTED_ASK = "Is it this one? Check the name on your card."

/**
 * "Make these one card?": what the answer would do, before it is done, because it cannot be undone (D114). Both cards as
 * the user knows them, the found one first. "Cancel" is the big button and goes back to the choice as it was.
 */
@Composable
private fun MergeStep(row: InstrumentRow, other: SameDigitsCard, onCancel: () -> Unit, onMerge: () -> Unit) {
    SheetContent(
        title = "Make these one card?",
        actions = {
            PrimaryButton("Cancel", onCancel, Modifier.fillMaxWidth())
            SecondaryButton("Make them one card", onMerge, Modifier.fillMaxWidth())
        },
    ) {
        // Before the cards, so that it is read without scrolling at any text size.
        Text(
            "They'll become one card with the payments of both. You can't undo this.",
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurface,
        )
        CardIdentity(row.last4, row.id, row.name, row.foundCaption ?: row.senderCaption)
        CardIdentity(other.card.last4, other.card.id, other.name, if (other.card.archived) "Hidden" else "Already in your cards")
    }
}

/** A card as an object: its face, its name and one quiet line. One TalkBack stop. */
@Composable
private fun CardIdentity(last4: String, id: InstrumentId, name: String, caption: String?) {
    Row(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}, verticalAlignment = Alignment.CenterVertically) {
        CardFace(last4, id, width = 64.dp)
        Spacer(Modifier.width(Spacing.md))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Spacing.xxs)) {
            ContentSwap(targetState = name, label = "cardName") { shown ->
                Text(Names.keepEnding(shown), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface, maxLines = 3, overflow = TextOverflow.Ellipsis)
            }
            caption?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = CcTheme.colors.inkFaint) }
        }
    }
}

/**
 * The bank a card's messages come from, as the first thing in the list: tinted like a chosen row and led by the slant
 * tick, so it reads as "start here". Not a control: the cards under it are. One TalkBack stop, and a heading.
 */
@Composable
private fun SuggestedBank(title: String, supporting: String?, modifier: Modifier = Modifier) {
    val s = MaterialTheme.colorScheme
    Row(
        modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.medium)
            .background(s.primaryContainer.copy(alpha = if (CcTheme.colors.isDark) 0.55f else 0.7f))
            .semantics(mergeDescendants = true) { heading() }
            .padding(Spacing.md),
    ) {
        SlantTick(Modifier.padding(top = Spacing.xs))
        Spacer(Modifier.width(Spacing.sm))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Spacing.xxs)) {
            Text(title, style = MaterialTheme.typography.titleMedium, color = s.onSurface)
            supporting?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = s.onSurfaceVariant) }
        }
    }
}

/** The card being identified. Once a product is picked the name cross-fades to it, so the choice reads as "this card is a Pulse UPI" before it is confirmed. */
@Composable
private fun DetectedCard(row: InstrumentRow, pickedName: String?) =
    CardIdentity(row.last4, row.id, pickedName ?: row.title, row.foundCaption ?: row.senderCaption)
