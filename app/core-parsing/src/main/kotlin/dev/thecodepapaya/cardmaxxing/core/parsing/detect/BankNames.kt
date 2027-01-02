package dev.thecodepapaya.cardmaxxing.core.parsing.detect

/**
 * The names of the banks the phone knows ([KnownBanks]: the catalog's issuers and the bank-sender list), to tell whose account a
 * message means when it prints a bank right beside the ending: "to Northwind Bank A/c XX1234" (phone-data-model.md 8.7, "Founding
 * an account", P103). Names come from the pack, never from code. Text is after [Lexicon.fold]. Pure.
 */
class BankNames(banks: List<KnownBank>) {
    /** What a phrase beside an account says of the bank whose sender wrote the message. */
    enum class Beside {
        /** No bank. */
        NONE,

        /** The bank whose sender wrote the message. */
        OWN,

        /** Another bank the phone knows. */
        ANOTHER,

        /** Something called a bank, with a name neither the phone nor the sender's bank has. */
        UNKNOWN,
    }

    private val issuerOf = HashMap<List<String>, String>()
    private val wordsOf = HashMap<String, Set<String>>()
    private val namesOf = HashMap<String, List<List<String>>>()

    init {
        for (bank in banks) {
            val names = listOf(bank.name, bank.fullName).map { words(Lexicon.fold(it)).filterNot { w -> w in COMPANY } }.filter { it.isNotEmpty() }
            wordsOf[bank.issuerId] = names.flatten().toSet() - BANK - "of"
            namesOf[bank.issuerId] = names
            for (name in names) {
                issuerOf.putIfAbsent(name, bank.issuerId)
                // "Northwind Bank" is also printed "Northwind A/c". Two letters alone are no name.
                val short = name.dropLastWhile { it == BANK || (it == "india" && "of" !in name) }
                if (short.isEmpty() || short.last() == "of") continue
                if (short.joinToString("").length >= 3) issuerOf.putIfAbsent(short, bank.issuerId)
                if (BANK !in short) issuerOf.putIfAbsent(short + BANK, bank.issuerId)
            }
        }
    }

    private val longest = issuerOf.keys.maxOfOrNull { it.size } ?: 0

    /**
     * What stands beside the account at [word] (the account word, or the ending when there is none) with the ending up to [end],
     * in a message of a sender of [issuerId]. Right before it, with only words such as "savings" between, or right after the
     * ending as "of …", "with …" or "(…)". "Tidewater" is no other bank for the sender "Tidewater Card", but "Indian Bank" is one for
     * "Indian Overseas Bank": only words of a card may be left out.
     */
    fun beside(t: String, word: Int, end: Int, issuerId: String): Beside {
        val own = wordsOf[issuerId] ?: return Beside.NONE
        fun isOwn(name: List<String>): Boolean = issuerOf[name] == issuerId || namesOf.getValue(issuerId).any { full ->
            val short = name.filter { it != BANK }
            short.isNotEmpty() && full.take(short.size) == short && full.drop(short.size).all { it in CARD }
        }

        val printed = words(BEFORE.find(t.substring(0, word))?.value.orEmpty()).dropLastWhile { it in KIND_OF_ACCOUNT }
        // "Central Bank of India" is listed as "Central Bank".
        val before = if (endingIn(printed) == null && printed.takeLast(2) == listOf("of", "india")) printed.dropLast(2) else printed
        endingIn(before)?.let { return if (isOwn(it)) Beside.OWN else Beside.ANOTHER }
        // "Punjab National Bank" where the list has "PNB".
        if ((2..minOf(MOST_INITIALS, printed.size)).any { n -> printed.takeLast(n).let { BANK in it && initials(it) in own } }) return Beside.OWN
        AFTER.find(t.substring(end))?.let { m ->
            val after = words(m.groupValues[1])
            for (n in minOf(longest, after.size) downTo 1) {
                if (after.take(n) !in issuerOf) continue
                val next = after.getOrNull(n)
                // "(Unity Motors)" is a shop, "(Unity)" and "of Unity Bank" are the bank.
                val whole = BANK in after.take(n) || next == null || next in AFTER_A_NAME
                if (whole && next !in PLACES) return if (isOwn(after.take(n))) Beside.OWN else Beside.ANOTHER
                break
            }
        }
        if (before.lastOrNull() != BANK) return Beside.NONE
        val name = before.dropLast(1).takeLastWhile { it !in KIND_OF_ACCOUNT && it !in NO_NAME }
        return if (name.isEmpty() || name.any { it in own }) Beside.NONE else Beside.UNKNOWN
    }

    /** The longest name of a known bank that [words] end in. */
    private fun endingIn(words: List<String>): List<String>? =
        (minOf(longest, words.size) downTo 1).map { words.takeLast(it) }.firstOrNull { it in issuerOf }

    private fun initials(words: List<String>): String = words.joinToString("") { it.take(1) }

    private fun words(s: String): List<String> = WORD.findAll(s).map { it.value }.toList()

    companion object {
        val NONE = BankNames(emptyList())

        private const val BANK = "bank"

        /** "India Post Payments Bank" has four. */
        private const val MOST_INITIALS = 4
        private val CARD = setOf("card", "cards")
        private val AFTER_A_NAME = setOf("is", "was", "has", "on", "by", "for", "with", "from", "via")
        private val COMPANY = setOf("the", "ltd", "limited", "corp", "corporation")

        /** Between a bank's name and the account word. */
        private val KIND_OF_ACCOUNT = setOf("savings", "saving", "current", "salary", "sb", "nre", "nro", "ltd", "limited", "credit", "debit")
        private val NO_NAME = setOf("your", "ur", "the", "my", "linked", "registered", "primary", "own", "other", "same", "a", "any", "dear", "customer")

        /** "of Northwind Bank ATM" is where, not whose. */
        private val PLACES = setOf("atm", "branch", "card", "cards", "credit", "debit", "pos")
        private val WORD = Regex("""[a-z0-9&]+""")

        /** Plain words up to the account word; a comma, a colon or any other mark ends them. */
        private val BEFORE = Regex("""(?:[a-z0-9&]+(?:\. | ?- ?| )?){1,8}$""")
        private val AFTER = Regex("""^ ?(?:(?:of|with) |\()((?:[a-z0-9&]+ ?){1,8})""")
    }
}
