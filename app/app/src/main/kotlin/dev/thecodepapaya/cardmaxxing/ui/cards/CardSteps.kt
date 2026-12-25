package dev.thecodepapaya.cardmaxxing.ui.cards

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import dev.thecodepapaya.cardmaxxing.core.model.Paise
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentKind
import dev.thecodepapaya.cardmaxxing.core.model.catalog.Network
import dev.thecodepapaya.cardmaxxing.theme.CcTheme
import dev.thecodepapaya.cardmaxxing.theme.Motion
import dev.thecodepapaya.cardmaxxing.theme.Spacing
import dev.thecodepapaya.cardmaxxing.ui.design.CcIcons
import dev.thecodepapaya.cardmaxxing.ui.design.IconTile
import dev.thecodepapaya.cardmaxxing.ui.design.ListRow
import dev.thecodepapaya.cardmaxxing.ui.design.LocalSheetClose
import dev.thecodepapaya.cardmaxxing.ui.design.PickerSheetContent
import dev.thecodepapaya.cardmaxxing.ui.design.PrimaryButton
import dev.thecodepapaya.cardmaxxing.ui.design.SearchField
import dev.thecodepapaya.cardmaxxing.ui.design.SegmentedControl
import dev.thecodepapaya.cardmaxxing.ui.design.SelectChip
import dev.thecodepapaya.cardmaxxing.ui.design.SheetContent
import dev.thecodepapaya.cardmaxxing.ui.design.TextAction
import dev.thecodepapaya.cardmaxxing.ui.design.Tone
import dev.thecodepapaya.cardmaxxing.ui.design.pickerGroupLabel
import dev.thecodepapaya.cardmaxxing.ui.design.reflowItem
import dev.thecodepapaya.cardmaxxing.ui.format.Format
import java.text.Normalizer
import java.util.Locale
import kotlinx.coroutines.delay

// The steps "Add a card" and "Which card is this?" share (ui-design.md "All banks"): every bank the app knows, and what
// to say of a card the list does not have. Each works with no list of cards at all.

/** Show a search field once a list is longer than this; short lists read faster without one. */
internal const val SEARCH_THRESHOLD = 6

/** A row that moves on to the next step, so it carries a chevron and not a radio mark. */
@Composable
internal fun StepRow(title: String, onClick: () -> Unit, modifier: Modifier = Modifier, supporting: String? = null) {
    ListRow(
        title,
        modifier.clip(MaterialTheme.shapes.medium),
        supporting = supporting,
        onClick = onClick,
        contentPadding = PaddingValues(horizontal = Spacing.sm, vertical = Spacing.md),
    )
}

/** One plain sentence in a picker's list, where rows would be: nothing matched, or there is nothing to pick from yet. */
@Composable
internal fun Notice(text: String, modifier: Modifier = Modifier) {
    Row(
        modifier.fillMaxWidth().padding(horizontal = Spacing.sm, vertical = Spacing.md).semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
        horizontalArrangement = Arrangement.spacedBy(Spacing.md),
        verticalAlignment = Alignment.Top,
    ) {
        IconTile(CcIcons.Info)
        Column(Modifier.weight(1f).padding(top = Spacing.xxs)) {
            Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

private val MARKS = Regex("\\p{Mn}+")
private val SPACES = Regex("\\s+")

/** [text] as a search compares it: small letters, without accents. */
internal fun searchable(text: String): String = Normalizer.normalize(text, Normalizer.Form.NFD).replace(MARKS, "").lowercase(Locale.ROOT)

/** The words of a search; each may be part of a word, in any order ("harbor lake" finds "Lakeshore Harbor Credit"). */
private fun wordsOf(query: String): List<String> = searchable(query).split(SPACES).filter { it.isNotEmpty() }

/** The banks whose short and full name hold every word typed; all of them for an empty search. */
internal fun searchBanks(banks: List<AddCardBank>, query: String): List<AddCardBank> {
    val words = wordsOf(query)
    return if (words.isEmpty()) banks else banks.filter { b -> words.all { it in b.searchText } }
}

/** The cards whose name, bank and facts hold every word typed; all of them for an empty search. */
internal fun searchCards(cards: List<ProductOption>, query: String): List<ProductOption> {
    val words = wordsOf(query)
    return if (words.isEmpty()) cards else cards.filter { c -> words.all { it in c.searchText } }
}

/**
 * "Which bank is it from?": every bank the app knows, A to Z. The search looks through the banks and their cards, and a
 * card found there is picked directly ([onPickCard]). [suggested] comes first: the bank the card's messages are from.
 * [cardFits] says which cards a search may find. [note] is one line that stays under the list. [about] is what the
 * question is about, above the search; [onHide] offers "Not my card, hide it".
 */
@Composable
internal fun BankPickStep(
    banks: List<AddCardBank>,
    title: String,
    onPick: (AddCardBank) -> Unit,
    onPickCard: (AddCardBank, ProductOption) -> Unit,
    modifier: Modifier = Modifier,
    suggested: AddCardBank? = null,
    cardFits: (ProductOption) -> Boolean = { true },
    note: String? = null,
    onBack: (() -> Unit)? = null,
    initialQuery: String = "",
    listState: LazyListState = rememberLazyListState(),
    about: (@Composable () -> Unit)? = null,
    onHide: (() -> Unit)? = null,
) {
    var query by rememberSaveable { mutableStateOf(initialQuery) }
    var listQuery by rememberSaveable { mutableStateOf(initialQuery) }
    var focused by remember { mutableStateOf(false) }
    val searchable = banks.size > SEARCH_THRESHOLD || banks.sumOf { it.cards.size } > SEARCH_THRESHOLD
    val shown = remember(banks, query, suggested) { searchBanks(banks, query).sortedBy { it.issuerId != suggested?.issuerId } }
    val cards = remember(banks, query) {
        if (query.isBlank()) emptyList() else banks.flatMap { b -> searchCards(b.cards, query).filter(cardFits).map { b to it } }
    }
    // A new search starts at the top; the position is otherwise kept, also across rotation.
    LaunchedEffect(query) {
        if (query != listQuery) {
            listQuery = query
            listState.scrollToItem(0)
        }
    }
    PickerSheetContent(
        title = title,
        modifier = modifier,
        supporting = "Which bank is it from?",
        holdHeight = searchable && (focused || query.isNotEmpty()),
        listState = listState,
        about = about,
        header = if (!searchable) null else ({
            SearchField(query, { query = it }, placeholder = "Search banks and cards", modifier = Modifier.onFocusChanged { focused = it.hasFocus })
        }),
        actions = if (note == null && onBack == null && onHide == null) null else ({
            note?.let { StepNote(it) }
            onHide?.let { HideAction(it) }
            onBack?.let { TextAction("Back", it, Modifier.fillMaxWidth(), tone = Tone.Neutral) }
        }),
    ) {
        if (banks.isEmpty()) {
            item(key = "no-banks", contentType = "notice") { Notice("We don't have any banks to show yet.", reflowItem()) }
        } else if (shown.isEmpty() && cards.isEmpty()) {
            item(key = "no-match", contentType = "notice") { Notice(noMatch(query), reflowItem()) }
        }
        if (shown.isNotEmpty() && cards.isNotEmpty()) pickerGroupLabel("banks", "Banks")
        items(shown, key = { "b-${it.issuerId}" }, contentType = { "choice" }) { b ->
            StepRow(b.name, onClick = { onPick(b) }, reflowItem(), supporting = "Sends this card's messages".takeIf { b.issuerId == suggested?.issuerId })
        }
        if (cards.isNotEmpty()) {
            pickerGroupLabel("cards", "Cards")
            items(cards, key = { (_, c) -> "c-${c.productId}" }, contentType = { "choice" }) { (b, c) ->
                StepRow(c.name, onClick = { onPickCard(b, c) }, reflowItem(), supporting = c.bankAndFacts)
            }
        }
    }
}

/** What a search that found nothing says. */
internal fun noMatch(query: String): String = "We couldn't find “${query.trim()}”. Try fewer letters."

/** "Not my card, hide it", on the first step of "Which card is this?", whichever that is. */
@Composable
internal fun HideAction(onHide: () -> Unit) = TextAction("Not my card, hide it", onHide, Modifier.fillMaxWidth(), tone = Tone.Neutral)

/** One quiet line under a step's list or fields. */
@Composable
internal fun StepNote(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier.fillMaxWidth(), style = MaterialTheme.typography.bodySmall, color = CcTheme.colors.inkFaint)
}

/**
 * A card the list does not have: "Name on the card" (optional), "Credit card" or "Debit card" (required, nothing chosen
 * to start with) and the network (optional; a second tap takes the choice back). [kindMissing] says the kind was asked
 * for and not given.
 */
@Composable
internal fun DescribeCardStep(
    title: String,
    supporting: String?,
    name: String,
    onName: (String) -> Unit,
    kind: InstrumentKind?,
    onKind: (InstrumentKind) -> Unit,
    kindMissing: Boolean,
    network: Network?,
    onNetwork: (Network?) -> Unit,
    onNext: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    SheetContent(
        title = title,
        modifier = modifier,
        supporting = supporting,
        actions = {
            PrimaryButton("Next", onNext, Modifier.fillMaxWidth())
            TextAction("Back", onBack, Modifier.fillMaxWidth(), tone = Tone.Neutral)
        },
    ) {
        // With more to answer below, Done only puts the keyboard away.
        CardNameField(name, onName)
        Column(verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
            SegmentedControl(
                options = CARD_KINDS.map { it.second },
                selectedIndex = CARD_KINDS.indexOfFirst { it.first == kind },
                onSelect = { onKind(CARD_KINDS[it].first) },
                description = "Kind of card",
            )
            if (kindMissing && kind == null) {
                Text(
                    "Choose credit card or debit card",
                    Modifier.padding(horizontal = Spacing.lg).semantics { liveRegion = LiveRegionMode.Polite },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }
        NetworkChoice(network, onNetwork)
    }
}

// The fields "Add a card" and "Card details" share, so each is worded and checked one way.

/** "Name on the card": optional, one line. [onDone] is the keyboard's Done; null only puts the keyboard away. */
@Composable
internal fun CardNameField(name: String, onName: (String) -> Unit, modifier: Modifier = Modifier, imeAction: ImeAction = ImeAction.Done, onDone: (() -> Unit)? = null) {
    OutlinedTextField(
        value = name,
        onValueChange = { onName(typedNameInput(it)) },
        singleLine = true,
        label = { Text("Name on the card") },
        supportingText = { Text("Optional. As printed, for example Summit") },
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words, imeAction = imeAction),
        keyboardActions = KeyboardActions(onDone = { if (onDone != null) onDone() else defaultKeyboardAction(ImeAction.Done) }),
        shape = MaterialTheme.shapes.medium,
        modifier = modifier.fillMaxWidth(),
    )
}

/** "Network": optional chips, in the list's own order and words. A second tap on the chosen one takes it back. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun NetworkChoice(network: Network?, onNetwork: (Network?) -> Unit, modifier: Modifier = Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(Spacing.xxs)) {
        Text("Network", Modifier.semantics { heading() }, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        // Wraps at large font sizes.
        FlowRow(horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            Network.entries.forEach { n -> SelectChip(Format.network(n), selected = network == n, onClick = { onNetwork(if (network == n) null else n) }) }
        }
    }
}

/** The most digits a credit limit in whole rupees can have: up to ₹99,99,99,999. */
internal const val MAX_LIMIT_DIGITS = 9

/** A credit limit as it is typed: digits only, no leading zero, at most [MAX_LIMIT_DIGITS]. */
internal fun creditLimitInput(raw: String): String = raw.filter { it in '0'..'9' }.trimStart('0').take(MAX_LIMIT_DIGITS)

/** "Credit limit", in whole rupees, optional: [rupees] is the digits typed ([creditLimitInput]). */
@Composable
internal fun CreditLimitField(rupees: String, onRupees: (String) -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, onDone: (() -> Unit)? = null) {
    OutlinedTextField(
        value = rupees,
        onValueChange = { onRupees(creditLimitInput(it)) },
        singleLine = true,
        enabled = enabled,
        label = { Text("Credit limit") },
        prefix = { Text("₹") },
        // The same figure with its commas, which a number being typed does not have.
        supportingText = rupees.toLongOrNull()?.takeIf { it >= 1000 }?.let { r -> { Text(Format.money(Paise(r * 100))) } },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { if (onDone != null) onDone() else defaultKeyboardAction(ImeAction.Done) }),
        shape = MaterialTheme.shapes.medium,
        textStyle = CcTheme.numbers.row,
        modifier = modifier.fillMaxWidth(),
    )
}

/** Puts the cursor in a step's one field once the sheet has settled; not when the step is drawn in place for a preview. */
@Composable
internal fun Modifier.focusWhenOpen(): Modifier {
    val focus = remember { FocusRequester() }
    val modal = LocalSheetClose.current != null
    LaunchedEffect(modal) {
        if (modal) {
            delay(Motion.MEDIUM.toLong())
            focus.requestFocus()
        }
    }
    return focusRequester(focus)
}

private val CARD_KINDS = listOf(InstrumentKind.CREDIT_CARD to "Credit card", InstrumentKind.DEBIT_CARD to "Debit card")
