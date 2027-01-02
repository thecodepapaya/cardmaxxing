package dev.thecodepapaya.cardmaxxing.core.parsing.detect

import dev.thecodepapaya.cardmaxxing.core.model.AccountKind
import dev.thecodepapaya.cardmaxxing.core.model.Paise
import dev.thecodepapaya.cardmaxxing.core.parsing.rules.FixedWords
import dev.thecodepapaya.cardmaxxing.core.parsing.rules.ParseRules
import dev.thecodepapaya.cardmaxxing.core.parsing.rules.WordList
import dev.thecodepapaya.cardmaxxing.core.parsing.template.FieldConversion
import dev.thecodepapaya.cardmaxxing.core.parsing.template.Normalization

/**
 * The kind of account a message prints with an account's own ending (phone-data-model.md 8.7, "Kind of account", P101):
 * "PPF A/c XX1234", "A/c XX1234 (PPF)". The words must touch the account word or the ending, so "FD opened from A/c XX1234"
 * says nothing of XX1234, and "PPF or FD A/c XX1234" nothing at all. It labels an account and decides nothing else: whether
 * a message is about money, and whose, is never asked here.
 */
class AccountKindWords(rules: ParseRules, private val lexicon: Lexicon, private val negative: NegativeRules) {
    /** [ending]: 3 to 6 digits, as an account is known by. */
    data class Said(val ending: String, val kind: AccountKind)

    /** Money that came into an account the message names by its kind alone: "Rs 500.00 deposited in your PPF A/c". */
    data class Deposit(val kind: AccountKind, val amount: Paise)

    private class Place(val kind: AccountKind, val before: Regex, val after: Regex, val unnumbered: Regex, val words: Regex)

    private val any = rules.any(*LISTS.values.toTypedArray())
    private val mentioned = Regex("""\b$any\b""")
    private val places = LISTS.map { (kind, list) ->
        val words = rules.any(list)
        val named = """(?<![a-z0-9/&'’\-])(?<!\b(?:or|and) )$words(?: ?\($any\))?(?: scheme)?[ \-]?$ACCOUNT"""
        Place(
            kind,
            before = Regex("""$named(?: ?(?:no|number)\b)?[ .:\-]*$"""),
            after = Regex("""^ ?\($words(?: scheme)?(?: $ACCOUNT)?\)"""),
            unnumbered = Regex("""$named(?![a-z0-9/])"""),
            words = Regex("""\b$words\b"""),
        )
    }

    /** What [body] says, each ending once; an ending it calls two things is left out. */
    fun of(body: String): List<Said> {
        val text = Lexicon.fold(Normalization.canonicalText(body))
        if (!mentioned.containsMatchIn(text)) return emptyList()
        return lexicon.maskedTails(text).mapNotNull { tail ->
            val ending = FieldConversion.accountSuffix(text.substring(tail.digits)) ?: return@mapNotNull null
            val before = text.substring(0, tail.range.first)
            val after = text.substring(tail.digits.last + 1)
            places.filter { it.before.containsMatchIn(before) || it.after.containsMatchIn(after) }.map { Said(ending, it.kind) }
        }.flatten().distinct().groupBy { it.ending }.values.mapNotNull { it.singleOrNull() }
    }

    /**
     * The deposit [body] tells when it prints no ending at all: one kind, one amount in rupees, only completed verbs of money in, and the
     * account of that kind is the only one named and the one the money went into: "maturity of your FD A/c credited" is about another.
     * It does not say which account, so it labels one only beside the bank's own report of the same credit (8.7). Null for the rest.
     */
    fun depositOf(body: String): Deposit? {
        val text = Lexicon.fold(Normalization.canonicalText(body))
        if (!mentioned.containsMatchIn(text) || lexicon.maskedTails(text).isNotEmpty()) return null
        val place = places.filter { it.words.containsMatchIn(text) }.singleOrNull() ?: return null
        val account = place.unnumbered.findAll(text).singleOrNull()?.range ?: return null
        if (lexicon.instrumentWords(text).any { it.range.first !in account }) return null
        val figure = lexicon.figures(text).singleOrNull()?.takeIf { it.isRupees } ?: return null
        val verbs = lexicon.verbs(text)
        if (verbs.isEmpty() || verbs.any { it.direction != Lexicon.Direction.IN || !it.completed }) return null
        if (verbs.none { went(text, it.range, into = account) }) return null
        if (negative.mentionsFailure(text) || negative.check(text) != NegativeRules.Verdict.NONE || negative.isCreditUnmade(text)) return null
        return FieldConversion.claimedAmount(text.substring(figure.number))?.takeIf { it > 0 }?.let { Deposit(place.kind, Paise(it)) }
    }

    /** True when the money of the verb at [verb] went into the account named at [into]: "credited to your PPF A/c", "Your PPF A/c is credited". */
    private fun went(text: String, verb: IntRange, into: IntRange): Boolean =
        if (verb.first < into.first) {
            INTO.matches(text.substring(verb.last + 1, into.first))
        } else {
            verb.first > into.last && IS.matches(text.substring(into.last + 1, verb.first)) && BEGINS.containsMatchIn(text.substring(0, into.first))
        }

    private companion object {
        /** Words after which an account is not where the money of the verb before them went. */
        const val ELSEWHERE = "to|into|in|from|for|of|by|via|against|towards|toward|with|upon|after|linked|and|or|as"

        /** Between the verb and the account: the first "to" or "in" after the verb leads to it. */
        val INTO = Regex("""^ (?:(?!(?:$ELSEWHERE)\b)[^ .!?;]+ ){0,4}(?:to|into|in) (?:(?!(?:$ELSEWHERE|on)\b)[a-z&'’\-]+ ){0,4}$""")

        /** Between the account and the verb. */
        val IS = Regex("""^ (?:(?:is|was|has|has been) )?(?:(?:now|successfully) )?$""")

        /** The account begins the sentence: "Hello, your PPF A/c", not "interest on your PPF A/c". */
        val BEGINS = Regex("""(?:^|[.,:;!?\-] ?)(?:(?:dear|hello|hi)(?: customer)? )?(?:(?:your|ur|the) )?$""")

        val ACCOUNT = "(?:${FixedWords.ACCOUNT_WORDS}|acc)"
        val LISTS = mapOf(
            AccountKind.PPF to WordList.PPF_ACCOUNTS,
            AccountKind.SUKANYA_SAMRIDDHI to WordList.SSY_ACCOUNTS,
            AccountKind.RECURRING_DEPOSIT to WordList.RD_ACCOUNTS,
            AccountKind.FIXED_DEPOSIT to WordList.FD_ACCOUNTS,
        )
    }
}
