package dev.thecodepapaya.cardmaxxing.ui.carddetail

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import dev.thecodepapaya.cardmaxxing.ui.common.OwnMove
import dev.thecodepapaya.cardmaxxing.ui.design.CcBottomSheet
import dev.thecodepapaya.cardmaxxing.ui.common.accountKindLabel
import dev.thecodepapaya.cardmaxxing.ui.design.CcIcons
import dev.thecodepapaya.cardmaxxing.ui.design.IconTile
import dev.thecodepapaya.cardmaxxing.ui.design.Monogram
import dev.thecodepapaya.cardmaxxing.ui.design.SecondaryButton
import dev.thecodepapaya.cardmaxxing.ui.design.SheetContent
import dev.thecodepapaya.cardmaxxing.ui.design.SheetSubject

/**
 * One payment that looks like money moved to the user's own card, account or wallet (ui-design.md "Card detail", P98): what it is,
 * why it counts as it does, and the other answer as the one button. A quiet button: most of these are right.
 */
@Composable
internal fun OwnMoveSheet(row: TxnRow, move: OwnMove, onSay: () -> Unit, modifier: Modifier = Modifier) {
    SheetContent(
        title = row.title,
        supporting = move.why,
        modifier = modifier,
        actions = { SecondaryButton(move.action, onSay, Modifier.fillMaxWidth()) },
    ) {
        SheetSubject(row.amount, row.caption(), payee = move.payee) { if (row.payment) IconTile(CcIcons.Send, container = MaterialTheme.colorScheme.surfaceContainerHigh) else Monogram(row.title) }
    }
}

/** [OwnMoveSheet] over a list of activity, for its row [open]: an answer is handed on and the sheet slides away. Closed for null. */
@Composable
internal fun OwnMoveSheetHost(open: TxnRow?, onDismiss: () -> Unit, onSay: (OwnMove) -> Unit) {
    CcBottomSheet(item = open?.takeIf { it.move != null }, onDismiss = onDismiss) { row ->
        row.move?.let { move ->
            OwnMoveSheet(row, move, onSay = {
                onSay(move)
                onDismiss()
            })
        }
    }
}

/** The line under the row's title, which begins with the kind of account the money went to: "PPF · Bank transfer · 20 Dec". */
@Composable
internal fun TxnRow.caption(): String = listOfNotNull(toAccount?.let { accountKindLabel(it) }, subtitle).joinToString(" · ")
