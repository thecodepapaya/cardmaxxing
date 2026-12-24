package dev.thecodepapaya.cardmaxxing.ui.carddetail

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import dev.thecodepapaya.cardmaxxing.core.model.Paise
import dev.thecodepapaya.cardmaxxing.core.model.catalog.Network
import dev.thecodepapaya.cardmaxxing.ui.cards.CardNameField
import dev.thecodepapaya.cardmaxxing.ui.cards.CreditLimitField
import dev.thecodepapaya.cardmaxxing.ui.cards.NetworkChoice
import dev.thecodepapaya.cardmaxxing.ui.cards.creditLimitInput
import dev.thecodepapaya.cardmaxxing.ui.cards.typedNameInput
import dev.thecodepapaya.cardmaxxing.ui.design.PrimaryButton
import dev.thecodepapaya.cardmaxxing.ui.design.SheetContent
import dev.thecodepapaya.cardmaxxing.ui.source.BankRef
import dev.thecodepapaya.cardmaxxing.ui.source.CardDetails

/**
 * What "Card details" saves, from the fields as typed. Every field is optional: a blank card name or limit clears it,
 * no network chosen clears that, and a bank name that was typed before and is now blank is taken away
 * ([CardDetails.clearBank]). The bank goes along only when it was asked ([CardDetailsForm.asksBank]) and changed.
 */
internal fun CardDetailsForm.toDetails(bankName: String, cardName: String, network: Network?, limitRupees: String): CardDetails {
    val bank = bankName.trim()
    val before = this.bankName.trim()
    val rupees = creditLimitInput(limitRupees).toLongOrNull() ?: 0L
    return CardDetails(
        bank = if (asksBank && bank.isNotEmpty() && bank != before) BankRef.Typed(bank) else null,
        cardName = cardName.trim().ifEmpty { null },
        network = network,
        creditLimit = if (asksLimit && rupees > 0) Paise(rupees * 100) else null,
        clearBank = asksBank && bank.isEmpty() && before.isNotEmpty(),
    )
}

/**
 * "Card details" (ui-design.md "Card detail"): what the user typed about a card the list does not have, to change.
 * Bank name (only for a bank that is not on the list), name on the card, network, and for a credit card its limit.
 * Everything is optional, and a field left empty takes away what was typed there before. [onSave] gets the whole of
 * it; the caller closes the sheet. Closing it any other way saves nothing.
 */
@Composable
internal fun CardDetailsSheet(form: CardDetailsForm, onSave: (CardDetails) -> Unit, modifier: Modifier = Modifier) {
    var bank by rememberSaveable(form.cardLabel) { mutableStateOf(form.bankName) }
    var name by rememberSaveable(form.cardLabel) { mutableStateOf(form.cardName) }
    var network by rememberSaveable(form.cardLabel) { mutableStateOf(form.network) }
    var limit by rememberSaveable(form.cardLabel) { mutableStateOf(form.creditLimitRupees) }
    val submit = { onSave(form.toDetails(bank, name, network, limit)) }
    SheetContent(
        title = "Card details",
        supporting = form.cardLabel,
        modifier = modifier,
        actions = { PrimaryButton("Save", onClick = submit, Modifier.fillMaxWidth()) },
    ) {
        if (form.asksBank) {
            OutlinedTextField(
                value = bank,
                onValueChange = { bank = typedNameInput(it) },
                singleLine = true,
                label = { Text("Bank name") },
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words, imeAction = ImeAction.Next),
                shape = MaterialTheme.shapes.medium,
                modifier = Modifier.fillMaxWidth().testTag(DETAILS_BANK_TAG),
            )
        }
        CardNameField(name, { name = it }, imeAction = if (form.asksLimit) ImeAction.Next else ImeAction.Done, onDone = submit)
        if (form.asksLimit) CreditLimitField(limit, { limit = it }, onDone = submit)
        NetworkChoice(network, { network = it })
    }
}

/** Test tag of the "Card details" sheet's bank field. */
internal const val DETAILS_BANK_TAG = "details-bank"
