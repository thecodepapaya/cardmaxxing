package dev.thecodepapaya.cardmaxxing.ui.cards

import androidx.activity.compose.BackHandler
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
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentId
import dev.thecodepapaya.cardmaxxing.sms.StoreInstrumentResolver
import dev.thecodepapaya.cardmaxxing.ui.design.CardFace
import dev.thecodepapaya.cardmaxxing.ui.design.ListRow
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import dev.thecodepapaya.cardmaxxing.theme.CcTheme
import dev.thecodepapaya.cardmaxxing.theme.Motion
import dev.thecodepapaya.cardmaxxing.theme.Spacing
import dev.thecodepapaya.cardmaxxing.ui.design.CcBottomSheet
import dev.thecodepapaya.cardmaxxing.ui.design.ContentSwap
import dev.thecodepapaya.cardmaxxing.ui.design.LocalSheetClose
import dev.thecodepapaya.cardmaxxing.ui.design.PickerSheetContent
import dev.thecodepapaya.cardmaxxing.ui.design.PrimaryButton
import dev.thecodepapaya.cardmaxxing.ui.design.SheetContent
import dev.thecodepapaya.cardmaxxing.ui.design.TextAction
import dev.thecodepapaya.cardmaxxing.ui.design.Tone
import dev.thecodepapaya.cardmaxxing.ui.design.reflowItem
import dev.thecodepapaya.cardmaxxing.ui.design.rememberHaptics
import kotlinx.coroutines.delay

/**
 * Add a card by hand: pick the bank, pick the card, type its last four digits, then see what it gives. [onAdd] saves it
 * and [outcome] says how that went; [adding] is true while it is being saved, and [attempt] goes up with every try, so
 * the same refusal twice is still two answers. Compose it always; [visible] opens it.
 */
@Composable
fun AddCardSheet(
    visible: Boolean,
    banks: List<AddCardBank>,
    onDismiss: () -> Unit,
    onAdd: (productId: String, last4: String) -> Unit,
    outcome: AddOutcome? = null,
    adding: Boolean = false,
    attempt: Int = 0,
    perks: CardPerks? = null,
) {
    CcBottomSheet(visible = visible, onDismiss = onDismiss) { AddCardSheetContent(banks, onAdd, onDone = onDismiss, outcome = outcome, adding = adding, attempt = attempt, perks = perks) }
}

private enum class AddStep { Bank, Card, Digits, Done }

/**
 * The inside of [AddCardSheet]. A tap on a bank or a card moves on by itself; "Back", the button or the system gesture,
 * returns one step. The last four digits are asked for because they are what a bank message names the card by. It ends on
 * [CardReveal] once [outcome] says the card is in the list; a refusal is said under the digits.
 * The wait for [outcome] survives rotation, so an answer that comes meanwhile is still shown.
 * [initialBank] and [initialProduct] open a later step (previews and screenshots).
 */
@Composable
fun AddCardSheetContent(
    banks: List<AddCardBank>,
    onAdd: (productId: String, last4: String) -> Unit,
    modifier: Modifier = Modifier,
    onDone: () -> Unit = {},
    initialBank: String? = null,
    initialProduct: String? = null,
    initialDigits: String = "",
    outcome: AddOutcome? = null,
    adding: Boolean = false,
    attempt: Int = 0,
    perks: CardPerks? = null,
) {
    var bankId by rememberSaveable { mutableStateOf(initialBank) }
    var productId by rememberSaveable { mutableStateOf(initialProduct) }
    var digits by rememberSaveable { mutableStateOf(initialDigits) }
    /** Done was pressed with too few digits. */
    var incomplete by rememberSaveable { mutableStateOf(false) }
    /** The card is being saved and its [outcome] not shown yet: a second tap must not add it again. */
    var saving by rememberSaveable { mutableStateOf(false) }
    /** Why the last try was refused, until the digits change. */
    var refused by rememberSaveable { mutableStateOf<String?>(null) }
    /** The card in the list, once it is there; kept here so the last step survives what the caller does next. */
    var addedId by rememberSaveable { mutableStateOf((outcome as? AddOutcome.Added)?.id?.value) }
    val haptics = rememberHaptics()
    val focusManager = LocalFocusManager.current
    val sheetClose = LocalSheetClose.current
    val bank = banks.firstOrNull { it.issuerId == bankId }
    val card = bank?.cards?.firstOrNull { it.productId == productId }
    val step = when {
        addedId != null && card != null -> AddStep.Done
        bank == null -> AddStep.Bank
        card == null -> AddStep.Card
        else -> AddStep.Digits
    }
    // The last bank and card chosen, so a step that is fading out keeps what it showed.
    val heldBank = remember { arrayOfNulls<AddCardBank>(1) }
    val heldCard = remember { arrayOfNulls<ProductOption>(1) }
    bank?.let { heldBank[0] = it }
    card?.let { heldCard[0] = it }
    val bankList = rememberLazyListState()
    val cardList = key(bankId) { rememberLazyListState() }
    val back: () -> Unit = {
        if (card != null) {
            productId = null
            incomplete = false
            refused = null
        } else {
            bankId = null
        }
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
            is AddOutcome.Refused -> {
                haptics.reject()
                refused = outcome.reason
            }
        }
    }
    val submit: () -> Unit = {
        if (card != null && !saving) {
            if (digits.length == LAST_DIGITS) {
                saving = true
                refused = null
                onAdd(card.productId, digits)
            } else {
                incomplete = true
                haptics.reject()
            }
        }
    }
    BackHandler(enabled = (step == AddStep.Card || step == AddStep.Digits) && !saving, onBack = back)

    ContentSwap(targetState = step, modifier, label = "addCard") { shown ->
        when (shown) {
            AddStep.Bank -> PickerSheetContent(title = "Add a card", supporting = "Which bank is it from?", listState = bankList) {
                items(banks, key = { it.issuerId }, contentType = { "choice" }) { b ->
                    StepRow(b.name, onClick = { bankId = b.issuerId }, reflowItem())
                }
            }
            AddStep.Card -> PickerSheetContent(
                title = "Which card is it?",
                supporting = "Pick the name printed on your card. If it isn't here, we don't cover it yet.",
                listState = cardList,
                actions = { TextAction("Back", back, Modifier.fillMaxWidth(), tone = Tone.Neutral) },
            ) {
                items(heldBank[0]?.cards.orEmpty(), key = { it.productId }, contentType = { "choice" }) { c ->
                    StepRow(c.name, onClick = { productId = c.productId }, reflowItem(), supporting = c.detail)
                }
            }
            AddStep.Digits -> {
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
                        PrimaryButton("Add card", submit, Modifier.fillMaxWidth(), loading = saving)
                        TextAction("Back", back, Modifier.fillMaxWidth(), tone = Tone.Neutral)
                    },
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        // The card itself: its digits fill in as they are typed, and with the last one it takes on
                        // the colour it will have everywhere in the app.
                        val id = heldBank[0]?.let { b -> heldCard[0]?.takeIf { digits.length == LAST_DIGITS }?.let { StoreInstrumentResolver.idFor(b.issuerId, it.kind, digits) } }
                        ContentSwap(targetState = id, Modifier.clearAndSetSemantics {}, label = "addCardFace") { known ->
                            CardFace(digits.padEnd(LAST_DIGITS, '•'), known ?: InstrumentId(""), width = 96.dp, blank = known == null)
                        }
                        Spacer(Modifier.width(Spacing.lg))
                        Text(heldCard[0]?.name.orEmpty(), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface)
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
                        keyboardActions = KeyboardActions(onDone = { submit() }),
                        shape = MaterialTheme.shapes.medium,
                        textStyle = CcTheme.numbers.row,
                        // The sheet's title is the label; TalkBack still needs it on the field.
                        modifier = Modifier.fillMaxWidth().focusRequester(focus).semantics { contentDescription = "Last 4 digits" },
                    )
                }
            }
            AddStep.Done -> CardReveal(
                digits,
                InstrumentId(addedId.orEmpty()),
                heldCard[0]?.name.orEmpty(),
                remember(perks, productId) { productId?.let { perks?.of(it) }.orEmpty() },
                onDone = { sheetClose?.invoke() ?: onDone() },
            )
        }
    }
}

/** A row that moves on to the next step, so it carries a chevron and not a radio mark. */
@Composable
private fun StepRow(title: String, onClick: () -> Unit, modifier: Modifier = Modifier, supporting: String? = null) {
    ListRow(
        title,
        modifier.clip(MaterialTheme.shapes.medium),
        supporting = supporting,
        onClick = onClick,
        contentPadding = PaddingValues(horizontal = Spacing.sm, vertical = Spacing.md),
    )
}

private const val LAST_DIGITS = 4
