package dev.thecodepapaya.cardmaxxing.core.parsing.wallet

import dev.thecodepapaya.cardmaxxing.core.model.pack.WalletDirectory
import dev.thecodepapaya.cardmaxxing.core.parsing.detect.Lexicon
import dev.thecodepapaya.cardmaxxing.core.parsing.rules.WordList
import dev.thecodepapaya.cardmaxxing.core.parsing.rules.Wording

/** The wallets a message can be about: the pack's list, and the provider ids of those the user [hidden] (phone-data-model.md 8.5, "Wallets"). */
class Wallets(val directory: WalletDirectory, val hidden: Set<String>) {
    companion object {
        val NONE = Wallets(WalletDirectory.NONE, emptySet())

        /** True when the text prints the ending of a card or an account, so that it can be a bank's own message. */
        fun namesCardOrAccount(canonical: String, wording: Wording): Boolean {
            val t = Lexicon.fold(canonical)
            return wording.lexicon.maskedTails(t).any { !wording.paymentSide.isOfHolding(t, it) }
        }
    }
}

/**
 * Money moved in a wallet that the pack's list does not have ("Rs 500 deposited in your Harbour wallet *****1234@handle"),
 * told by any sender. The message has no card or account to file it under, so it would only wait in review and be offered for
 * sending. Never true for a text that names a card or an account, with its ending or without. Pure.
 */
class UnlistedWallet(private val wording: Wording) {
    private val lexicon = wording.lexicon

    fun moved(canonical: String): Boolean {
        val t = Lexicon.fold(canonical)
        if (!WALLET.containsMatchIn(t) || Wallets.namesCardOrAccount(canonical, wording)) return false
        // "Debited from your Tidewater account and added to your Harbour wallet": the bank's debit, though no ending is printed.
        if (lexicon.instrumentWords(t).any { !t.substring(0, it.range.first).endsWith("wallet ") }) return false
        return lexicon.sentences(t).any { range ->
            val s = t.substring(range)
            lexicon.mentionsMoney(s) && ((MOVED.containsMatchIn(s) && YOURS.containsMatchIn(s)) || WAS_MOVED.containsMatchIn(s))
        }
    }

    private val NAME = """(?:(?!(?:accounts?|a/c|ac|cards?|for|to|from|and|by|on|in)\b)[a-z0-9&.'’\-]+ ){0,4}"""
    private val WALLET = Regex("""\bwallet\b""")
    private val MOVED = Regex("""\b${wording.rules.any(WordList.UNLISTED_WALLET_VERBS)}\b""")
    private val YOURS = Regex("""\b(?:in|into|to|from|of|using|via) your $NAME(?:wallet)\b""")
    private val WAS_MOVED = Regex("""\byour ${NAME}wallet\b[^.!?]{0,40}\b(?:is|was|has been) (?:credited|debited|loaded)\b""")
}
