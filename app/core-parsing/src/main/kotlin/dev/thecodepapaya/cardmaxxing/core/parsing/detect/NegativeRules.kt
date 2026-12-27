package dev.thecodepapaya.cardmaxxing.core.parsing.detect

/**
 * The negative rules of phone-data-model.md 8.5: a payment that failed, or that has not happened yet, is not an
 * event. One implementation for the detector (every sender), the admission gate and the structural extractor.
 *
 * A marker counts only in a sentence that holds a money figure, so a footer ("Not you? Call us to block your
 * card", "never share your OTP") changes nothing. A message these rules drop is never stored, so they lean towards
 * keeping: when another money sentence states a completed transaction with no marker of its own, it is unclear
 * which payment the marker is about, and the message is kept.
 */
object NegativeRules {

    enum class Verdict {
        /** No rule applies. */
        NONE,

        /** The payment failed: declined, unsuccessful, blocked, cancelled, insufficient funds. Not an event. */
        FAILED,

        /**
         * The payment has not happened: "will be debited", "can be credited", scheduled, a mandate set up, a request received,
         * initiated. Never a spend, refund or payment received; it may still be a due reminder.
         */
        NOT_YET,
    }

    private val FAILED = Regex(
        """\b(?:declined|failed|unsuccessful|not successful|not processed|could not be|couldn['’]?t be|unable to|""" +
            """was blocked|is blocked|cancelled|canceled|rejected|not completed|insufficient)\b""",
    )
    private val WILL_BE = Regex(
        """\b(?:will|to|shall|can|may|could|would|might|should) (?:be|get) (?:[a-z]+ ){0,2}?(?:auto[- ]?)?(?:debited|credited|charged|deducted|processed|refunded|reversed)\b""",
    )

    /** "Rs 500 will be received in your A/c XX1234", "will be sent from …". */
    private val WILL_MOVE = Regex("""\b(?:will|to|shall) be (?:auto[- ]?)?(?:(?:sent|paid|withdrawn|transferred) from|received|deposited)\b""")
    private val SCHEDULED = Regex("""\bis scheduled\b|\bscheduled for\b""")
    private val MANDATE = Regex("""\bmandate\b""")
    private val MANDATE_STATE = Regex("""\b(?:created|registered|set up|setup|approved)\b""")
    private val REQUEST = Regex("""\brequest\b""")
    private val REQUEST_STATE = Regex("""\b(?:received|raised)\b""")
    private val INITIATED = Regex("""\binitiated\b""")
    private val PAST_CREDIT = Regex("""\b(?:credited|refunded|reversed)\b""")

    /** [folded] is the canonical text after [Lexicon.fold]. */
    fun check(folded: String): Verdict {
        var failed = false
        var notYet = false
        for (range in Lexicon.sentences(folded)) {
            val s = beforeFooter(folded.substring(range))
            if (!Lexicon.mentionsMoney(s)) continue
            val sFailed = FAILED.containsMatchIn(s)
            val sNotYet = isNotYet(s)
            if (!sFailed && !sNotYet) {
                if (Lexicon.hasCompletedVerb(s)) return Verdict.NONE
                continue
            }
            failed = failed || sFailed
            notYet = notYet || sNotYet
        }
        // "Refund for your failed payment has been credited" is a refund, not a failure.
        if (failed && !hasCompletedCredit(folded)) return Verdict.FAILED
        return if (notYet) Verdict.NOT_YET else Verdict.NONE
    }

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
            Lexicon.labels(folded).none { it.label in BILL_LABELS }

    private val BILL_LABELS = setOf(Lexicon.Label.TOTAL_DUE, Lexicon.Label.MINIMUM_DUE, Lexicon.Label.OUTSTANDING)
    private val BILL = Regex("""\b(?:${Lexicon.STATEMENT_WORD}|bill|dues)\b""")

    /** "Rs 500 debited from A/c XX1234, if unable to recognise call us": what follows the payment is about something else. */
    internal val FOOTER = Regex("""\b(?:if|in case|not (?:you|u|done by|by you))\b""")

    /** The part of the sentence [s] that states the payment, without a footer that runs on from it. */
    fun beforeFooter(s: String): String =
        FOOTER.findAll(s).map { s.substring(0, it.range.first) }
            .firstOrNull(::tellsPayment) ?: s

    /** "Rs 500 debited from A/c XX1234 by NEFT, to be received in 2 hours": the money has left, whatever follows. */
    private fun tellsPayment(s: String): Boolean = Lexicon.mentionsMoney(s) && Lexicon.hasCompletedVerb(s)

    private fun isNotYet(s: String): Boolean =
        WILL_BE.containsMatchIn(s) ||
            WILL_MOVE.find(s)?.let { !tellsPayment(s.substring(0, it.range.first)) } == true ||
            SCHEDULED.containsMatchIn(s) ||
            (MANDATE.containsMatchIn(s) && MANDATE_STATE.containsMatchIn(s)) ||
            (REQUEST.containsMatchIn(s) && REQUEST_STATE.containsMatchIn(s)) ||
            (INITIATED.containsMatchIn(s) && !Lexicon.hasCompletedVerb(s))

    /** A credit verb in the past tense anywhere in the message, not one that follows "will be" or "to be". */
    private fun hasCompletedCredit(t: String): Boolean {
        val future = WILL_BE.findAll(t).map { it.range }.toList()
        return PAST_CREDIT.findAll(t).any { m -> future.none { m.range.first in it } }
    }
}
