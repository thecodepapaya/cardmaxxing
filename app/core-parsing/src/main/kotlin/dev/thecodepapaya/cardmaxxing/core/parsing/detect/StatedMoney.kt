package dev.thecodepapaya.cardmaxxing.core.parsing.detect

import dev.thecodepapaya.cardmaxxing.core.model.ForeignAmount
import dev.thecodepapaya.cardmaxxing.core.model.Paise
import dev.thecodepapaya.cardmaxxing.core.model.RupeeSource
import dev.thecodepapaya.cardmaxxing.core.parsing.detect.Lexicon.Money
import dev.thecodepapaya.cardmaxxing.core.parsing.rules.FixedWords
import dev.thecodepapaya.cardmaxxing.core.parsing.rules.ParseRules
import dev.thecodepapaya.cardmaxxing.core.parsing.rules.WordList
import dev.thecodepapaya.cardmaxxing.core.parsing.template.FieldConversion

/**
 * One sum told in two currencies, exchange rates, and what a message says about being international
 * (phone-data-model.md 8.8). Shared by the structural extractor, the literal-presence guard and the event factory.
 * Text is after [Lexicon.fold]. Pure; knows no rate.
 */
class StatedMoney(rules: ParseRules, private val lexicon: Lexicon) {
    private val CODES get() = ForeignCurrency.CODE_PATTERN

    private val RATE_BEFORE = Regex(
        """(?:@ ?|\b(?:rate|converted at)(?: applied| used)?(?: is| of| was)?[ :=@]*|(?<![0-9.,])1(?:\.0+)? ?(?:$CODES|[$€£¥]) ?= ?|(?:$CODES|[$€£¥]) ?1(?:\.0+)? ?= ?)$""",
    )
    private val RATE_AFTER = Regex("""^ ?(?:/|per ) ?(?:1 ?)?(?:$CODES|[$€£¥])(?! ?[0-9])""")
    private val ONE_UNIT = Regex("""1(?:\.0+)?""")
    private val IN_RUPEES = Regex("""^ ?= ?(?:${FixedWords.RUPEE_MARKS}|₹)""")

    /** Nothing but punctuation and joining words between the two figures. A comma or semicolon could part two amounts. */
    private val JOINED = Regex(
        """[ ()\[\]/:=~≈\-]*(?:(?:or|is|about|approx\.?|approximately|i\.?e\.?|equivalent(?: to| of)?|equiv\.?|eqv?\.?|equals?(?: to)?|converted (?:to|into))[ ()\[\]/:=~≈\-]*)*""",
    )

    /** A word of conversion right before the second figure, whatever stands between it and the first. */
    private val CONVERTED = Regex(
        """\b(?:converted (?:to|into)|equivalent(?: to| of| amount| amt)?|equiv\.?|eqv?\.?|approx\.?|approximately|i\.?e\.?|billed (?:as|in|at)|amounting to|amounts to|equals?(?: to)?|(?:inr|rupee) (?:amount|amt|value))(?: is| of)?[ :=(~≈\-]*$""",
    )

    /** Words that make the second figure another sum. */
    private val ANOTHER = Regex("""\b${rules.any(WordList.ANOTHER_SUM)}\b""")

    /** True when [figure] gives an exchange rate ("1 USD = INR 84.18", "@ 84.18"), in a message with a foreign figure. */
    fun isRate(t: String, figure: Money): Boolean =
        RATE_BEFORE.containsMatchIn(t.substring(maxOf(0, figure.range.first - 40), figure.range.first)) ||
            t.substring(figure.range.last + 1, minOf(t.length, figure.range.last + 16)).let { after ->
                RATE_AFTER.containsMatchIn(after) || (ONE_UNIT.matches(t.substring(figure.number)) && IN_RUPEES.containsMatchIn(after))
            }

    /** True when [a] and [b], one in rupees and one not, are the same sum in two currencies. */
    fun isSameSum(t: String, a: Money, b: Money): Boolean {
        if (a.isRupees == b.isRupees || listOf(a, b).any { !it.isRupees && it.hundredths == null }) return false
        val (first, second) = if (a.range.first < b.range.first) a to b else b to a
        if (first.range.last >= second.range.first) return false
        val between = t.substring(first.range.last + 1, second.range.first)
        if (JOINED.matches(between)) return true
        return CONVERTED.containsMatchIn(between) && !ANOTHER.containsMatchIn(between)
    }

    /** What an amount adds to rupee totals, and the same sum in another currency when the message states one. */
    data class StatedAmount(val rupees: Paise, val foreign: ForeignAmount?)

    /**
     * The one place that decides whether an amount is rupees or not (8.8), for every parser: the message does, by the mark
     * at the amount. [value] is the parser's reading in hundredths. [claimed], the currency it names if any, only chooses
     * between two figures with the same digits. Null when the currency or the value cannot be told for certain.
     */
    fun amount(t: String, figures: List<Money>, value: Long, claimed: String?): StatedAmount? {
        val foreignSeen = figures.any { !it.isRupees }
        val read = figures.filter { reads(t, it, value) && !(foreignSeen && isRate(t, it)) }
        // No mark at the number: rupees, unless another currency is about.
        if (read.isEmpty()) return StatedAmount(Paise(value), null).takeIf { !foreignSeen && (claimed == null || claimed == "INR") }
        val same = read.filter { it.currency == claimed }.ifEmpty { read }
        if (same.distinctBy { it.currency to it.hundredths }.size != 1) return null
        val figure = same.firstOrNull { counterpart(t, figures, it) != null } ?: same[0]
        val other = counterpart(t, figures, figure)
        val (rupees, foreign) = if (figure.isRupees) figure to other else other to figure
        if (foreign == null) return StatedAmount(Paise(value), null)
        val paise = rupees?.let { FieldConversion.claimedAmount(t.substring(it.number)) }
        return StatedAmount(
            Paise(paise ?: 0L),
            ForeignAmount(foreign.hundredths ?: return null, foreign.currency ?: return null, RupeeSource.STATED.takeIf { paise != null }),
        )
    }

    /** False when [value], a balance or a due, stands in the message only with another currency's mark. */
    fun inRupees(t: String, figures: List<Money>, value: Long): Boolean =
        figures.filter { reads(t, it, value) }.let { read -> read.isEmpty() || read.any { it.isRupees } }

    /** A template reads "14,50" by the rupee rules; the figure it stood on is still the one with those digits. */
    private fun reads(t: String, figure: Money, value: Long) =
        figure.hundredths == value || FieldConversion.claimedAmount(t.substring(figure.number)) == value

    /** The other figure of the sum [figure] states, when exactly one is. */
    private fun counterpart(t: String, figures: List<Money>, figure: Money): Money? =
        figures.filter { it !== figure && isSameSum(t, figure, it) }.singleOrNull()

    private val INTERNATIONAL = Regex(
        """\b${rules.any(WordList.INTERNATIONAL_WORDS)} ?\.? ?(?:(?:card|pos|online|atm|e-?com(?:merce)?|debit|credit) )?""" +
            """(?:${rules.any(WordList.TXN_NOUNS)}|purchase|spend|payment|withdrawal|usage)\b""",
    )

    /** "Enable international transaction", "for intl txn call": about a service, not this payment. */
    private val ABOUT_A_SERVICE = Regex("""\b${rules.any(WordList.SERVICE_WORDS)}\b[^.]*$""")

    /** True when the message calls the transaction international: beside its amount, or in a short line of its own. */
    fun saysInternational(t: String): Boolean = lexicon.sentences(t).any { range ->
        val s = t.substring(range)
        INTERNATIONAL.findAll(s).any { m ->
            (lexicon.figures(s).isNotEmpty() || s.length <= SHORT) && !ABOUT_A_SERVICE.containsMatchIn(s.substring(maxOf(0, m.range.first - 30), m.range.first))
        }
    }

    private companion object {
        const val SHORT = 40
    }
}
