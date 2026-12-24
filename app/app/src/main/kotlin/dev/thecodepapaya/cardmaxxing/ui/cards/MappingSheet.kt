package dev.thecodepapaya.cardmaxxing.ui.cards

import dev.thecodepapaya.cardmaxxing.ui.format.Format
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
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
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalFocusManager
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
import dev.thecodepapaya.cardmaxxing.ui.design.pickerGroupLabel
import dev.thecodepapaya.cardmaxxing.ui.design.rememberHaptics
import dev.thecodepapaya.cardmaxxing.ui.design.reflowItem
import dev.thecodepapaya.cardmaxxing.ui.source.BankRef

/**
 * "Which card is this?" for a card found in messages, one whose earlier choice was wrong, or one the list may now have.
 * A choice is confirmed with the button, never on first tap, so a mis-tap in a long list costs nothing; the sheet then
 * shows the card and what it gives ([CardReveal]). The last row is always "My card isn't listed", so there is an answer
 * with no cards to pick from and with no list of cards at all. "Not my card" hides it instead: that is for a card that is
 * not the user's, never the way out for one that is not listed.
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
            shown, catalogReady, onConfirm, onHide, onDone = onDismiss, initialSelection = shown.productId, perks = perks,
            onUnlisted = onUnlisted, onNoneOfThese = onNoneOfThese,
        )
    }
}

/** Where "Which card is this?" is, after the list itself. */
enum class MappingStage {
    Pick,

    /** "My card isn't listed": the name on the card. */
    Describe,

    /** "Which bank is it from?", asked only when nobody has said. */
    Bank,
    BankName,

    /** The card, and what it gives. */
    Reveal,
}

/**
 * The inside of [MappingSheet]: a [PickerSheetContent] that cross-fades into [CardReveal] once the card is answered for.
 * Also rendered on its own by previews and screenshots ([initialSelection], [initialQuery], [initialDone],
 * [initialStage]). While the search field has focus or text the sheet holds its full height, so it does not shrink and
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
    initialSelection: String? = null,
    initialQuery: String = "",
    initialDone: String? = null,
    perks: CardPerks? = null,
    onUnlisted: (UnlistedAnswer) -> Unit = {},
    onNoneOfThese: () -> Unit = {},
    initialStage: MappingStage? = null,
) {
    var stage by rememberSaveable(row.id.value) { mutableStateOf(initialStage ?: if (initialDone != null) MappingStage.Reveal else MappingStage.Pick) }
    /** The card picked from the list; null on [MappingStage.Reveal] when the card is not listed. */
    var done by rememberSaveable(row.id.value) { mutableStateOf(initialDone) }
    var cardName by rememberSaveable(row.id.value) { mutableStateOf(row.cardName.orEmpty()) }
    var bankName by rememberSaveable(row.id.value) { mutableStateOf("") }
    /** The bank as it will be shown, once the user has said it. */
    var saidBank by rememberSaveable(row.id.value) { mutableStateOf<String?>(null) }
    val haptics = rememberHaptics()
    val focusManager = LocalFocusManager.current
    val sheetClose = LocalSheetClose.current
    val finish by rememberUpdatedState { sheetClose?.invoke() ?: onDone() }
    val notListed: (BankRef?, String?) -> Unit = { bank, shownBank ->
        haptics.confirm()
        focusManager.clearFocus()
        onUnlisted(UnlistedAnswer(cardName.trim().takeIf { it.isNotEmpty() }, bank))
        saidBank = shownBank
        done = null
        stage = MappingStage.Reveal
    }
    val back: () -> Unit = {
        stage = when (stage) {
            MappingStage.BankName -> if (row.banks.isEmpty()) MappingStage.Describe else MappingStage.Bank
            MappingStage.Bank -> MappingStage.Describe
            else -> MappingStage.Pick
        }
    }
    BackHandler(enabled = stage != MappingStage.Pick && stage != MappingStage.Reveal, onBack = back)

    ContentSwap(targetState = stage, modifier, label = "mapping") { shown ->
        when (shown) {
            MappingStage.Pick -> MappingPicker(
                row,
                catalogReady,
                initialSelection,
                initialQuery,
                onUse = { productId ->
                    haptics.confirm()
                    onConfirm(productId)
                    done = productId
                    stage = MappingStage.Reveal
                },
                onHide = {
                    haptics.confirm()
                    onHide()
                    finish()
                },
                onNotListed = {
                    // Said before: there is nothing more to ask, only to remember that these were not it either.
                    if (row.unlisted) {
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
                nextLabel = if (row.askBank) "Next" else "Save",
                onNext = {
                    if (row.askBank) {
                        focusManager.clearFocus()
                        stage = if (row.banks.isEmpty()) MappingStage.BankName else MappingStage.Bank
                    } else {
                        notListed(null, null)
                    }
                },
                onBack = back,
            )
            MappingStage.Bank -> BankPickStep(
                row.banks,
                title = "Which bank is it from?",
                supporting = null,
                onPick = { notListed(BankRef.Listed(it.issuerId), it.name) },
                onNotHere = { typed ->
                    if (typed.isNotEmpty()) bankName = typed
                    stage = MappingStage.BankName
                },
                onBack = back,
            )
            MappingStage.BankName -> BankNameStep(
                title = "Which bank is it from?",
                supporting = null,
                name = bankName,
                onName = { bankName = it },
                onNext = { notListed(BankRef.Typed(bankName.trim()), bankName.trim()) },
                nextLabel = "Save",
                onBack = back,
            )
            MappingStage.Reveal -> {
                val chosen = done
                CardReveal(
                    row.last4,
                    row.id,
                    when {
                        chosen != null -> row.mappingOptions.firstOrNull { it.productId == chosen }?.name ?: row.title
                        row.nicknamed -> row.title
                        else -> Format.describedCardName(saidBank ?: row.issuer, cardName, row.kind)
                    },
                    remember(perks, chosen) { chosen?.let { perks?.of(it) }.orEmpty() },
                    onDone = { finish() },
                    tracked = chosen == null || perks?.byNameOnly(chosen) != false,
                )
            }
        }
    }
}

@Composable
private fun MappingPicker(
    row: InstrumentRow,
    catalogReady: Boolean,
    initialSelection: String?,
    initialQuery: String,
    onUse: (String) -> Unit,
    onHide: () -> Unit,
    onNotListed: () -> Unit,
) {
    var selected by rememberSaveable(row.id.value) { mutableStateOf(initialSelection) }
    var query by rememberSaveable(row.id.value) { mutableStateOf(initialQuery) }
    var searchFocused by remember { mutableStateOf(false) }
    val options = row.mappingOptions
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

    PickerSheetContent(
        title = "Which card is this?",
        supporting = if (options.isEmpty()) null else "Pick the name printed on your card.",
        holdHeight = searchable && (searchFocused || query.isNotEmpty()),
        listState = list,
        header = {
            Spacer(Modifier.height(Spacing.xs))
            DetectedCard(row, selectedName)
            if (searchable) {
                Spacer(Modifier.height(Spacing.sm))
                SearchField(
                    query,
                    { query = it },
                    placeholder = "Search $kindWord cards",
                    modifier = Modifier.onFocusChanged { searchFocused = it.hasFocus },
                )
            }
        },
        actions = {
            if (options.isNotEmpty()) {
                PrimaryButton(
                    "This is my card",
                    onClick = { selected?.let(onUse) },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = selected != null && selected != row.productId,
                )
            }
            TextAction("Not my card, hide it", onHide, tone = Tone.Neutral)
        },
    ) {
        when {
            !catalogReady -> item(key = "no-catalog", contentType = "notice") {
                Notice(Format.NO_CARD_LIST, reflowItem())
            }
            options.isEmpty() -> item(key = "no-options", contentType = "notice") {
                Notice("We don't have any $kindWord cards to pick from yet.", reflowItem())
            }
            filtered.isEmpty() -> item(key = "no-match", contentType = "notice") {
                Notice("We couldn't find “${query.trim()}”. Try the bank's name, or fewer letters.", reflowItem())
            }
        }
        if (sameIssuer.isNotEmpty()) {
            pickerGroupLabel("same", row.issuer?.let { "From $it" } ?: "Suggested")
            items(sameIssuer, key = { it.productId }, contentType = { "choice" }) { o ->
                ChoiceRow(o.name, selected == o.productId, onClick = { selected = o.productId }, reflowItem(), supporting = o.shortDetail)
            }
        }
        if (others.isNotEmpty()) {
            pickerGroupLabel("others", if (sameIssuer.isEmpty()) "${kindWord.replaceFirstChar { it.uppercase() }} cards" else "Cards from other banks")
            items(others, key = { it.productId }, contentType = { "choice" }) { o ->
                ChoiceRow(o.name, selected == o.productId, onClick = { selected = o.productId }, reflowItem(), supporting = o.detail)
            }
        }
        // Always the last row, whatever the list holds: the way out for a card that is not on it.
        item(key = "row-not-listed", contentType = "step") { StepRow(NOT_MY_CARD, onClick = onNotListed, reflowItem()) }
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
            (row.senderCaption ?: row.foundCaption)?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = CcTheme.colors.inkFaint) }
        }
    }
}
