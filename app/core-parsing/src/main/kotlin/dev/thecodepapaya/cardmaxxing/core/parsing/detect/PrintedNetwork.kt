package dev.thecodepapaya.cardmaxxing.core.parsing.detect

import dev.thecodepapaya.cardmaxxing.core.model.catalog.Network
import dev.thecodepapaya.cardmaxxing.core.parsing.template.Normalization

/**
 * The card network a message prints beside a card's own digits ("RuPay Credit Card XX4321", "Visa card ending 4321"),
 * for suggesting which card it is (phone-data-model.md 8.7, P76). The name must run into the digits with only card words
 * between, so a shop with a network in its name ("at VISA, card XX4321"), or another card in the same message, states
 * nothing. Nor do two networks side by side ("Visa/Mastercard card XX4321").
 */
object PrintedNetwork {
    private val WORD = Regex("[a-z]+")
    private val BREAK = Regex("""[,:;!?₹0-9]|(?<!\bno)\.\s""")

    /** Words that stand between a network's name and the card's digits. */
    private val BETWEEN = setOf(
        "credit", "debit", "prepaid", "card", "cc", "dc", "no", "number", "ending", "upi",
        "platinum", "signature", "infinite", "select", "gold", "classic", "titanium", "world", "elite",
    )

    /** The network [body] prints for the card ending in [last4]; null for none, or for two different ones. */
    fun of(body: String, last4: String, lexicon: Lexicon): Network? {
        val text = Lexicon.fold(Normalization.canonicalText(body))
        return lexicon.endings(text).filter { text.substring(it.digits).endsWith(last4) }
            .mapNotNullTo(HashSet()) { before(text.substring(0, it.digits.first)) }.singleOrNull()
    }

    private fun before(text: String): Network? {
        val words = WORD.findAll(text.substring(BREAK.findAll(text).lastOrNull()?.let { it.range.last + 1 } ?: 0)).map { it.value }.toList()
        var i = words.lastIndex
        while (i >= 0) {
            val word = words[i]
            named(words, i)?.let { (network, first) ->
                val before = words.getOrNull(first - 1)
                // "at VISA Card XX4321": the shop. "Visa/RuPay card", "Visa or RuPay card": either.
                return network.takeIf { before != "at" && named(words, if (before == "or" || before == "and") first - 2 else first - 1) == null }
            }
            when {
                // "ending with", "ending in" the digits; anywhere else the words belong to the sentence.
                word == "with" || word == "in" -> if (words.getOrNull(i - 1) != "ending") return null
                word !in BETWEEN && word.any { it != 'x' } -> return null
            }
            i--
        }
        return null
    }

    /** The network whose name ends at [words] index [i], and where that name starts. */
    private fun named(words: List<String>, i: Int): Pair<Network, Int>? = when (words.getOrNull(i)) {
        "visa" -> Network.VISA to i
        "rupay" -> Network.RUPAY to i
        "mastercard" -> Network.MASTERCARD to i
        "amex" -> Network.AMEX to i
        "diners" -> Network.DINERS to i
        "club" -> (Network.DINERS to i - 1).takeIf { words.getOrNull(i - 1) == "diners" }
        "express" -> (Network.AMEX to i - 1).takeIf { words.getOrNull(i - 1) == "american" }
        "master" -> (Network.MASTERCARD to i).takeIf { words.getOrNull(i + 1) == "card" }
        else -> null
    }
}
