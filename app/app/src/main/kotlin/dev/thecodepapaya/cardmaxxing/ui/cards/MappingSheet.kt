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
import androidx.compose.runtime.derivedStateOf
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
import dev.thecodepapaya.cardmaxxing.ui.common.LocalOnline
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
import dev.thecodepapaya.cardmaxxing.ui.source.BankRef
import dev.thecodepapaya.cardmaxxing.ui.source.namesBank

/**
 * "Which card is this?" for a card found in messages, one whose earlier choice was wrong, or one the list may now have.
 * A choice is confirmed with the button, never on first tap, so a mis-tap in a long list costs nothing; the sheet then
 * shows the card and what it gives ([CardReveal]). A card whose bank nobody has named is asked its bank first, then shown
 * that bank's cards only. "My bank isn't here" and "My card isn't listed" are always in view, so there is an answer with no
 * cards to pick from and with no list of cards at all. A card found in a known bank's messages opens with that bank
 * suggested ([SuggestedBank], P76): its cards first, the only one that fits already picked, and "Bank name" filled in.
 * "Not my card" hides it instead: that is for a card that is not the user's, never the way out for one that is not listed.
 *
 * [onConfirm], [onUnlisted], [onNoneOfThese] and [onHide] record the outcome; the caller applies it in [onDismiss]
 * (which every way of closing ends in), so the card moves into its section after the sheet has gone, in view.
 * [onNoneOfThese] is "My card isn't listed" for a card the user has already said that about: nothing more is asked,
 * and the caller remembers the answer for [InstrumentRow.offered]. Compose it always: it is open while [row] is not null.
 */
@Composable
fun MappingSheet(
    row: InstrumentRow?,
    catalogReady: Boolean,
    onDismiss: () -> Unit,
    onConfirm: (productId: String) -> Unit,
    onHide: () -> Unit,
    /** What each card in the catalog gives, for the end of the sheet. */
    perks: CardPerks? = null,
    onUnlisted: (UnlistedAnswer) -> Unit = {},
    onNoneOfThese: () -> Unit = {},
) {
    CcBottomSheet(item = row, onDismiss = onDismiss) { shown ->
        MappingSheetContent(
            shown, catalogReady, onConfirm, onHide, onDone = onDismiss, perks = perks,
            onUnlisted = onUnlisted, onNoneOfThese = onNoneOfThese,
        )
    }
}

/** Where "Which card is this?" is. */
enum class MappingStage {
    /** "Which bank is it from?", asked first and only when nobody has said. With no banks to list it is [BankName]. */
    Bank,

    /** "My bank isn't here": the bank's name, typed. */
    BankName,

    /** The cards to pick from: the chosen bank's, or, for a card whose bank is known, its own first and then the rest. */
    Pick,

    /** "My card isn't listed": the name on the card. */
    Describe,

    /** The card, and what it gives. */
    Reveal,
}

/**
 * The inside of [MappingSheet]: a [PickerSheetContent] that cross-fades into [CardReveal] once the card is answered for.
 * Also rendered on its own by previews and screenshots ([initialSelection], [initialQuery], [initialDone],
 * [initialStage], [initialBank]). While the search field has focus or text the sheet holds its full height, so it does not shrink and
 * grow under the user's fingers as results narrow.
 */
@Composable
fun MappingSheetContent(
    row: InstrumentRow,
    catalogReady: Boolean,
    onConfirm: (productId: String) -> Unit,
    onHide: () -> Unit,
    modifier: Modifier = Modifier,
    onDone: () -> Unit = {},
    initialSelection: String? = row.productId ?: row.suggestedProduct,
    initialQuery: String = "",
    initialDone: String? = null,
    perks: CardPerks? = null,
    onUnlisted: (UnlistedAnswer) -> Unit = {},
    onNoneOfThese: () -> Unit = {},
    initialStage: MappingStage? = null,
    initialBank: String? = null,
) {
    // Cards offered by a "Now listed" row are the question themselves: the bank is not asked before them.
    val asksBank = row.askBank && row.offered.isEmpty()
    val first = when {
        !asksBank -> MappingStage.Pick
        row.banks.isEmpty() -> MappingStage.BankName
        else -> MappingStage.Bank
    }
    var stage by rememberSaveable(row.id.value) { mutableStateOf(initialStage ?: if (initialDone != null) MappingStage.Reveal else first) }
    /** The card picked from the list; null on [MappingStage.Reveal] when the card is not listed. */
    var done by rememberSaveable(row.id.value) { mutableStateOf(initialDone) }
    var cardName by rememberSaveable(row.id.value) { mutableStateOf(row.cardName.orEmpty()) }
    /** The bank picked from the list; null while none is, and when it was typed ([bankName]). */
    var bankId by rememberSaveable(row.id.value) { mutableStateOf(initialBank) }
    var bankName by rememberSaveable(row.id.value) { mutableStateOf("") }
    /** The known bank as the user leaves it in "My card isn't listed": another name there is another bank. */
    var knownBank by rememberSaveable(row.id.value) { mutableStateOf(row.issuer.orEmpty()) }
    val bank = row.banks.firstOrNull { it.issuerId == bankId }
    /** The bank as it will be shown, once the user has said it. */
    val saidBank = bank?.name ?: bankName.trim().takeIf { it.isNotEmpty() }
    // The cards of the bank that was picked, in the words and order of every other list here.
    val bankCards = remember(bank, row.mappingOptions) {
        bank?.cards?.mapTo(HashSet()) { it.productId }?.let { ids -> row.mappingOptions.filter { it.productId in ids }.map { it.copy(sameIssuer = true) } }
    }
    val haptics = rememberHaptics()
    val focusManager = LocalFocusManager.current
    val sheetClose = LocalSheetClose.current
    val finish by rememberUpdatedState { sheetClose?.invoke() ?: onDone() }
    val notListed: () -> Unit = {
        haptics.confirm()
        focusManager.clearFocus()
        val said = if (!asksBank) otherBank(row, knownBank) else bank?.let { BankRef.Listed(it.issuerId) } ?: saidBank?.let(BankRef::Typed)
        onUnlisted(UnlistedAnswer(cardName.trim().takeIf { it.isNotEmpty() }, said))
        done = null
        stage = MappingStage.Reveal
    }
    val back: () -> Unit = {
        stage = when {
            stage != MappingStage.Describe -> MappingStage.Bank
            !asksBank -> MappingStage.Pick
            bank == null -> MappingStage.BankName
            bankCards.isNullOrEmpty() -> MappingStage.Bank
            else -> MappingStage.Pick
        }
    }
    val hide: () -> Unit = {
        haptics.confirm()
        onHide()
        finish()
    }
    BackHandler(enabled = stage != first && stage != MappingStage.Reveal, onBack = back)

    ContentSwap(targetState = stage, modifier, label = "mapping") { shown ->
        when (shown) {
            MappingStage.Pick -> MappingPicker(
                row,
                bankCards ?: row.mappingOptions,
                bank?.name ?: row.issuer,
                catalogReady,
                initialSelection,
                initialQuery,
                onUse = { productId ->
                    haptics.confirm()
                    onConfirm(productId)
                    done = productId
                    stage = MappingStage.Reveal
                },
                onHide = hide.takeIf { first == MappingStage.Pick },
                onBack = back.takeIf { first != MappingStage.Pick },
                onNotListed = {
                    // Said before: there is nothing more to ask, only to remember that these were not it either.
                    if (row.unlisted && saidBank == null) {
                        onNoneOfThese()
                        finish()
                    } else {
                        stage = MappingStage.Describe
                    }
                },
            )
            MappingStage.Describe -> DescribeCardStep(
                title = "Which card is this?",
                supporting = "We'll track its spending and bills.",
                name = cardName,
                onName = { cardName = it },
                nextLabel = "Save",
                onNext = notListed,
                onBack = back,
                bank = knownBank.takeIf { !asksBank && row.issuer != null },
                onBank = { knownBank = it },
            )
            MappingStage.Bank -> BankPickStep(
                row.banks,
                title = "Which card is this?",
                supporting = "Which bank is it from?",
                onPick = { picked ->
                    bankId = picked.issuerId
                    val ids = picked.cards.mapTo(HashSet()) { it.productId }
                    // None of its cards are of this kind: straight to the name.
                    stage = if (row.mappingOptions.any { it.productId in ids }) MappingStage.Pick else MappingStage.Describe
                },
                onNotHere = { typed ->
                    if (typed.isNotEmpty()) bankName = typed
                    bankId = null
                    stage = MappingStage.BankName
                },
                about = { DetectedCard(row, null) },
                onHide = hide,
            )
            MappingStage.BankName -> BankNameStep(
                title = "Which card is this?",
                supporting = "Which bank is it from?",
                name = bankName,
                onName = { bankName = it },
                onNext = {
                    focusManager.clearFocus()
                    stage = MappingStage.Describe
                },
                onBack = back.takeIf { first != MappingStage.BankName },
                about = { DetectedCard(row, null) },
                onHide = hide.takeIf { first == MappingStage.BankName },
            )
            MappingStage.Reveal -> {
                val chosen = done
                CardReveal(
                    row.last4,
                    row.id,
                    when {
                        chosen != null -> row.mappingOptions.firstOrNull { it.productId == chosen }?.name ?: row.title
                        row.nicknamed -> row.title
                        else -> Format.describedCardName(saidBank ?: revealedBank(row, knownBank), cardName, row.kind)
                    },
                    remember(perks, chosen) { chosen?.let { perks?.of(it) }.orEmpty() },
                    onDone = { finish() },
                    tracked = chosen == null || perks?.byNameOnly(chosen) != false,
                )
            }
        }
    }
}

/** The bank the user named instead of the one [row] has: one on the list when its name is, else as typed. Null when they left it. */
private fun otherBank(row: InstrumentRow, name: String): BankRef? {
    val said = name.trim()
    if (row.issuer == null || said.isEmpty() || said.equals(row.issuer, ignoreCase = true)) return null
    return row.banks.firstOrNull { namesBank(said, listOf(it.name, it.fullName)) }?.let { BankRef.Listed(it.issuerId) } ?: BankRef.Typed(said)
}

/** The bank's name as the card will show it after "My card isn't listed". */
private fun revealedBank(row: InstrumentRow, name: String): String? = when (val other = otherBank(row, name)) {
    null -> row.issuer
    is BankRef.Typed -> other.name
    is BankRef.Listed -> row.banks.first { it.issuerId == other.issuerId }.name
}

@Composable
private fun MappingPicker(
    row: InstrumentRow,
    options: List<ProductOption>,
    /** The bank the first group is from. */
    bank: String?,
    catalogReady: Boolean,
    initialSelection: String?,
    initialQuery: String,
    onUse: (String) -> Unit,
    onHide: (() -> Unit)?,
    onBack: (() -> Unit)?,
    onNotListed: () -> Unit,
) {
    var selected by rememberSaveable(row.id.value) { mutableStateOf(initialSelection) }
    // What the sheet opened with: a message read meanwhile can change the row, never what is picked in front of the user.
    val opened by rememberSaveable(row.id.value) { mutableStateOf(initialSelection) }
    var query by rememberSaveable(row.id.value) { mutableStateOf(initialQuery) }
    var searchFocused by remember { mutableStateOf(false) }
    val list = rememberLazyListState()
    // A new search starts at the top; the position is otherwise kept, also across rotation.
    var listQuery by rememberSaveable(row.id.value) { mutableStateOf(initialQuery) }
    LaunchedEffect(query) {
        if (query != listQuery) {
            listQuery = query
            list.scrollToItem(0)
        }
    }
    val filtered by remember(options) { derivedStateOf { searchCards(options, query) } }
    val sameIssuer = remember(filtered) { filtered.filter { it.sameIssuer } }
    val others = remember(filtered) { filtered.filterNot { it.sameIssuer } }
    val kindWord = if (row.kind == InstrumentKind.DEBIT_CARD) "debit" else "credit"
    val searchable = options.size > SEARCH_THRESHOLD
    val selectedName = remember(selected, options) { options.firstOrNull { it.productId == selected }?.name }

    val online = LocalOnline.current
    PickerSheetContent(
        title = "Which card is this?",
        // With large text the suggested bank needs the room, or the first of its cards starts out of view.
        supporting = if (options.isEmpty() || (row.fromBankMessages && isTight())) null else "Pick the name printed on your card.",
        holdHeight = searchable && (searchFocused || query.isNotEmpty()),
        listState = list,
        about = { DetectedCard(row, selectedName) },
        header = if (!searchable) null else ({
            SearchField(
                query,
                { query = it },
                placeholder = "Search $kindWord cards",
                modifier = Modifier.onFocusChanged { searchFocused = it.hasFocus },
            )
        }),
        footer = { StepRow(NOT_MY_CARD, onClick = onNotListed) },
        actions = {
            if (options.isNotEmpty()) {
                PrimaryButton(
                    "This is my card",
                    onClick = { selected?.let(onUse) },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = selected != null && selected != row.productId,
                )
            }
            onHide?.let { HideAction(it) }
            onBack?.let { TextAction("Back", it, Modifier.fillMaxWidth(), tone = Tone.Neutral) }
        },
    ) {
        // The bank its messages come from, before everything else; it steps aside while a search shows none of its cards.
        val suggested = row.issuer?.takeIf { row.fromBankMessages && (query.isBlank() || sameIssuer.isNotEmpty()) }
        if (suggested != null) {
            item(key = "suggested-bank", contentType = "suggested-bank") {
                val picked = row.suggestedProduct != null && row.suggestedProduct == opened
                SuggestedBank(Format.fromBankMessages(suggested), Format.suggestedBank(kindWord, options.count { it.sameIssuer }, picked, catalogReady), reflowItem())
            }
        }
        when {
            !catalogReady && !online -> item(key = "no-catalog", contentType = "notice") {
                Notice(Format.noCardList(online = false), reflowItem())
            }
            options.isEmpty() && suggested == null -> item(key = "no-options", contentType = "notice") {
                Notice("We don't have any $kindWord cards to pick from yet.", reflowItem())
            }
            filtered.isEmpty() && options.isNotEmpty() -> item(key = "no-match", contentType = "notice") {
                Notice("We couldn't find “${query.trim()}”. Try fewer letters, or add your card below.", reflowItem())
            }
        }
        if (sameIssuer.isNotEmpty()) {
            if (suggested == null) pickerGroupLabel("same", bank?.let { "From $it" } ?: "Suggested")
            items(sameIssuer, key = { it.productId }, contentType = { "choice" }) { o ->
                ChoiceRow(o.name, selected == o.productId, onClick = { selected = o.productId }, reflowItem(), supporting = o.shortDetail)
            }
        }
        if (others.isNotEmpty()) {
            pickerGroupLabel("others", if (sameIssuer.isEmpty() && suggested == null) "${kindWord.replaceFirstChar { it.uppercase() }} cards" else "Cards from other banks")
            items(others, key = { it.productId }, contentType = { "choice" }) { o ->
                ChoiceRow(o.name, selected == o.productId, onClick = { selected = o.productId }, reflowItem(), supporting = o.detail)
            }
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

/**
 * The card being identified, as an object: its face and its name. Once a product is picked the name cross-fades to
 * that product, so the choice reads as "this card is a Pulse UPI" before it is confirmed.
 */
@Composable
private fun DetectedCard(row: InstrumentRow, selectedName: String?) {
    Row(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}, verticalAlignment = Alignment.CenterVertically) {
        CardFace(row.last4, row.id, width = 64.dp)
        Spacer(Modifier.width(Spacing.md))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Spacing.xxs)) {
            ContentSwap(targetState = selectedName ?: row.title, label = "detectedName") { name ->
                Text(name, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            (row.foundCaption ?: row.senderCaption)?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = CcTheme.colors.inkFaint) }
        }
    }
}
