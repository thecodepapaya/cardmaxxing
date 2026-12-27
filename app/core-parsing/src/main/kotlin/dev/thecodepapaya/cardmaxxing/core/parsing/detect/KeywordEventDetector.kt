package dev.thecodepapaya.cardmaxxing.core.parsing.detect

import dev.thecodepapaya.cardmaxxing.core.model.EventType
import dev.thecodepapaya.cardmaxxing.core.parsing.wallet.UnlistedWallet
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
 *    yet ("will be debited", a mandate set up) is none of the events that need a money figure, so it can still be a
 *    statement or a due reminder ([NegativeRules], phone-data-model.md 8.5). These apply to every sender. A message
 *    dropped here is never stored, so these rules lean towards keeping messages.
 *    Money moved in a wallet the pack does not list is none either ([UnlistedWallet]).
 * 3. Event rules, first match wins, in this order: lounge voucher, terms change, statement, EMI conversion,
 *    reward points, fee, refund, due reminder, spend, payment received, balance update. Money events
 *    (spend, refund, payment received, fee, EMI, balance) also need a money figure in the text.
 *
 * The words of a party's name decide nothing ([OwnWording]), and money that is only offered ([Lexicon.isOffer]) is no event.
 *
 * Pure. Rules return score 1.0 or 0.0. A bundled classifier can replace this class behind [EventDetector].
 */
class KeywordEventDetector(private val knownSenderKeys: Set<String>? = null) : EventDetector {

    override fun detect(senderKey: String, canonicalText: String): Detection {
        if (senderKey.isBlank()) return NOT_EVENT
        if (knownSenderKeys != null && senderKey !in knownSenderKeys) return NOT_EVENT
        val t = OwnWording.of(canonicalText)
        if (t.isBlank()) return NOT_EVENT
        if (Lexicon.deliversOtp(t) || UnlistedWallet.moved(canonicalText)) return NOT_EVENT
        val hasMoney = Lexicon.mentionsMoney(t)
        val moved = Lexicon.sentences(t).map { t.substring(it) }.filter { Lexicon.hasCompletedVerb(it) }
        // Every payment it states is one it offers: nothing happened.
        if (moved.isNotEmpty() && moved.all { Lexicon.mentionsMoney(it) && Lexicon.isOffer(it) }) return NOT_EVENT
        val strongMoneyEvent = hasMoney && moved.isNotEmpty() && INSTRUMENT_WORD.containsMatchIn(t)
        if (!strongMoneyEvent && Lexicon.hasPromotionalWording(t)) return NOT_EVENT
        val negative = NegativeRules.check(t)
        if (negative == NegativeRules.Verdict.FAILED) return NOT_EVENT
        val notYet = negative == NegativeRules.Verdict.NOT_YET
        if (notYet && NegativeRules.isDebitToCome(t)) return NOT_EVENT
        for (rule in RULES) {
            if (rule.needsMoney && (!hasMoney || notYet)) continue
            if (rule.matches(t)) return Detection(likelyEvent = true, type = rule.type, score = 1.0f)
        }
        return NOT_EVENT
    }

    /** [named]: a payment this way that only a noun tells matches too ([Lexicon.namesPayment]). */
    private class Rule(val type: EventType, val needsMoney: Boolean, vararg patterns: String, private val named: Lexicon.Direction? = null) {
        private val all: List<Regex> = patterns.map { Regex(it) }

        fun matches(t: String): Boolean = all.all { it.containsMatchIn(t) } || (named != null && Lexicon.namesPayment(t, named))
    }

    private companion object {
        val NOT_EVENT = Detection(likelyEvent = false, type = null, score = 0.0f)

        val INSTRUMENT_WORD = Regex("""\b(?:card|cards|cc|a/c|ac|acc|acct|account|vpa|upi)\b""")

        val RULES = listOf(
            Rule(EventType.LOUNGE_VOUCHER_ISSUED, false, """\blounge""", """voucher|\bpass\b|access code|\bcode\b"""),
            Rule(
                EventType.TERMS_CHANGE, false,
                """w\.?e\.?f\.?\b|with effect from|\brevis(?:ed|ion)\b|changes? (?:to|in) (?:the )?(?:terms|fees|charges|features|benefits)|""" +
                    """will be (?:capped|revised|changed|discontinued|updated|levied)|terms and conditions (?:are|have been|will be)|effective from""",
            ),
            Rule(
                EventType.STATEMENT_GENERATED, false, """\b(?:statement|stmt)\b""",
                """generated|is ready|ready|available|has been sent|e-?mailed|dispatched|total (?:amount |amt )?due|min(?:imum)?\.? (?:amt |amount )?due""",
            ),
            Rule(EventType.EMI_CONVERSION, true, """\bemis?\b""", """convert|booked|conversion"""),
            Rule(EventType.REWARD_POINTS_CREDITED, false, """\bpoints?\b""", """credited|earned|added|awarded"""),
            Rule(
                EventType.FEE_CHARGED, true, """\b(?:fee|fees|charges?|penalty|interest|gst|surcharge)\b""",
                """charged|levied|debited|applied|billed|imposed""",
            ),
            Rule(EventType.REFUND, true, """\brefund|\brevers(?:ed|al)\b|\bcredited back\b"""),
            Rule(EventType.DUE_REMINDER, false, """due (?:on|by|before|date)|is due|payment due|\breminder\b|overdue|pay (?:by|before)|payable (?:on|by|before)|last date"""),
            Rule(
                EventType.SPEND, true,
                """\bspent\b|\bdebited\b|\bwithdrawn\b|\bwithdrawal\b|\bwdl\b|\bsent\b|\bpaid\b|\bpurchase\b|\btxn of\b|\btransaction of\b|""" +
                    """\b(?:used|swiped) (?:for|at)\b|\bthank(?:s| you) for using\b|\bcharged\b|\bdebit of\b|\bdr\b""",
                named = Lexicon.Direction.OUT,
            ),
            Rule(EventType.PAYMENT_RECEIVED, true, """\bcredited\b|\breceived\b|\bdeposited\b|\bcredit of\b|\bcr\b""", named = Lexicon.Direction.IN),
            Rule(
                EventType.BALANCE_UPDATE, true,
                """(?:avl|avbl|available|closing|current|ledger)\.? (?:bal|balance|limit|lmt|credit limit)\b|""" +
                    """\bbal(?:ance)? (?:is|in|of|as)\b|\boutstanding\b|\bcredit limit\b""",
            ),
        )
    }
}
