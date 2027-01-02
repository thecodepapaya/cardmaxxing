package dev.thecodepapaya.cardmaxxing.ui.carddetail

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import dev.thecodepapaya.cardmaxxing.ui.common.OwnMove
import dev.thecodepapaya.cardmaxxing.ui.design.AmountTone
import dev.thecodepapaya.cardmaxxing.ui.design.CcIcons
import dev.thecodepapaya.cardmaxxing.ui.design.IconTile
import dev.thecodepapaya.cardmaxxing.ui.design.ListRow
import dev.thecodepapaya.cardmaxxing.ui.design.MoneyText
import dev.thecodepapaya.cardmaxxing.ui.design.Tone
import dev.thecodepapaya.cardmaxxing.ui.design.TransactionRow
import dev.thecodepapaya.cardmaxxing.ui.design.amountBelow

/**
 * One thing that happened on a card, account or wallet, the same under "Recent activity" and in "All activity". Only a row
 * the user can say something about ([TxnRow.move]) opens anything.
 */
@Composable
internal fun ActivityRow(t: TxnRow, onOpenMove: (TxnRow) -> Unit) {
    val open = t.move?.let { { onOpenMove(t) } }
    if (t.payment) {
        // "PR" would read as a shop.
        ListRow(
            t.title,
            // Which card it went to and the day are what tells one from another: never cut, also at 320dp and font scale 2.
            headlineMaxLines = 6,
            supporting = t.caption(),
            // "Sukanya Samriddhi · Bank transfer · 23 Dec" takes eight there.
            supportingMaxLines = 9,
            leading = { if (t.credit) IconTile(CcIcons.Check, tone = Tone.Positive) else IconTile(CcIcons.Send) },
            trailingBelow = amountBelow(t.amount),
            trailing = { MoneyText(t.amount, tone = if (t.credit) AmountTone.Credit else AmountTone.Default) },
            onClick = open,
            onClickLabel = OwnMove.CLICK_LABEL,
            showChevron = false,
        )
    } else {
        TransactionRow(t.title, t.subtitle, t.amount, credit = t.credit, onClick = open, onClickLabel = OwnMove.CLICK_LABEL)
    }
}

/** The quiet line that says such rows can be tapped. */
@Composable
internal fun OwnMoveHint(modifier: Modifier = Modifier) {
    Text(OwnMove.HINT, modifier, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}
