package dev.thecodepapaya.cardmaxxing.ui.cards

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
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
import dev.thecodepapaya.cardmaxxing.ui.design.reflowItem
import dev.thecodepapaya.cardmaxxing.ui.design.rememberHaptics
import dev.thecodepapaya.cardmaxxing.ui.format.Format
import kotlinx.coroutines.delay

// The steps "Add a card" and "Which card is this?" share (ui-design.md): which bank, a bank that is not on the list,
// and a card that is not on the list. Each works with no list of cards at all.

/** Show a search field once a list is longer than this; short lists read faster without one. */
internal const val SEARCH_THRESHOLD = 6

internal const val NOT_MY_BANK = "My bank isn't here"
internal const val NOT_MY_CARD = "My card isn't listed"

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

/** The banks whose short or full name holds what was typed; all of them for an empty search. */
internal fun searchBanks(banks: List<AddCardBank>, query: String): List<AddCardBank> {
    val q = query.trim()
    return if (q.isEmpty()) banks else banks.filter { it.name.contains(q, ignoreCase = true) || it.fullName.contains(q, ignoreCase = true) }
}

/** The cards whose name or facts hold what was typed; all of them for an empty search. */
internal fun searchCards(cards: List<ProductOption>, query: String): List<ProductOption> {
    val q = query.trim()
    return if (q.isEmpty()) cards else cards.filter { it.name.contains(q, ignoreCase = true) || it.detail.contains(q, ignoreCase = true) }
}

/**
 * "Which bank is it from?": every bank on the list, A to Z, with a search once there are more than [SEARCH_THRESHOLD].
 * "My bank isn't here" is always in view under the list; after a search that found nothing it carries what was typed on
 * to [onNotHere], so the name is not typed twice. [note] is one line that stays under it. [about] is what the question is
 * about, above the search; [onHide] offers "Not my card, hide it".
 */
@Composable
internal fun BankPickStep(
    banks: List<AddCardBank>,
    title: String,
    supporting: String?,
    onPick: (AddCardBank) -> Unit,
    onNotHere: (typed: String) -> Unit,
    modifier: Modifier = Modifier,
    note: String? = null,
    onBack: (() -> Unit)? = null,
    initialQuery: String = "",
    about: (@Composable () -> Unit)? = null,
    onHide: (() -> Unit)? = null,
) {
    var query by rememberSaveable { mutableStateOf(initialQuery) }
    var listQuery by rememberSaveable { mutableStateOf(initialQuery) }
    var focused by remember { mutableStateOf(false) }
    val list = rememberLazyListState()
    val searchable = banks.size > SEARCH_THRESHOLD
    val shown = remember(banks, query) { searchBanks(banks, query) }
    // A new search starts at the top; the position is otherwise kept, also across rotation.
    LaunchedEffect(query) {
        if (query != listQuery) {
            listQuery = query
            list.scrollToItem(0)
        }
    }
    PickerSheetContent(
        title = title,
        modifier = modifier,
        supporting = supporting,
        holdHeight = searchable && (focused || query.isNotEmpty()),
        listState = list,
        about = about,
        header = if (!searchable) null else ({
            SearchField(query, { query = it }, placeholder = "Search banks", modifier = Modifier.onFocusChanged { focused = it.hasFocus })
        }),
        footer = { StepRow(NOT_MY_BANK, onClick = { onNotHere(if (shown.isEmpty()) typedNameInput(query.trim()) else "") }) },
        actions = if (note == null && onBack == null && onHide == null) null else ({
            note?.let { StepNote(it) }
            onHide?.let { HideAction(it) }
            onBack?.let { TextAction("Back", it, Modifier.fillMaxWidth(), tone = Tone.Neutral) }
        }),
    ) {
        if (shown.isEmpty() && banks.isNotEmpty()) {
            item(key = "no-match", contentType = "notice") { Notice("We couldn't find “${query.trim()}”. Check the spelling, or add your bank below.", reflowItem()) }
        }
        items(shown, key = { "b-${it.issuerId}" }, contentType = { "choice" }) { b -> StepRow(b.name, onClick = { onPick(b) }, reflowItem()) }
    }
}

/** "Not my card, hide it", on the first step of "Which card is this?", whichever that is. */
@Composable
internal fun HideAction(onHide: () -> Unit) = TextAction("Not my card, hide it", onHide, Modifier.fillMaxWidth(), tone = Tone.Neutral)

/** One quiet line under a step's list or fields. */
@Composable
internal fun StepNote(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier.fillMaxWidth(), style = MaterialTheme.typography.bodySmall, color = CcTheme.colors.inkFaint)
}

/**
 * "My bank isn't here": one field, "Bank name", and "Next". The name is required; a tap without one says so. With no
 * list of cards on the phone this is the whole of "Which bank is it from?". [about] and [onHide] as in [BankPickStep].
 */
@Composable
internal fun BankNameStep(
    title: String,
    supporting: String?,
    name: String,
    onName: (String) -> Unit,
    onNext: () -> Unit,
    modifier: Modifier = Modifier,
    note: String? = null,
    onBack: (() -> Unit)? = null,
    about: (@Composable () -> Unit)? = null,
    onHide: (() -> Unit)? = null,
) {
    var missing by rememberSaveable { mutableStateOf(false) }
    val haptics = rememberHaptics()
    val next = {
        if (name.isBlank()) {
            missing = true
            haptics.reject()
        } else onNext()
    }
    SheetContent(
        title = title,
        modifier = modifier,
        supporting = supporting,
        actions = {
            PrimaryButton("Next", next, Modifier.fillMaxWidth())
            onHide?.let { HideAction(it) }
            onBack?.let { TextAction("Back", it, Modifier.fillMaxWidth(), tone = Tone.Neutral) }
        },
    ) {
        about?.invoke()
        BankNameField(name, {
            onName(it)
            missing = false
        }, missing, Modifier.focusWhenOpen(), onNext = next)
        note?.let { StepNote(it) }
    }
}

/**
 * "My card isn't listed": "Name on the card" (optional) and, when [onKind] is given, "Credit card" or "Debit card"
 * (required, nothing chosen to start with) and the network (optional; a second tap takes the choice back).
 * [kindMissing] says the kind was asked for and not given. [bank] is the card's bank as far as the app knows, to put
 * right: the field is shown when it is not null, and is required.
 */
@Composable
internal fun DescribeCardStep(
    title: String,
    supporting: String?,
    name: String,
    onName: (String) -> Unit,
    nextLabel: String,
    onNext: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    kind: InstrumentKind? = null,
    onKind: ((InstrumentKind) -> Unit)? = null,
    kindMissing: Boolean = false,
    network: Network? = null,
    onNetwork: ((Network?) -> Unit)? = null,
    bank: String? = null,
    onBank: (String) -> Unit = {},
) {
    var bankMissing by rememberSaveable { mutableStateOf(false) }
    val haptics = rememberHaptics()
    val next = {
        if (bank != null && bank.isBlank()) {
            bankMissing = true
            haptics.reject()
        } else onNext()
    }
    SheetContent(
        title = title,
        modifier = modifier,
        supporting = supporting,
        actions = {
            PrimaryButton(nextLabel, next, Modifier.fillMaxWidth())
            TextAction("Back", onBack, Modifier.fillMaxWidth(), tone = Tone.Neutral)
        },
    ) {
        if (bank != null) {
            BankNameField(bank, {
                onBank(it)
                bankMissing = false
            }, bankMissing)
        }
        // With more to answer below, Done only puts the keyboard away.
        CardNameField(name, onName, onDone = if (onKind == null) next else null)
        if (onKind != null) {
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
        }
        if (onNetwork != null) NetworkChoice(network, onNetwork)
    }
}

// The fields "Add a card", "My card isn't listed" and "Card details" share, so each is worded and checked one way.

/** "Bank name": required, one line. [missing] says it was asked for and left empty. [onNext] is the keyboard's Next; null moves to the next field. */
@Composable
private fun BankNameField(name: String, onName: (String) -> Unit, missing: Boolean, modifier: Modifier = Modifier, onNext: (() -> Unit)? = null) {
    OutlinedTextField(
        value = name,
        onValueChange = { onName(typedNameInput(it)) },
        singleLine = true,
        label = { Text("Bank name") },
        isError = missing,
        supportingText = if (missing) ({ Text("Enter your bank's name", Modifier.semantics { liveRegion = LiveRegionMode.Polite }) }) else null,
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words, imeAction = ImeAction.Next),
        keyboardActions = KeyboardActions(onNext = { if (onNext != null) onNext() else defaultKeyboardAction(ImeAction.Next) }),
        shape = MaterialTheme.shapes.medium,
        modifier = modifier.fillMaxWidth(),
    )
}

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
