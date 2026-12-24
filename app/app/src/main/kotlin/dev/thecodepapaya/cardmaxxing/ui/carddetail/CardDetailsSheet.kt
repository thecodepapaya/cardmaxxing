package dev.thecodepapaya.cardmaxxing.ui.carddetail

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.text.KeyboardActions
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
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import dev.thecodepapaya.cardmaxxing.core.model.Paise
import dev.thecodepapaya.cardmaxxing.core.model.catalog.Network
import dev.thecodepapaya.cardmaxxing.theme.CcTheme
import dev.thecodepapaya.cardmaxxing.theme.Spacing
import dev.thecodepapaya.cardmaxxing.ui.design.PrimaryButton
import dev.thecodepapaya.cardmaxxing.ui.design.SelectChip
import dev.thecodepapaya.cardmaxxing.ui.design.SheetContent
import dev.thecodepapaya.cardmaxxing.ui.format.Format
import dev.thecodepapaya.cardmaxxing.ui.source.BankRef
import dev.thecodepapaya.cardmaxxing.ui.source.CardDetails
import dev.thecodepapaya.cardmaxxing.ui.source.MAX_TYPED_NAME

/** The most digits a credit limit in whole rupees can have here: up to ₹99,99,99,999. */
private const val MAX_LIMIT_DIGITS = 9

/** A name being typed, kept on one line and within the [MAX_TYPED_NAME] characters a name can have. */
internal fun nameInput(raw: String): String {
    val line = raw.replace('\n', ' ')
    return if (line.codePointCount(0, line.length) <= MAX_TYPED_NAME) line else line.substring(0, line.offsetByCodePoints(0, MAX_TYPED_NAME))
}

/**
 * What "Card details" saves, from the fields as typed. A blank card name or limit clears it; no network chosen clears
 * that. The bank goes along only when it was asked and typed: left blank it stays as it is. Null when the form cannot
 * be saved yet (a bank name that must stay has been emptied).
 */
internal fun CardDetailsForm.toDetails(bankName: String, cardName: String, network: Network?, limitRupees: String): CardDetails? {
    val bank = bankName.trim()
    if (asksBank && bankRequired && bank.isEmpty()) return null
    val rupees = limitRupees.filter { it in '0'..'9' }.take(MAX_LIMIT_DIGITS).toLongOrNull() ?: 0L
    return CardDetails(
        bank = if (asksBank && bank.isNotEmpty() && bank != this.bankName.trim()) BankRef.Typed(bank) else null,
        cardName = cardName.trim().ifEmpty { null },
        network = network,
        creditLimit = if (asksLimit && rupees > 0) Paise(rupees * 100) else null,
    )
}

/**
 * "Card details" (ui-design.md "Card detail"): what the user typed about a card the list does not have, to change.
 * Bank name (only for a bank that is not on the list), name on the card, network, and for a credit card its limit.
 * Everything but a bank name typed before is optional. [onSave] gets the whole of it; the caller closes the sheet.
 */
@Composable
internal fun CardDetailsSheet(form: CardDetailsForm, onSave: (CardDetails) -> Unit, modifier: Modifier = Modifier) {
    var bank by rememberSaveable(form.cardLabel) { mutableStateOf(form.bankName) }
    var name by rememberSaveable(form.cardLabel) { mutableStateOf(form.cardName) }
    var network by rememberSaveable(form.cardLabel) { mutableStateOf(form.network) }
    var limit by rememberSaveable(form.cardLabel) { mutableStateOf(form.creditLimitRupees) }
    var bankMissing by rememberSaveable(form.cardLabel) { mutableStateOf(false) }
    val submit = {
        val details = form.toDetails(bank, name, network, limit)
        if (details == null) bankMissing = true else onSave(details)
    }
    SheetContent(
        title = "Card details",
        supporting = form.cardLabel,
        modifier = modifier,
        actions = { PrimaryButton("Save", onClick = submit, Modifier.fillMaxWidth()) },
    ) {
        if (form.asksBank) {
            OutlinedTextField(
                value = bank,
                onValueChange = {
                    bank = nameInput(it)
                    bankMissing = false
                },
                singleLine = true,
                label = { Text("Bank name") },
                isError = bankMissing,
                supportingText = if (bankMissing) ({ Text("Enter your bank's name", Modifier.semantics { liveRegion = LiveRegionMode.Polite }) }) else null,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words, imeAction = ImeAction.Next),
                shape = MaterialTheme.shapes.medium,
                modifier = Modifier.fillMaxWidth().testTag(DETAILS_BANK_TAG),
            )
        }
        OutlinedTextField(
            value = name,
            onValueChange = { name = nameInput(it) },
            singleLine = true,
            label = { Text("Name on the card") },
            placeholder = { Text("As printed, for example Summit") },
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words, imeAction = if (form.asksLimit) ImeAction.Next else ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { submit() }),
            shape = MaterialTheme.shapes.medium,
            modifier = Modifier.fillMaxWidth(),
        )
        if (form.asksLimit) {
            OutlinedTextField(
                value = limit,
                onValueChange = { typed -> limit = typed.filter { it in '0'..'9' }.take(MAX_LIMIT_DIGITS) },
                singleLine = true,
                label = { Text("Credit limit") },
                prefix = { Text("₹") },
                supportingText = limit.toLongOrNull()?.takeIf { it > 0 }?.let { rupees -> { Text(Format.money(Paise(rupees * 100))) } },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { submit() }),
                shape = MaterialTheme.shapes.medium,
                textStyle = CcTheme.numbers.row,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        Column(verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
            Text("Network", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            // Wraps at large font sizes. Tapping the chosen one again clears it: the network is optional.
            FlowRow(Modifier.offset(x = (-4).dp), horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                Network.entries.forEach { n ->
                    SelectChip(Format.network(n), selected = network == n, onClick = { network = if (network == n) null else n })
                }
            }
        }
    }
}

/** Test tag of the "Card details" sheet's bank field. */
internal const val DETAILS_BANK_TAG = "details-bank"
