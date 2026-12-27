package dev.thecodepapaya.cardmaxxing.core.domain

import dev.thecodepapaya.cardmaxxing.core.model.Instrument
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentKind

/**
 * Which instrument a masked ending names (phone-data-model.md 8.7, "One account, several endings", P42): a bank prints one
 * account as `XXXX4082` in one message and `XX774082` in the next. Every function takes the instruments of one issuer
 * key and one kind. For cards, always known by 4 digits, the rule comes down to equality. A wallet has no ending, so
 * nothing here ever names or joins one.
 */
object MaskedEndings {
    /** Fewer digits identify nothing. */
    const val MIN_DIGITS = 3

    sealed interface Match {
        /** The ending is this instrument's, printed as long as it is known or shorter. */
        data class Same(val instrument: Instrument) : Match

        /** The ending is this instrument's, and longer than what it was known by. */
        data class Longer(val instrument: Instrument) : Match

        /** None of them: a new ending, or one that could be several of them. */
        data object None : Match
    }

    /** One ending is the other, or its last digits. */
    fun agree(a: String, b: String): Boolean = minOf(a.length, b.length) >= MIN_DIGITS && (a.endsWith(b) || b.endsWith(a))

    fun match(known: List<Instrument>, digits: String): Match {
        if (digits.length < MIN_DIGITS) return Match.None
        known.firstOrNull { it.last4 == digits }?.let { return Match.Same(it) }
        nextLonger(known, digits)?.let { return Match.Same(it) }
        // The longest one the new ending ends in; it takes the new ending only if every longer one known would too.
        val shorter = known.filter { it.last4.length >= MIN_DIGITS && digits.endsWith(it.last4) }.maxByOrNull { it.last4.length } ?: return Match.None
        val extensions = known.filter { it.last4.length > shorter.last4.length && it.last4.endsWith(shorter.last4) }
        return if (extensions.all { it.last4.endsWith(digits) }) Match.Longer(shorter) else Match.None
    }

    /** Two of [known] that are one instrument, the shorter ending first; null when each stands for itself. */
    fun samePair(known: List<Instrument>): Pair<Instrument, Instrument>? =
        known.sortedBy { it.last4.length }.firstNotNullOfOrNull { short -> nextLonger(known, short.last4)?.let { short to it } }

    /** True when some ending could be both [a]'s and [b]'s though they are not one: they share their last digits. */
    fun shareAnEnding(a: String, b: String): Boolean = !agree(a, b) && a.length >= MIN_DIGITS && b.endsWith(a.takeLast(MIN_DIGITS))

    /** The shortest ending longer than [digits] that ends in it, when all the other longer ones end in that one too. */
    private fun nextLonger(known: List<Instrument>, digits: String): Instrument? {
        if (digits.length < MIN_DIGITS) return null
        val longer = known.filter { it.last4.length > digits.length && it.last4.endsWith(digits) }
        val next = longer.minByOrNull { it.last4.length } ?: return null
        return next.takeIf { longer.all { it.last4.endsWith(next.last4) } }
    }
}

/** What an instrument's id begins with and its first ending: the id a new instrument with this identity gets. A wallet's is `wallet:<provider id>`. */
fun newInstrumentId(issuerId: String, kind: InstrumentKind, digits: String): String {
    val k = when (kind) {
        InstrumentKind.CREDIT_CARD -> "cc"
        InstrumentKind.DEBIT_CARD -> "dc"
        InstrumentKind.BANK_ACCOUNT -> "acct"
        InstrumentKind.WALLET -> return "wallet:$issuerId"
    }
    return "$k:$issuerId:$digits"
}
