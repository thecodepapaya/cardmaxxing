package dev.thecodepapaya.cardmaxxing.core.parsing.detect

import dev.thecodepapaya.cardmaxxing.core.parsing.rules.FixedWords
import dev.thecodepapaya.cardmaxxing.core.parsing.rules.ParseRules
import dev.thecodepapaya.cardmaxxing.core.parsing.rules.WordList

/**
 * The negative rules of phone-data-model.md 8.5: a payment that failed, or that has not happened yet, is not an
 * event. One implementation for the detector (every sender), the admission gate and the structural extractor.
 *
 * A marker counts only in a sentence that holds a money figure, so a footer ("Not you? Call us to block your
 * card", "never share your OTP") changes nothing. A message these rules drop is never stored, so they lean towards
 * keeping: when another money sentence states a completed transaction with no marker of its own, it is unclear
 * which payment the marker is about, and the message is kept.
 */
class NegativeRules(rules: ParseRules, private val lexicon: Lexicon) {

    enum class Verdict {
        /** No rule applies. */
        NONE,

        /** The payment failed: declined, unsuccessful, blocked, cancelled, insufficient funds. Not an event. */
        FAILED,

        /**
         * The payment has not happened: "will be debited", "can be credited", scheduled, a mandate set up, a request received,
         * initiated, or a credit told under a condition ([isConditional]). Never a spend, refund or payment received; it may still be a due reminder.
         */
        NOT_YET,
    }

    private val FAILED = Regex(
        """\b${rules.any(WordList.FAILED)}\b""",
    )

    /** A verb the pack adds to those of a payment is one that can still be to come, whether `future_verbs` has it or not. */
    private val FUTURE_VERB = ParseRules.oneOf(
        rules[WordList.FUTURE_VERBS] +
            (listOf(WordList.MONEY_OUT, WordList.MONEY_IN, WordList.MONEY_BACK).flatMap { rules[it] } - OWN_FORM),
    )
    private val WILL_BE = Regex(
        """\b${rules.any(WordList.FUTURE_AUXILIARIES)} (?:be|get) (?:[a-z]+ ){0,2}?(?:auto[- ]?)?$FUTURE_VERB\b""",
    )

    /** "Rs 500 will be received in your A/c XX1234", "will be sent from …". */
    private val WILL_MOVE = Regex("""\b(?:will|to|shall) be (?:auto[- ]?)?(?:(?:sent|paid|withdrawn|transferred) from|received|deposited)\b""")
    private val SCHEDULED = Regex("""\b${rules.any(WordList.SCHEDULED)}\b""")
    private val MANDATE = Regex("""\b${rules.any(WordList.MANDATE_WORDS)}\b""")
    private val MANDATE_STATE = Regex("""\b${rules.any(WordList.MANDATE_STATES)}\b""")
    private val REQUEST = Regex("""\b${rules.any(WordList.REQUEST_WORDS)}\b""")
    private val REQUEST_STATE = Regex("""\b${rules.any(WordList.REQUEST_STATES)}\b""")
    private val INITIATED = Regex("""\b${rules.any(WordList.INITIATED_WORDS)}\b""")
    private val PAST_CREDIT = Regex("""\b(?:credited|refunded|reversed)\b""")

    private val CONDITION = Regex(
        """(?<!\b(?:from|at|by|to) )\b${rules.any(WordList.CONDITIONS)}\b""" +
            // "less charges if any", "credited only once".
            """(?! (?:any|applicable)\b(?: ?[,.;)]|$))(?! (?:again|more)\b)(?!(?<=\bonce)[^a-z0-9]*$)""",
    )
    private val ADVICE = Regex("""\b${FixedWords.ADVICE}\b""")
    private val CONTINGENT = Regex("""\b(?:${FixedWords.CONTINGENT}|you (?:do not |don['’]t )?${FixedWords.CONTINGENT_ACTS})\b""")

    /**
     * True when the sentence [s] tells of money in or back only under a condition: "Rs 500 credited back to Card XX4321 if the order
     * is cancelled", "In case of cancellation, Rs 500 is refunded …". Not when it also states a payment out.
     */
    fun isConditional(s: String): Boolean {
        if (!CONDITION.containsMatchIn(s)) return false
        val credits = creditWords(s)
        if (credits.isEmpty() || !credits.all { isGoverned(s, it) }) return false
        return lexicon.verbs(s).filter { it.direction == Lexicon.Direction.OUT }.all { out ->
            // "If Rs 500 was debited, it is credited back", "Refund for your transaction of Rs 500 is credited if …".
            isGoverned(s, out, after = false) || REFUND_OF.containsMatchIn(s.substring(0, out.range.first))
        }
    }

    /**
     * True when [folded] speaks of money in or back and nowhere says that it came: each time it is still to come or under a
     * condition. Whoever read the message, it is then no refund and no payment received.
     */
    fun isCreditUnmade(folded: String): Boolean {
        if (listOf(CONDITION, WILL_BE, WILL_MOVE).none { it.containsMatchIn(folded) }) return false
        val said = lexicon.sentences(folded).map { folded.substring(it) }.flatMap { s -> creditWords(s).map { s to it } }
        val moved = said.filter { it.second.completed }.ifEmpty { said }
        return moved.isNotEmpty() && moved.all { (s, verb) -> isToCome(s, verb.range.first) || isGoverned(s, verb) }
    }

    /**
     * [verbs] of the sentence [s] without a promise that runs on from a payment out: "Rs 500 debited from A/c XX5566 at ACME STORE, if txn
     * fails amount will be refunded in 3 days" is a debit.
     */
    fun withoutPromise(s: String, verbs: List<Lexicon.Verb>): List<Lexicon.Verb> {
        val told = lexicon.verbs(beforeFooter(s)).filter { it.completed }
        if (told.isEmpty() || told.any { it.direction != Lexicon.Direction.OUT }) return verbs
        val promise = lexicon.verbs(s).drop(lexicon.verbs(beforeFooter(s)).size)
        if (promise.isEmpty() || promise.any { it.direction == Lexicon.Direction.OUT || !(isToCome(s, it.range.first) || isGoverned(s, it)) }) return verbs
        return verbs.filter { it.direction == Lexicon.Direction.OUT }
    }

    /** The verbs of money in or back; the nouns ("refund") only where there is no verb. */
    private fun creditWords(s: String): List<Lexicon.Verb> {
        val words = lexicon.verbs(s).filter { it.direction != Lexicon.Direction.OUT }
        return words.filter { it.completed }.ifEmpty { words }
    }

    private fun isToCome(s: String, at: Int): Boolean = (WILL_BE.findAll(s) + WILL_MOVE.findAll(s)).any { at in it.range }

    /**
     * Whether a condition before [verb], or [after] it, decides if it happened. None does when it leads to advice ([FixedWords.ADVICE]),
     * when it tells of the past ("when the order was cancelled"), or when the sentence says that the money came ("has been
     * refunded", "has refunded"). "On cancellation of your order" is only the reason, unless the verb is no more than a rule ([isRule]).
     */
    private fun isGoverned(s: String, verb: Lexicon.Verb, after: Boolean = true): Boolean = CONDITION.findAll(s).any { c ->
        if (c.range.first <= verb.range.last) governsNext(s, c, verb) else after && governsLast(s, c, verb)
    }

    /** "If the order is cancelled, Rs 500 is credited …". */
    private fun governsNext(s: String, c: MatchResult, verb: Lexicon.Verb): Boolean {
        val clause = s.substring(c.range.first, verb.range.first)
        if (ADVICE.containsMatchIn(clause) || PAST_TIME.containsMatchIn(clause)) return false
        if (ON_CANCELLATION.matches(c.value)) return isRule(s, verb)
        // "If your refund of Rs 500 has been credited by mistake, …": there the verb is a part of the condition.
        return !(CLAUSE_END.containsMatchIn(clause) && cameByForm(s, verb))
    }

    /**
     * "Rs 500 credited … if the order is cancelled". Most of what follows a payment is no condition of it ("check it when you log in", "if not
     * linked, update your PAN"), so it is one only when it names a thing the money can hang on ([FixedWords.CONTINGENT]), is
     * said of this verb and not of a clause between, has no result of its own ("if returned, charges will apply"), and no day or
     * reference of the payment stands before it.
     */
    private fun governsLast(s: String, c: MatchResult, verb: Lexicon.Verb): Boolean {
        if (cameByForm(s, verb) || EVIDENCE.containsMatchIn(s.substring(0, c.range.first))) return false
        val between = s.substring(verb.range.last + 1, c.range.first)
        if (OTHER_VERB.containsMatchIn(between) || between.split(CLAUSE_JOIN).drop(1).any { it.isNotBlank() && !ADVERBIAL.containsMatchIn(it) }) return false
        if (ON_CANCELLATION.matches(c.value)) return isRule(s, verb)
        val rest = s.substring(c.range.first)
        val told = rest.split(CLAUSE_END)
        val near = told.take(2).joinToString(",")
        return CONTINGENT.containsMatchIn(told[0]) && !PAST_TIME.containsMatchIn(rest) && !ADVICE.containsMatchIn(near) && !OWN_RESULT.containsMatchIn(near)
    }

    private fun cameByForm(s: String, verb: Lexicon.Verb): Boolean = HAS_BEEN.containsMatchIn(s.substring(0, verb.range.first))

    /** "Rs 500 is refunded", "gets credited", "will be refunded"; not "your A/c XX5566 is credited", which is how a bank tells what happened. */
    private fun isRule(s: String, verb: Lexicon.Verb): Boolean {
        if (isToCome(s, verb.range.first)) return true
        val before = s.substring(0, verb.range.first)
        return PRESENT.containsMatchIn(before) && !HOLDER_IS.containsMatchIn(before) && !EVIDENCE.containsMatchIn(s)
    }

    /** [folded] is the canonical text after [Lexicon.fold]. */
    fun check(folded: String): Verdict {
        var failed = false
        var notYet = false
        for (range in lexicon.sentences(folded)) {
            val s = beforeFooter(folded.substring(range))
            if (!lexicon.mentionsMoney(s)) continue
            if (isConditional(folded.substring(range))) {
                notYet = true
                continue
            }
            val sFailed = FAILED.containsMatchIn(s)
            val sNotYet = isNotYet(s)
            if (!sFailed && !sNotYet) {
                if (lexicon.hasCompletedVerb(s)) return Verdict.NONE
                continue
            }
            failed = failed || sFailed
            notYet = notYet || sNotYet
        }
        // "Refund for your failed payment has been credited" is a refund, not a failure.
        if (failed && !hasCompletedCredit(folded)) return Verdict.FAILED
        return if (notYet) Verdict.NOT_YET else Verdict.NONE
    }

    /** True when [folded] has a word of failure anywhere, whatever else it says; [check] lets a completed credit outweigh one. */
    fun mentionsFailure(folded: String): Boolean = FAILED.containsMatchIn(folded)

    private val WILL_BE_DEBITED = Regex(
        """\b(?:will|to|shall) be (?:[a-z]+ ){0,2}?(?:auto[- ]?)?(?:debited|deducted|charged) (?:from|on|to|using|via) """ +
            """(?:[a-z&.'’\-]+ ){0,8}?(?:(?:credit|debit)?cards?|cc)\b""",
    )

    /**
     * "Rs 500 for ACME PLUS to be debited from your Credit Card 4321 is due by …": notice of one debit to a card. A
     * message with a statement, a total or minimum due or an outstanding is a bill, and so may be one that an account will pay.
     */
    fun isDebitToCome(folded: String): Boolean =
        WILL_BE_DEBITED.containsMatchIn(folded) && !BILL.containsMatchIn(folded) &&
            lexicon.labels(folded).none { it.label in BILL_LABELS }

    private val BILL_LABELS = setOf(Lexicon.Label.TOTAL_DUE, Lexicon.Label.MINIMUM_DUE, Lexicon.Label.OUTSTANDING)
    private val BILL = Regex("""\b(?:${lexicon.STATEMENT_WORD}|bill|dues)\b""")

    /** The part of the sentence [s] that states the payment, without a footer that runs on from it. */
    fun beforeFooter(s: String): String =
        lexicon.FOOTER.findAll(s).map { s.substring(0, it.range.first) }
            .firstOrNull(::tellsPayment) ?: s

    /** "Rs 500 debited from A/c XX1234 by NEFT, to be received in 2 hours": the money has left, whatever follows. */
    private fun tellsPayment(s: String): Boolean = lexicon.mentionsMoney(s) && lexicon.hasCompletedVerb(s)

    private fun isNotYet(s: String): Boolean =
        WILL_BE.containsMatchIn(s) ||
            WILL_MOVE.find(s)?.let { !tellsPayment(s.substring(0, it.range.first)) } == true ||
            SCHEDULED.containsMatchIn(s) ||
            (MANDATE.containsMatchIn(s) && MANDATE_STATE.containsMatchIn(s)) ||
            (REQUEST.containsMatchIn(s) && REQUEST_STATE.containsMatchIn(s)) ||
            (INITIATED.containsMatchIn(s) && !lexicon.hasCompletedVerb(s))

    /** A credit verb in the past tense anywhere in the message, not one that follows "will be" or "to be" or is under a condition. */
    private fun hasCompletedCredit(t: String): Boolean {
        val future = WILL_BE.findAll(t).map { it.range }.toList()
        val conditional = lexicon.sentences(t).filter { isConditional(t.substring(it)) }
        return PAST_CREDIT.findAll(t).any { m -> (future + conditional).none { m.range.first in it } }
    }

    private companion object {
        val REFUND_OF = Regex("""\b(?:refund|reversal) (?:for|of|against|towards) (?:[a-z\-]+ ){0,4}$""")
        /** "Has been refunded", "was credited", "ACME STORE has refunded"; not "would have been". */
        val HAS_BEEN = Regex(
            """\b(?:(?<!\b(?:would|will|could|should|shall|might|may) )(?:has|have|had)(?: (?!not\b)[a-z]+)?(?: been)?|was|were) (?:(?!not\b)[a-z]+ )?$""",
        )
        val PAST_TIME = Regex(
            """^(?:when|once)\b[^,;]*(?:\b(?:was|were)\b|[a-z0-9] (?<!\b(?:is|are|be|been|being|gets|get|has|have|had|not|the|a|your) )""" +
                """(?:cancell?ed|returned|shopped|spent|paid|purchased|booked|matured|closed)\b)""",
        )
        val ON_CANCELLATION = Regex("""(?:up)?on cancellation""")
        val PRESENT = Regex("""\b(?:is|are|be|being|gets?|getting) (?:(?!not\b)[a-z]+ )?$""")
        val HOLDER_IS = Regex("""(?:(?:[x*•]|\.\.)[0-9]{3,18}|\bending (?:with |in )?[0-9]{3,18}) (?:is|are) (?:[a-z]+ )?$""")
        val CLAUSE_JOIN = Regex("""[,;](?![0-9])| and """)
        val ADVERBIAL = Regex("""^ ?(?:in|within|to|by|on|at|from|into|less|via|for|through|only)\b""")
        val OTHER_VERB = Regex("""\b(?:use|spend|enjoy|redeem|check|see|view|earn|update|submit|will|shall|may|can)\b""")
        val OWN_RESULT = Regex("""\b(?:will|shall|would|may|can|charges?|fees?|penalty)\b""")
        val CLAUSE_END = Regex("""[,;](?![0-9])""")
        val EVIDENCE = Regex(
            """\bon (?:[0-9]{1,2}[-/. ]?(?:[0-9]{2}|[a-z]{3})(?:[-/. ]?[0-9]{2,4})?|[0-9]{4}-[0-9]{2}-[0-9]{2})(?![0-9a-z])|\b(?:ref|refno|utr|rrn)\b""",
        )

        /**
         * Verbs [check] has a form of its own for ("will be received", "to be paid"), or that are not said of money to come in
         * this way. What the pack adds beside them is not in this list.
         */
        val OWN_FORM = setOf(
            "spent", "paid", "sent", "withdrawn", "purchase", "txn of", "transaction of", "received", "deposited", "credited back",
        )
    }
}
