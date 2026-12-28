package dev.thecodepapaya.cardmaxxing.ui.common

import androidx.compose.runtime.Immutable
import dev.thecodepapaya.cardmaxxing.core.model.Event
import dev.thecodepapaya.cardmaxxing.core.model.EventId
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentId
import dev.thecodepapaya.cardmaxxing.core.model.OwnTransfer
import dev.thecodepapaya.cardmaxxing.core.model.Spend
import dev.thecodepapaya.cardmaxxing.ui.format.Format

/**
 * A payment that looks like money moved to the user's own card, account or wallet, and what the user can say about it
 * (ui-design.md "Card detail", P98). Card detail and Spend say it in the same words.
 */
@Immutable
data class OwnMove(
    val id: EventId,
    /** Where the money went, or would have: "Northwind card", "Harbour Pay wallet", "own account". */
    val place: String,
    /** The user said that it was a spend. */
    val saidSpend: Boolean,
    /** Why it counts as it does. */
    val why: String,
    /** Who the message says was paid, "Sample Painters", so a wrong match is easy to see. Null when it names nobody, or the row's title says it already. */
    val payee: String? = null,
) {
    /** What the button says: the other answer than the one that holds now. */
    val action: String get() = if (saidSpend) "This went to my $place" else "This was a spend"

    /** What the message says once [action] is saved. */
    val done: String get() = if (saidSpend) "No longer in your total spending" else "Now counted in your spending"

    companion object {
        /** What TalkBack says a tap on such a row does. */
        const val CLICK_LABEL = "Change how it counts"

        /** Under a list that has such rows. */
        const val HINT = "Money to your own cards, accounts and wallets isn't in your total spending. Tap one if it was a\u00A0spend."

        /** Null for a payment nothing of the user's own received. */
        fun of(e: Event, names: Names): OwnMove? = when {
            e is OwnTransfer -> place(e.to, names).let { OwnMove(e.id, it, false, "Not in your spending, because your $it received the same\u00A0amount.", payee(e.paidTo)) }
            e is Spend && e.loadedTo != null -> place(e.loadedTo!!, names).let {
                OwnMove(e.id, it, false, "Counted for this card, but not in your total spending, because what you pay from your $it counts\u00A0instead.", payee(e.merchantRaw))
            }
            e is Spend && e.saidNotTo != null -> OwnMove(e.id, place(e.saidNotTo!!, names), true, SAID)
            else -> null
        }

        private fun payee(raw: String?): String? = raw?.takeIf { it.isNotBlank() }?.let(Format::merchant)

        private const val SAID = "You said this was a spend, so it counts in your\u00A0spending."

        /** "Northwind card", "Harbour Pay wallet"; "own account" when the bank is not known. */
        fun place(id: InstrumentId, names: Names): String {
            val to = names.instrument(id)
            if (to?.isWallet == true) return names.full(to).removeSuffix(" wallet").removeSuffix(" Wallet") + " wallet"
            return "${to?.let(names::bankName) ?: "own"} ${if (to?.isCard == true) "card" else "account"}"
        }
    }
}
