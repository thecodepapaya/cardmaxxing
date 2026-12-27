package dev.thecodepapaya.cardmaxxing.core.parsing.detect

import dev.thecodepapaya.cardmaxxing.core.parsing.detect.Lexicon.Label
import dev.thecodepapaya.cardmaxxing.core.parsing.detect.Lexicon.Money
import dev.thecodepapaya.cardmaxxing.core.parsing.rules.ParseRules
import dev.thecodepapaya.cardmaxxing.core.parsing.rules.WordList

/**
 * Figures printed with no currency mark that are rupees (D118, phone-data-model.md 8.8): only where the words around the
 * number leave no other reading.
 *
 * - *The amount of a payment:* right after "debited by", "credited with", "transaction of" and the like; after "spent", "received"
 *   and the like where the reader or money did it ("You spent", "Cash withdrawn", not "complaint received"); or at the start of a
 *   sentence right before "debited from", "credited to" and the like; and what follows it goes on with the payment
 *   ("on", "from", "to", a stop). Not when the message has a marked figure that is no labelled balance: then that is the amount.
 * - *A balance or limit:* right after its label ("Avl Bal 5,000.00", "available Bal is 12,345.67").
 *
 * Nothing is taken for rupees in a message that names another currency anywhere, and never a number whose decimal mark or
 * grouping is unclear ("1.234", "1,23") or a plain number of more than 7 digits, which may be a reference or a phone number.
 *
 * Used by the structural extractor, the gate for senders the phone knows, the detector, the wallet reader and the guard of the model's claims. Templates
 * have their own rule (template-format.md 7.1). The verbs and the things that are no money are the pack's (data-pack.md section 17);
 * what may stand around a number, and the names of currencies, are here. Text is after [Lexicon.fold]. Pure.
 */
class UnmarkedRupees(rules: ParseRules, private val lexicon: Lexicon) {

    /** Who or what "received 500" is about: the reader, or money. "Books received 2", "cheque paid 445566" count or name something else. */
    private val WHOSE = """(?:^|[.!?:,;] ?|\b${rules.any(WordList.UNMARKED_SUBJECTS)} )(?:(?:just|successfully) )?"""
    private val AMOUNTS = listOf(
        Regex("""\b${rules.any(WordList.UNMARKED_MOVED)} (?:by|with|for(?!$A_YEAR)) $NUMBER$GOES_ON"""),
        Regex("""\b${rules.any(WordList.TXN_NOUNS)} of $NUMBER$GOES_ON"""),
        Regex("""$WHOSE${rules.any(WordList.UNMARKED_TOLD)} $NUMBER$GOES_ON"""),
        Regex(
            """(?:^|[.!?] |\b(?:alert|update)[:!] ?|\bdear [a-z ]{2,30}[,:!] ?)$NUMBER (?:(?:has been|have been|is|was) )?(?:successfully )?""" +
                """(?:${rules.any(WordList.UNMARKED_OUT)} (?:from|on|at|to|towards|using|via|by)|${rules.any(WordList.UNMARKED_IN)} (?:to|into|in|from))\b""",
        ),
    )

    /** What has a balance and is no money. */
    private val COUNTED = Regex("""\b${rules.any(WordList.COUNTED_THINGS)}\b""")
    private val NOT_MONEY = Regex("""\b${rules.any(WordList.COUNTED_THINGS, WordList.CODES_AND_REQUESTS)}\b""")
    private val BEFORE_A_BALANCE = rules[WordList.BEFORE_A_BALANCE] + "&"

    /** Every figure of the text, [Lexicon.figures] and the unmarked rupees, in text order. */
    fun figures(t: String): List<Money> {
        val marked = lexicon.figures(t)
        val unmarked = of(t, marked)
        return if (unmarked.isEmpty()) marked else (marked + unmarked).sortedBy { it.range.first }
    }

    /** The unmarked figures alone; their [Money.mark] is empty. [marked] is what [Lexicon.figures] gives for the text. */
    fun of(t: String, marked: List<Money> = lexicon.figures(t)): List<Money> {
        if (marked.any { !it.isRupees } || t.none { it in '0'..'9' }) return emptyList()
        val labels = lexicon.labels(t)
        val balances = labels.filter { (it.label == Label.BALANCE || it.label == Label.LIMIT) && isOfMoney(t, it) }
            .mapNotNull { BALANCE.matchAt(t, it.range.last + 1)?.groups?.get(1)?.range }
        val amounts = if (marked.all { isLabelled(t, labels, it) }) AMOUNTS.flatMap { re -> re.findAll(t).map { it.groups[1]!!.range } }.filter { isPaid(t, it) } else emptyList()
        val found = (balances + amounts).distinct()
        if (found.isEmpty() || OTHER_CURRENCY.containsMatchIn(t)) return emptyList()
        return found.sortedBy { it.first }.map { Money(it, it, it.first until it.first) }
    }

    /** True when the text prints a balance or a limit in another currency: its sender is no bank whose unmarked figures are rupees. */
    fun statesForeignBalance(t: String): Boolean {
        val foreign = lexicon.foreignMoney(t)
        if (foreign.isEmpty()) return false
        val labels = lexicon.labels(t).filter { it.label == Label.BALANCE || it.label == Label.LIMIT }
        return foreign.any { isLabelled(t, labels, it) }
    }

    private fun isLabelled(t: String, labels: List<Lexicon.LabelHit>, m: Money) =
        labels.any { it.range.last < m.range.first && GAP.matches(t.substring(it.range.last + 1, m.range.first)) }

    /** False for a "points balance", a "fund bal", a "daily limit": only words that may stand before a bank's balance do so here, and no points or units are spoken of before it. */
    private fun isOfMoney(t: String, label: Lexicon.LabelHit): Boolean {
        val before = t.substring(0, label.range.first).trimEnd(' ')
        if (COUNTED.containsMatchIn(before)) return false
        if (before.isEmpty() || before.last() !in 'a'..'z') return true
        return before.takeLastWhile { it in 'a'..'z' || it == '/' || it == '&' } in BEFORE_A_BALANCE
    }

    /** False when the words before [figure] in its sentence say that it counts something else, or is a code. */
    private fun isPaid(t: String, figure: IntRange): Boolean {
        val from = Lexicon.sentenceAt(lexicon.sentences(t), figure.first)?.first ?: 0
        return !NOT_MONEY.containsMatchIn(t.substring(from, figure.first))
    }

    private companion object {
        private const val GROUPED = """[1-9][0-9]{0,2}(?:,[0-9]{3})+|[1-9][0-9]?(?:,[0-9]{2})+,[0-9]{3}"""
        private const val NOT_LONGER = """(?![0-9a-z]|[.,:/\-][0-9])"""
        private const val WITH_DECIMALS = """(?:$GROUPED|[0-9]{1,13})\.[0-9]{1,2}$NOT_LONGER"""
        private const val WHOLE = """(?:$GROUPED|0|[1-9][0-9]{0,6})$NOT_LONGER"""
        private const val NUMBER = """($WITH_DECIMALS|$WHOLE)"""

        private const val STOP = """/-|[.!;,)](?![0-9])|$"""

        /** "2 in 24 hours", "500 to 600": the number belongs to the next one. "125 to 9000000001@upi" is a payment. */
        private const val NOT_WITH_THE_NEXT = """(?! (?:in|to) [0-9]{1,6}(?![0-9a-z@]|[/.\-][0-9a-z]))"""

        /** What may follow the amount of a payment. "3 emis", "500 points", "2%", "5 pm" and "12 dec" go on otherwise. */
        private const val GOES_ON =
            """$NOT_WITH_THE_NEXT(?= ?(?:$STOP)| (?:on|dated|from|frm|to|towards|at|for|via|by|using|through|thru|with|in|and|trf|transfer|transferred|ref|refno|upi|neft|imps|rtgs|has been|have been|is|was)\b(?! (?:a|per|each|the last) )| \(| -)"""

        /** "Debited for 2026" may name the year. */
        private const val A_YEAR = """ 20[0-9]{2}(?![0-9]|[.,][0-9])"""

        private val GAP = Regex("""[ .:=\-]*(?:(?:is|now|of)[ .:=\-]+)?""")

        /** A balance ends its line, or a new thought begins; "5 days", "9.99 gb", "500 cr" and "500 (dr)" are no such balance. */
        private val BALANCE = Regex(
            """[ .:=\-]*(?:(?:is|now|of)[ .:=\-]+)?(?<!-)$NUMBER(?= ?(?:$STOP)| ?\((?!dr\b)| ?- ?(?!day|week|month|year)[a-z]| (?:as (?:on|of|at)|on|after|and|not|if|call|avl|available|ref|refno|upi)\b)""",
        )

        /** Marks that are also words, or short: another currency only beside a number ("RM 500", "TRY 250"), not a phone number ("try 1800…"). */
        private const val BESIDE_A_NUMBER = """try|mad|ron|cop|pen|gel|mop|amd|lak|rm|dh|tk|rp|ksh|nrs|slrs?"""
        private const val NAMES =
            """dollars?|euros?|pounds?|sterling|dhs|dirhams?|riyals?|dinars?|ringgit|baht|yen|yuan|renminbi|francs?|kron(?:a|or|e|er)|rupiah|taka|pesos?|liras?|rand|rou?bles?|shillings?"""

        /** A currency's code, symbol or name anywhere, beside a number or not. */
        private val OTHER_CURRENCY = Regex(
            """\b(?:${ForeignCurrency.CODE_PATTERN}|$NAMES)\b|(?!₹)\p{Sc}|\b(?:$BESIDE_A_NUMBER)[.:]? ?[0-9][0-9,]{0,8}(?![0-9])|[0-9] ?(?:$BESIDE_A_NUMBER)\b""",
        )
    }
}
