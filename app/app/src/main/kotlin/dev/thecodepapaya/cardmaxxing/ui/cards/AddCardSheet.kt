package dev.thecodepapaya.cardmaxxing.ui.cards

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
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
import androidx.compose.runtime.key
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
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentId
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentKind
import dev.thecodepapaya.cardmaxxing.core.model.IssuerKeys
import dev.thecodepapaya.cardmaxxing.core.model.Paise
import dev.thecodepapaya.cardmaxxing.core.model.catalog.Network
import dev.thecodepapaya.cardmaxxing.sms.StoreInstrumentResolver
import dev.thecodepapaya.cardmaxxing.theme.CcTheme
import dev.thecodepapaya.cardmaxxing.theme.Motion
import dev.thecodepapaya.cardmaxxing.theme.Sizes
import dev.thecodepapaya.cardmaxxing.theme.Spacing
import dev.thecodepapaya.cardmaxxing.ui.design.CardFace
import dev.thecodepapaya.cardmaxxing.ui.design.CcBottomSheet
import dev.thecodepapaya.cardmaxxing.ui.design.ContentSwap
import dev.thecodepapaya.cardmaxxing.ui.design.ListRow
import dev.thecodepapaya.cardmaxxing.ui.design.LocalSheetClose
import dev.thecodepapaya.cardmaxxing.ui.design.PickerSheetContent
import dev.thecodepapaya.cardmaxxing.ui.design.PrimaryButton
import dev.thecodepapaya.cardmaxxing.ui.design.SearchField
import dev.thecodepapaya.cardmaxxing.ui.design.SheetContent
import dev.thecodepapaya.cardmaxxing.ui.design.TextAction
import dev.thecodepapaya.cardmaxxing.ui.design.Tone
import dev.thecodepapaya.cardmaxxing.ui.design.reflowItem
import dev.thecodepapaya.cardmaxxing.ui.design.rememberHaptics
import dev.thecodepapaya.cardmaxxing.ui.format.Format
import dev.thecodepapaya.cardmaxxing.ui.source.AddCardSpec
import dev.thecodepapaya.cardmaxxing.ui.source.BankRef
import kotlinx.coroutines.delay

/**
 * Add a card by hand, any card of any bank: say the bank, say the card, type its last four digits, then see what it
 * gives. It needs no list of cards on the phone: a bank or a card the list does not have is typed in. [onAdd] saves the
 * card and [outcome] says how that went; [adding] is true while it is being saved, and [attempt] goes up with every try,
 * so the same refusal twice is still two answers. [onOpen] is for a card the phone already had. Compose it always;
 * [visible] opens it.
 */
@Composable
fun AddCardSheet(
    visible: Boolean,
    banks: List<AddCardBank>,
    onDismiss: () -> Unit,
    onAdd: (AddCardSpec) -> Unit,
    outcome: AddOutcome? = null,
    adding: Boolean = false,
    attempt: Int = 0,
    perks: CardPerks? = null,
    onOpen: (InstrumentId) -> Unit = {},
) {
    CcBottomSheet(visible = visible, onDismiss = onDismiss) {
        AddCardSheetContent(banks, onAdd, onDone = onDismiss, outcome = outcome, adding = adding, attempt = attempt, perks = perks, onOpen = onOpen)
    }
}

/** The steps of "Add a card", in the order they can come. */
enum class AddStep {
    /** "Which bank is it from?" With no banks to list it is drawn as [BankName]. */
    Bank,

    /** "My bank isn't here": the bank's name, typed. */
    BankName,

    /** "Which card is it?": the bank's cards, then "My card isn't listed". */
    Card,

    /** "My card isn't listed": the name on the card, credit or debit, the network. */
    Describe,
    Digits,

    /** Credit cards the list does not have: bill date and credit limit, both optional. */
    Details,

    /** The bill date, opened from [Details]. */
    BillDay,
}

private enum class Shown { Bank, BankName, Card, Describe, Digits, Details, BillDay, Done, Already }

private const val BANK_NOTE = "Bank accounts show up on their own from your bank's messages."

/**
 * The inside of [AddCardSheet]. A tap on a bank or a card moves on by itself; "Back", the button or the system gesture,
 * returns one step. The last four digits are asked for because they are what a bank message names the card by. It ends on
 * [CardReveal] once [outcome] says the card is in the list, or on "You already have this card"; a refusal is said where
 * the user can put it right. The wait for [outcome] survives rotation, so an answer that comes meanwhile is still shown.
 * The `initial…` parameters open a later step (previews and screenshots).
 */
@Composable
fun AddCardSheetContent(
    banks: List<AddCardBank>,
    onAdd: (AddCardSpec) -> Unit,
    modifier: Modifier = Modifier,
    onDone: () -> Unit = {},
    initialBank: String? = null,
    initialProduct: String? = null,
    initialDigits: String = "",
    outcome: AddOutcome? = null,
    adding: Boolean = false,
    attempt: Int = 0,
    perks: CardPerks? = null,
    onOpen: (InstrumentId) -> Unit = {},
    initialStep: AddStep? = null,
    initialBankName: String = "",
    initialCardName: String = "",
    initialKind: InstrumentKind? = null,
    initialNetwork: Network? = null,
    initialQuery: String = "",
) {
    var rawStep by rememberSaveable {
        mutableStateOf(initialStep ?: if (initialProduct != null) AddStep.Digits else if (initialBank != null) AddStep.Card else AddStep.Bank)
    }
    var bankId by rememberSaveable { mutableStateOf(initialBank) }
    var bankName by rememberSaveable { mutableStateOf(initialBankName) }
    var productId by rememberSaveable { mutableStateOf(initialProduct) }
    var cardName by rememberSaveable { mutableStateOf(initialCardName) }
    var kind by rememberSaveable { mutableStateOf(initialKind) }
    var kindMissing by rememberSaveable { mutableStateOf(false) }
    var network by rememberSaveable { mutableStateOf(initialNetwork) }
    var digits by rememberSaveable { mutableStateOf(initialDigits) }
    var billDay by rememberSaveable { mutableStateOf<Int?>(null) }
    var limit by rememberSaveable { mutableStateOf("") }
    /** Done was pressed with too few digits. */
    var incomplete by rememberSaveable { mutableStateOf(false) }
    /** The card is being saved and its [outcome] not shown yet: a second tap must not add it again. */
    var saving by rememberSaveable { mutableStateOf(false) }
    /** Why the last try was refused, until the user changes something. */
    var refused by rememberSaveable { mutableStateOf<String?>(null) }
    /** The card in the list, once it is there; kept here so the last step survives what the caller does next. */
    var addedId by rememberSaveable { mutableStateOf((outcome as? AddOutcome.Added)?.id?.value) }
    /** The card the phone already had: its id, name and digits. */
    var already by rememberSaveable { mutableStateOf((outcome as? AddOutcome.Already)?.let { listOf(it.id.value, it.name, it.last4) }) }
    val haptics = rememberHaptics()
    val focusManager = LocalFocusManager.current
    val sheetClose = LocalSheetClose.current

    val bank = banks.firstOrNull { it.issuerId == bankId }
    val card = bank?.cards?.firstOrNull { it.productId == productId }
    // The bank was typed, not picked. Its card can only be described.
    val typedBank = bankId == null
    val step = when {
        already != null -> Shown.Already
        addedId != null -> Shown.Done
        // The list of cards changed under an open sheet and no longer has what was picked: start again.
        (!typedBank && bank == null) || (productId != null && card == null) -> if (banks.isEmpty()) Shown.BankName else Shown.Bank
        rawStep == AddStep.Bank && banks.isEmpty() -> Shown.BankName
        else -> Shown.valueOf(rawStep.name)
    }
    val issuerKey = bank?.issuerId ?: IssuerKeys.forTypedBank(bankName)
    val cardKind = card?.kind ?: kind
    val name = card?.name ?: describedName(bank?.name ?: bankName, cardName, cardKind ?: InstrumentKind.CREDIT_CARD)
    // What the last steps showed, so a step that is fading out keeps its words.
    val held = remember { arrayOfNulls<String>(1) }
    if (step != Shown.Bank && step != Shown.BankName) held[0] = name
    val bankList = rememberLazyListState()
    val cardList = key(bankId) { rememberLazyListState() }
    val wantsDetails = card == null && kind == InstrumentKind.CREDIT_CARD

    val back: () -> Unit = {
        refused = null
        when (step) {
            Shown.BankName -> rawStep = AddStep.Bank
            Shown.Card -> {
                bankId = null
                rawStep = AddStep.Bank
            }
            Shown.Describe -> rawStep = if (typedBank) AddStep.BankName else AddStep.Card
            Shown.Digits -> {
                incomplete = false
                rawStep = if (productId != null) AddStep.Card else AddStep.Describe
                productId = null
            }
            Shown.Details -> rawStep = AddStep.Digits
            Shown.BillDay -> rawStep = AddStep.Details
            else -> Unit
        }
    }
    val canGoBack = when (step) {
        Shown.Bank, Shown.Done, Shown.Already -> false
        Shown.BankName -> banks.isNotEmpty()
        else -> true
    }
    LaunchedEffect(outcome, adding, attempt) {
        if (!saving) return@LaunchedEffect
        if (outcome == null) {
            // Restored after the app was closed while saving: no answer is coming, so let the user try again.
            if (!adding) saving = false
            return@LaunchedEffect
        }
        saving = false
        when (outcome) {
            is AddOutcome.Added -> {
                haptics.confirm()
                focusManager.clearFocus()
                addedId = outcome.id.value
            }
            is AddOutcome.Already -> {
                focusManager.clearFocus()
                already = listOf(outcome.id.value, outcome.name, outcome.last4)
            }
            is AddOutcome.Refused -> {
                haptics.reject()
                refused = outcome.reason
            }
        }
    }
    val save: (withDetails: Boolean) -> Unit = { withDetails ->
        val spec = when {
            card != null -> AddCardSpec.Listed(card.productId, digits)
            kind != null -> AddCardSpec.Unlisted(
                bank = bank?.let { BankRef.Listed(it.issuerId) } ?: BankRef.Typed(bankName.trim()),
                kind = kind!!,
                last4 = digits,
                cardName = cardName.trim().takeIf { it.isNotEmpty() },
                network = network,
                statementDay = billDay.takeIf { withDetails && wantsDetails },
                creditLimit = limit.toLongOrNull()?.takeIf { withDetails && wantsDetails && it > 0 }?.let { Paise(it * 100) },
            )
            else -> null
        }
        if (spec != null && !saving) {
            saving = true
            refused = null
            onAdd(spec)
        }
    }
    val submitDigits: () -> Unit = {
        when {
            saving -> Unit
            digits.length != LAST_DIGITS -> {
                incomplete = true
                haptics.reject()
            }
            wantsDetails -> {
                focusManager.clearFocus()
                rawStep = AddStep.Details
            }
            else -> save(false)
        }
    }
    BackHandler(enabled = canGoBack && !saving, onBack = back)

    ContentSwap(targetState = step, modifier, label = "addCard") { shown ->
        when (shown) {
            Shown.Bank -> BankPickStep(
                banks,
                title = "Add a card",
                supporting = "Which bank is it from?",
                onPick = {
                    bankId = it.issuerId
                    productId = null
                    rawStep = AddStep.Card
                },
                onNotHere = { typed ->
                    if (typed.isNotEmpty()) bankName = typed
                    bankId = null
                    productId = null
                    rawStep = AddStep.BankName
                },
                note = BANK_NOTE,
                initialQuery = initialQuery,
            )
            Shown.BankName -> BankNameStep(
                // With no list to pick from this is where "Add a card" starts.
                title = if (banks.isEmpty()) "Add a card" else "Which bank is it from?",
                supporting = if (banks.isEmpty()) "Which bank is it from?" else null,
                name = bankName,
                onName = { bankName = it },
                onNext = {
                    bankId = null
                    productId = null
                    rawStep = AddStep.Describe
                },
                note = BANK_NOTE.takeIf { banks.isEmpty() },
                onBack = back.takeIf { banks.isNotEmpty() },
            )
            Shown.Card -> CardPickStep(
                cards = bank?.cards.orEmpty(),
                listState = cardList,
                onPick = {
                    productId = it.productId
                    rawStep = AddStep.Digits
                },
                onNotListed = { rawStep = AddStep.Describe },
                onBack = back,
                initialQuery = initialQuery,
            )
            Shown.Describe -> DescribeCardStep(
                title = "Which card is it?",
                supporting = "We'll track its spending and bills.",
                name = cardName,
                onName = { cardName = it },
                nextLabel = "Next",
                onNext = {
                    if (kind == null) {
                        kindMissing = true
                        haptics.reject()
                    } else {
                        focusManager.clearFocus()
                        rawStep = AddStep.Digits
                    }
                },
                onBack = back,
                kind = kind,
                onKind = { kind = it },
                kindMissing = kindMissing,
                network = network,
                onNetwork = { network = it },
            )
            Shown.Digits -> {
                val focus = remember { FocusRequester() }
                // Once the step has arrived, so the keyboard does not fight the sheet's own movement.
                LaunchedEffect(Unit) {
                    delay(Motion.MEDIUM.toLong())
                    focus.requestFocus()
                }
                SheetContent(
                    title = "Last 4 digits",
                    supporting = "So we can match it to your bank's SMS. Never enter the full number.",
                    actions = {
                        // Always on: tapped too early it says what is missing, which a greyed-out button cannot.
                        PrimaryButton("Add card", submitDigits, Modifier.fillMaxWidth(), loading = saving)
                        TextAction("Back", back, Modifier.fillMaxWidth(), tone = Tone.Neutral, enabled = !saving)
                    },
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        // The card itself: its digits fill in as they are typed, and with the last one it takes on
                        // the colour it will have everywhere in the app.
                        val id = cardKind?.takeIf { digits.length == LAST_DIGITS }?.let { StoreInstrumentResolver.idFor(issuerKey, it, digits) }
                        ContentSwap(targetState = id, Modifier.clearAndSetSemantics {}, label = "addCardFace") { known ->
                            CardFace(digits.padEnd(LAST_DIGITS, '•'), known ?: InstrumentId(""), width = 96.dp, blank = known == null)
                        }
                        Spacer(Modifier.width(Spacing.lg))
                        Text(held[0].orEmpty(), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface)
                    }
                    OutlinedTextField(
                        value = digits,
                        onValueChange = { typed ->
                            digits = typed.filter { it in '0'..'9' }.take(LAST_DIGITS)
                            incomplete = false
                            refused = null
                        },
                        singleLine = true,
                        enabled = !saving,
                        isError = incomplete || refused != null,
                        supportingText = (refused ?: "Enter all 4 digits".takeIf { incomplete })?.let { why -> { Text(why, Modifier.semantics { liveRegion = LiveRegionMode.Polite }) } },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { submitDigits() }),
                        shape = MaterialTheme.shapes.medium,
                        textStyle = CcTheme.numbers.row,
                        // The sheet's title is the label; TalkBack still needs it on the field.
                        modifier = Modifier.fillMaxWidth().focusRequester(focus).semantics { contentDescription = "Last 4 digits" },
                    )
                }
            }
            Shown.Details -> SheetContent(
                title = "A couple of details, if you know them",
                supporting = held[0],
                actions = {
                    PrimaryButton("Done", { save(true) }, Modifier.fillMaxWidth(), loading = saving)
                    TextAction("Skip", { save(false) }, Modifier.fillMaxWidth(), enabled = !saving)
                    TextAction("Back", back, Modifier.fillMaxWidth(), tone = Tone.Neutral, enabled = !saving)
                },
            ) {
                val shape = MaterialTheme.shapes.medium
                ListRow(
                    "Bill date",
                    Modifier.clip(shape).border(Sizes.hairline, MaterialTheme.colorScheme.outline, shape),
                    supporting = billDay?.let { "${Format.ordinalDay(it)} of each month" },
                    onClick = { rawStep = AddStep.BillDay },
                    onClickLabel = "Set the bill date",
                    contentPadding = PaddingValues(horizontal = Spacing.lg, vertical = Spacing.md),
                    enabled = !saving,
                )
                OutlinedTextField(
                    value = limit,
                    onValueChange = { typed ->
                        limit = typed.filter { it in '0'..'9' }.trimStart('0').take(MAX_LIMIT_DIGITS)
                        refused = null
                    },
                    singleLine = true,
                    enabled = !saving,
                    label = { Text("Credit limit") },
                    prefix = { Text("₹") },
                    // The same figure with its commas, which a number being typed does not have.
                    supportingText = limit.toLongOrNull()?.takeIf { it >= 1000 }?.let { rupees -> { Text(Format.money(Paise(rupees * 100))) } },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { focusManager.clearFocus() }),
                    shape = shape,
                    textStyle = CcTheme.numbers.row,
                    modifier = Modifier.fillMaxWidth(),
                )
                refused?.let {
                    Text(it, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                }
            }
            Shown.BillDay -> BillDayStep(
                cardName = held[0].orEmpty(),
                day = billDay,
                onSave = {
                    billDay = it
                    rawStep = AddStep.Details
                },
                onBack = back,
            )
            Shown.Done -> CardReveal(
                digits,
                InstrumentId(addedId.orEmpty()),
                held[0].orEmpty(),
                remember(perks, productId) { productId?.let { perks?.of(it) }.orEmpty() },
                onDone = { sheetClose?.invoke() ?: onDone() },
                // Not on the list, or on it by name only: say what still works.
                tracked = productId == null || perks?.byNameOnly(productId.orEmpty()) != false,
            )
            Shown.Already -> {
                val (id, itsName, itsDigits) = already ?: listOf("", "", "")
                SheetContent(
                    title = "You already have this card",
                    supporting = keepEnding(itsName),
                    actions = {
                        PrimaryButton(
                            "Open card",
                            {
                                onOpen(InstrumentId(id))
                                sheetClose?.invoke() ?: onDone()
                            },
                            Modifier.fillMaxWidth(),
                        )
                    },
                ) {
                    Box(Modifier.fillMaxWidth().clearAndSetSemantics {}, contentAlignment = Alignment.Center) {
                        CardFace(itsDigits, InstrumentId(id), width = 160.dp)
                    }
                }
            }
        }
    }
}

/**
 * "Which card is it?": the bank's cards on the list, with a search once there are more than [SEARCH_THRESHOLD]. The
 * last row is always "My card isn't listed"; for a bank with no cards on the list it is the only one.
 */
@Composable
private fun CardPickStep(
    cards: List<ProductOption>,
    listState: androidx.compose.foundation.lazy.LazyListState,
    onPick: (ProductOption) -> Unit,
    onNotListed: () -> Unit,
    onBack: () -> Unit,
    initialQuery: String,
) {
    var query by rememberSaveable { mutableStateOf(initialQuery) }
    var listQuery by rememberSaveable { mutableStateOf(initialQuery) }
    var focused by remember { mutableStateOf(false) }
    val searchable = cards.size > SEARCH_THRESHOLD
    val shown = remember(cards, query) { searchCards(cards, query) }
    LaunchedEffect(query) {
        if (query != listQuery) {
            listQuery = query
            listState.scrollToItem(0)
        }
    }
    PickerSheetContent(
        title = "Which card is it?",
        supporting = if (cards.isEmpty()) "Not here? Add it anyway. We'll track its spending and bills." else "Pick the name printed on your card.",
        holdHeight = searchable && (focused || query.isNotEmpty()),
        listState = listState,
        header = if (searchable) ({ SearchField(query, { query = it }, placeholder = "Search cards", modifier = Modifier.onFocusChanged { focused = it.hasFocus }) }) else null,
        actions = { TextAction("Back", onBack, Modifier.fillMaxWidth(), tone = Tone.Neutral) },
    ) {
        if (shown.isEmpty() && cards.isNotEmpty()) {
            item(key = "no-match", contentType = "notice") { Notice("We couldn't find “${query.trim()}”. Try fewer letters, or add your card below.", reflowItem()) }
        }
        items(shown, key = { "c-${it.productId}" }, contentType = { "choice" }) { c ->
            StepRow(c.name, onClick = { onPick(c) }, reflowItem(), supporting = c.detail)
        }
        item(key = "not-listed", contentType = "choice") { StepRow(NOT_MY_CARD, onClick = onNotListed, reflowItem()) }
    }
}

/**
 * The bill date of a card that is being added, in the words of the bill date sheet (Settings, Card detail). An empty
 * field saves no date.
 */
@Composable
private fun BillDayStep(cardName: String, day: Int?, onSave: (Int?) -> Unit, onBack: () -> Unit) {
    var text by rememberSaveable { mutableStateOf(day?.toString().orEmpty()) }
    val typed = text.toIntOrNull()
    val valid = text.isEmpty() || typed in 1..31
    SheetContent(
        title = "What day does this bill arrive?",
        supporting = cardName.takeIf { it.isNotEmpty() },
        actions = {
            PrimaryButton("Save", { onSave(typed) }, Modifier.fillMaxWidth(), enabled = valid)
            TextAction("Back", onBack, Modifier.fillMaxWidth(), tone = Tone.Neutral)
        },
    ) {
        OutlinedTextField(
            value = text,
            onValueChange = { text = it.filter(Char::isDigit).take(2) },
            singleLine = true,
            label = { Text("Date of the month") },
            placeholder = { Text("1 to 31") },
            isError = !valid,
            supportingText = {
                Text(
                    when {
                        !valid -> "Enter a date from 1 to 31"
                        typed != null && typed > 28 -> "In shorter months we use the last day."
                        else -> "You'll find it on your last bill."
                    },
                )
            },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { if (valid) onSave(typed) }),
            shape = MaterialTheme.shapes.medium,
            textStyle = CcTheme.numbers.row,
            modifier = Modifier.fillMaxWidth().focusWhenOpen(),
        )
    }
}

private const val LAST_DIGITS = 4

/** Up to ₹9,99,99,999. */
private const val MAX_LIMIT_DIGITS = 8
