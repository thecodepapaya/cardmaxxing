package dev.thecodepapaya.cardmaxxing.core.parsing.detect

import dev.thecodepapaya.cardmaxxing.core.model.EventType
import dev.thecodepapaya.cardmaxxing.core.parsing.rules.FixedWords
import dev.thecodepapaya.cardmaxxing.core.parsing.rules.WordList
import dev.thecodepapaya.cardmaxxing.core.parsing.rules.Wording
import dev.thecodepapaya.cardmaxxing.core.ports.Detection
import dev.thecodepapaya.cardmaxxing.core.ports.EventDetector

/**
 * Likely-event detection by sender and keyword rules (D22, D34, D51). Runs only on messages no template matched,
 * and decides whether the on-device LLM or backend templating should see them, and with which event type as a hint.
 *
 * Order of decisions:
 * 1. Sender: a blank key, or a key outside [knownSenderKeys] when that set is given, is not an event.
 * 2. Negative rules. One-time passwords: only OTP-delivery shapes ("123456 is your OTP", "OTP is 123456",
 *    "OTP for txn of Rs.500 is 123456", "OTP: 123456"), so a transactional SMS with a "never share your OTP/PIN"
 *    footer is still an event. Promotional wording: only when no strong money event matched (a money figure, a
 *    spent/debited/credited-style verb and card or account wording), so "To dispute click here" or "Win exciting
 *    rewards!" footers do not hide a real spend. A payment that failed is not an event; one that has not happened
 *    yet ("will be debited", a mandate set up, "credited back if the order is cancelled") is none of the events that need a money figure, so it can still be a
 *    statement or a due reminder ([NegativeRules], phone-data-model.md 8.5). These apply to every sender. A message
 *    dropped here is never stored, so these rules lean towards keeping messages.
 *    Money moved in a wallet the pack does not list is none either ([dev.thecodepapaya.cardmaxxing.core.parsing.wallet.UnlistedWallet]).
 * 3. Event rules, first match wins, in this order: lounge voucher, terms change, statement, EMI conversion,
 *    reward points, fee, refund, due reminder, spend, payment received, balance update. Money events
 *    (spend, refund, payment received, fee, EMI, balance) also need a money figure in the text.
 *
 * The words of a party's name decide nothing ([OwnWording]), and money that is only offered ([Lexicon.isOffer]) is no event.
 *
 * Pure. Rules return score 1.0 or 0.0. A bundled classifier can replace this class behind [EventDetector].
 */
class KeywordEventDetector(wording: Wording, private val knownSenderKeys: Set<String>? = null) : EventDetector {
    private val lexicon = wording.lexicon
    private val negativeRules = wording.negativeRules
    private val ownWording = wording.ownWording
    private val unlistedWallet = wording.unlistedWallet

    override fun detect(senderKey: String, canonicalText: String): Detection {
        if (senderKey.isBlank()) return NOT_EVENT
        if (knownSenderKeys != null && senderKey !in knownSenderKeys) return NOT_EVENT
        val t = ownWording.of(canonicalText)
        if (t.isBlank()) return NOT_EVENT
        if (lexicon.deliversOtp(t) || unlistedWallet.moved(canonicalText)) return NOT_EVENT
        val hasMoney = lexicon.mentionsMoney(t)
        val moved = lexicon.sentences(t).map { t.substring(it) }.filter { lexicon.hasCompletedVerb(it) }
        // Every payment it states is one it offers: nothing happened.
        if (moved.isNotEmpty() && moved.all { lexicon.mentionsMoney(it) && lexicon.isOffer(it) }) return NOT_EVENT
        val strongMoneyEvent = hasMoney && moved.isNotEmpty() && INSTRUMENT_WORD.containsMatchIn(t)
        if (!strongMoneyEvent && lexicon.hasPromotionalWording(t)) return NOT_EVENT
        val negative = negativeRules.check(t)
        if (negative == NegativeRules.Verdict.FAILED) return NOT_EVENT
        val notYet = negative == NegativeRules.Verdict.NOT_YET
        if (notYet && negativeRules.isDebitToCome(t)) return NOT_EVENT
        val unmade = negativeRules.isCreditUnmade(t)
        for (rule in RULES) {
            if (unmade && (rule.type == EventType.REFUND || rule.type == EventType.PAYMENT_RECEIVED)) continue
            if (rule.needsMoney && (!hasMoney || notYet)) continue
            if (rule.matches(t)) return Detection(likelyEvent = true, type = rule.type, score = 1.0f)
        }
        return NOT_EVENT
    }

    /** [named]: a payment this way that only a noun tells matches too ([Lexicon.namesPayment]). */
    private inner class Rule(val type: EventType, val needsMoney: Boolean, vararg patterns: String, private val named: Lexicon.Direction? = null) {
        private val all: List<Regex> = patterns.map { Regex(it) }

        fun matches(t: String): Boolean = all.all { it.containsMatchIn(t) } || (named != null && lexicon.namesPayment(t, named))
    }

    private val INSTRUMENT_WORD = Regex("""\b${FixedWords.PAYMENT_MEANS}\b""")

    private val RULES = wording.rules.let { rules ->
        listOf(
            Rule(EventType.LOUNGE_VOUCHER_ISSUED, false, """\blounge""", """${rules.any(WordList.VOUCHER_SIGNS)}|\bpass\b|\bcode\b"""),
            Rule(
                EventType.TERMS_CHANGE, false,
                """w\.?e\.?f\.?\b|\brevis(?:ed|ion)\b|changes? (?:to|in) (?:the )?(?:terms|fees|charges|features|benefits)|""" +
                    """${rules.any(WordList.TERMS_SIGNS)}""",
            ),
            Rule(
                EventType.STATEMENT_GENERATED, false, """\b(?:statement|stmt)\b""",
                """${rules.any(WordList.STATEMENT_SIGNS)}|total (?:amount |amt )?due|min(?:imum)?\.? (?:amt |amount )?due""",
            ),
            Rule(EventType.EMI_CONVERSION, true, """\bemis?\b""", """${rules.any(WordList.EMI_SIGNS)}"""),
            Rule(EventType.REWARD_POINTS_CREDITED, false, """\bpoints?\b""", """${rules.any(WordList.POINTS_SIGNS)}"""),
            Rule(
                EventType.FEE_CHARGED, true, """\b${rules.any(WordList.FEE_WORDS)}\b""",
                """${rules.any(WordList.FEE_SIGNS)}""",
            ),
            Rule(EventType.REFUND, true, """\brefund|\b${rules.any(WordList.MONEY_BACK, WordList.BACK_NOUNS)}\b"""),
            Rule(EventType.DUE_REMINDER, false, """${rules.any(WordList.DUE_CUES, WordList.DUE_SIGNS)}|\breminder\b"""),
            Rule(
                EventType.SPEND, true,
                """\b${rules.any(WordList.MONEY_OUT, WordList.WITHDRAWAL_NOUNS)}\b|\b${rules.any(WordList.CARD_USED)} (?:for|at)\b|""" +
                    """\bthank(?:s| you) for using\b|\bdebit of\b|\bdr\b""",
                named = Lexicon.Direction.OUT,
            ),
            Rule(EventType.PAYMENT_RECEIVED, true, """\b${rules.any(WordList.MONEY_IN)}\b|\bcredit of\b|\bcr\b""", named = Lexicon.Direction.IN),
            Rule(
                EventType.BALANCE_UPDATE, true,
                """${rules.any(WordList.BALANCE_SIGNS)}\.? (?:${rules.any(WordList.BALANCE_WORDS, WordList.LIMIT_WORDS)}|credit limit)\b|""" +
                    """\b${rules.any(WordList.BALANCE_WORDS)} (?:is|in|of|as)\b|\b${rules.any(WordList.OUTSTANDING_WORDS)}\b|\bcredit limit\b""",
            ),
        )
    }

    private companion object {
        val NOT_EVENT = Detection(likelyEvent = false, type = null, score = 0.0f)
    }
}
