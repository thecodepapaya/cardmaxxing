package dev.thecodepapaya.cardmaxxing.core.parsing.detect

import dev.thecodepapaya.cardmaxxing.core.model.EventType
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
 *    rewards!" footers do not hide a real spend. A message dropped here is never stored, so these rules lean
 *    towards keeping messages.
 * 3. Event rules, first match wins, in this order: lounge voucher, terms change, statement, EMI conversion,
 *    reward points, fee, refund, due reminder, spend, payment received, balance update. Money events
 *    (spend, refund, payment received, fee, EMI, balance) also need a money figure in the text.
 *
 * Pure. Rules return score 1.0 or 0.0. A bundled classifier can replace this class behind [EventDetector].
 */
class KeywordEventDetector(private val knownSenderKeys: Set<String>? = null) : EventDetector {

    override fun detect(senderKey: String, canonicalText: String): Detection {
        if (senderKey.isBlank()) return NOT_EVENT
        if (knownSenderKeys != null && senderKey !in knownSenderKeys) return NOT_EVENT
        val t = canonicalText.lowercase()
        if (t.isBlank()) return NOT_EVENT
        if (OTP_DELIVERY.any { it.containsMatchIn(t) }) return NOT_EVENT
        val hasMoney = MONEY.containsMatchIn(t)
        val strongMoneyEvent = hasMoney && TXN_VERB.containsMatchIn(t) && INSTRUMENT_WORD.containsMatchIn(t)
        if (!strongMoneyEvent && PROMO.containsMatchIn(t)) return NOT_EVENT
        for (rule in RULES) {
            if (rule.needsMoney && !hasMoney) continue
            if (rule.all.all { it.containsMatchIn(t) }) return Detection(likelyEvent = true, type = rule.type, score = 1.0f)
        }
        return NOT_EVENT
    }

    private class Rule(val type: EventType, val needsMoney: Boolean, vararg patterns: String) {
        val all: List<Regex> = patterns.map { Regex(it) }
    }

    private companion object {
        val NOT_EVENT = Detection(likelyEvent = false, type = null, score = 0.0f)

        private const val OTP_WORD =
            """(?:\botp\b|one[- ]time password|verification code|security code|\bpasscode\b|\bauth(?:entication)? code\b)"""
        private const val CODE = """[0-9]{4,8}\b"""

        /** Shapes that deliver a code. Warnings such as "do not share your OTP/PIN" match none of them. */
        val OTP_DELIVERY = listOf(
            // "123456 is your OTP", "123456 is the one-time password", "use 4411 as OTP"
            Regex("""\b$CODE (?:is|as) (?:your |the |ur )?$OTP_WORD"""),
            // "OTP is 123456", "OTP: 123456", "OTP - 123456", "your verification code is 4411"
            Regex("""$OTP_WORD ?(?:is|:|-|=) ?$CODE"""),
            // "OTP for txn of Rs.2,500.00 on card 4821 is 123456"
            Regex("""$OTP_WORD (?:for|to) [^\n]{0,100}? is:? $CODE"""),
            // "Use one-time password 4411 to log in", "enter OTP 123456"
            Regex("""\b(?:use|enter) (?:the |your )?$OTP_WORD:? $CODE"""),
        )
        val PROMO = Regex(
            """pre-?approved|apply now|click here|limited period|\bhurry\b|offer valid|exclusive offer|get up to|""" +
                """\bupto [0-9]+% off|loan of up to|eligible for a\b|upgrade now|avail now|shop now|book now|\buse code\b|""" +
                """\bwin\b|congratulations! you are eligible|instant loan""",
        )
        val TXN_VERB = Regex(
            """\b(?:spent|debited|credited|withdrawn|paid|sent|received|deposited|refunded|reversed|charged|purchase|txn of|transaction of)\b""",
        )
        val INSTRUMENT_WORD = Regex("""\b(?:card|cards|cc|a/c|ac|acct|account|vpa|upi)\b""")
        val MONEY = Regex("""(?:\brs\.?|\binr|₹|\busd|\beur|\bgbp|\baed) ?[0-9]|[0-9][0-9,]*\.[0-9]{2}\b|[0-9] ?(?:inr|rs\b)""")

        val RULES = listOf(
            Rule(EventType.LOUNGE_VOUCHER_ISSUED, false, """\blounge""", """voucher|\bpass\b|access code|\bcode\b"""),
            Rule(
                EventType.TERMS_CHANGE, false,
                """w\.?e\.?f\.?\b|with effect from|\brevis(?:ed|ion)\b|changes? (?:to|in) (?:the )?(?:terms|fees|charges|features|benefits)|""" +
                    """will be (?:capped|revised|changed|discontinued|updated|levied)|terms and conditions (?:are|have been|will be)|effective from""",
            ),
            Rule(
                EventType.STATEMENT_GENERATED, false, """\bstatement\b""",
                """generated|is ready|ready|available|has been sent|e-?mailed|dispatched|total (?:amount |amt )?due|min(?:imum)?\.? (?:amt |amount )?due""",
            ),
            Rule(EventType.EMI_CONVERSION, true, """\bemis?\b""", """convert|booked|conversion"""),
            Rule(EventType.REWARD_POINTS_CREDITED, false, """\bpoints?\b""", """credited|earned|added|awarded"""),
            Rule(
                EventType.FEE_CHARGED, true, """\b(?:fee|fees|charges?|penalty|interest|gst|surcharge)\b""",
                """charged|levied|debited|applied|billed|imposed""",
            ),
            Rule(EventType.REFUND, true, """\brefund|\brevers(?:ed|al)\b"""),
            Rule(EventType.DUE_REMINDER, false, """due (?:on|by|date)|is due|payment due|\breminder\b|overdue|pay by|payable by|last date"""),
            Rule(
                EventType.SPEND, true,
                """\bspent\b|\bdebited\b|\bwithdrawn\b|\bwithdrawal\b|\bsent\b|\bpaid\b|\bpurchase\b|\btxn of\b|\btransaction of\b|""" +
                    """\bused (?:for|at)\b|\bcharged\b|\bdebit of\b|\bdr\b""",
            ),
            Rule(EventType.PAYMENT_RECEIVED, true, """\bcredited\b|\breceived\b|\bdeposited\b|\bcredit of\b|\bcr\b"""),
            Rule(
                EventType.BALANCE_UPDATE, true,
                """(?:avl|avbl|available|closing|current|ledger)\.? (?:bal|balance|limit|lmt|credit limit)\b|""" +
                    """\bbalance (?:is|in|of|as)\b|\boutstanding\b|\bcredit limit\b""",
            ),
        )
    }
}
