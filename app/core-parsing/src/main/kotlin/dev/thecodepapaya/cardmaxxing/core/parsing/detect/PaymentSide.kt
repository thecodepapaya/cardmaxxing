package dev.thecodepapaya.cardmaxxing.core.parsing.detect

import dev.thecodepapaya.cardmaxxing.core.parsing.detect.Lexicon.Direction
import dev.thecodepapaya.cardmaxxing.core.parsing.detect.Lexicon.InstrumentWord
import dev.thecodepapaya.cardmaxxing.core.parsing.detect.Lexicon.InstrumentWordKind

/**
 * Which side of a payment a message is told from (phone-data-model.md 8.5). A bank tells it from the card's or
 * account's side: spent on, debited from, credited to. A shop, a telecom, an insurer or a bill-payment app tells it
 * from the other side: "Rs 599 received via Credit Card ending 4321", "Rs 5,000 paid towards your Credit Card
 * XX4321". Read as a bank's alert, such a message books the money the wrong way round. And a masked number may belong
 * to something no bank card or account is: a wallet, a policy, a loan, a folio.
 *
 * One implementation for the admission gate and the structural extractor. It knows wordings, never a sender or a
 * company. Text is after [Lexicon.fold]. Pure.
 */
object PaymentSide {

    /** How a sentence refers to a card or account: money comes out of it, goes to it, is on it, or it is the subject. */
    private enum class Role { SOURCE, DESTINATION, PLACE, SUBJECT }

    private val WORD = Regex("""[a-z0-9&'’/*•.\-]+""")
    private val SOURCE_CUES = setOf("from", "via", "using", "by", "through", "thru", "with")
    private val DESTINATION_CUES = setOf("to", "towards", "toward", "for", "against", "into")
    private val PLACE_CUES = setOf("in", "on", "at")

    /** A cue further before the word than this is about something else ("from your Tidewater Small Finance Bank Ltd Credit Card"). */
    private const val CUE_REACH = 9

    /** Things with a number of their own that no bank issues as a card or account of the user's. */
    private const val HOLDINGS =
        "wallet|fastag|loan|policy|folio|demat|trading|epf|pf|ppf|nps|uan|sip|loyalty|rewards?|membership|member|customer|" +
            "consumer|subscriber|subscription|broadband|postpaid|prepaid|gift|metro|sim|health|forex|meal|order|booking|" +
            "ticket|invoice|mobile|connection|merchant|pay ?later"
    private val HOLDING = Regex("""(?:$HOLDINGS)""")

    /** Between a holding's name and its number: "policy no. XX1234", "loan account number ending 1234". */
    private val NUMBER_WORDS = setOf("no", "no.", "nos", "number", "id", "ending", "with", "in", "is", "your", "bearing")

    /** In the sentence of a credit, these say the money went to a holding, whatever the number is called. */
    private val HELD_ELSEWHERE = Regex(
        """\b(?:wallet|fastag|folio|policy|premium|epf|pf|ppf|nps|uan|sip|nav|units|recharge|demat|gift card|prepaid|pay ?later)\b""",
    )

    private fun wordsBefore(t: String, start: Int, end: Int): List<String> =
        WORD.findAll(t.substring(start, end)).map { it.value }.toList()

    private fun role(t: String, sentence: IntRange, word: InstrumentWord): Role {
        for (w in wordsBefore(t, sentence.first, word.range.first).asReversed().take(CUE_REACH)) {
            when (w) {
                in SOURCE_CUES -> return Role.SOURCE
                in DESTINATION_CUES -> return Role.DESTINATION
                in PLACE_CUES -> return Role.PLACE
            }
        }
        return Role.SUBJECT
    }

    /** True for "wallet a/c", "loan account", "gift card": the word before says it is not a bank card or account. */
    private fun isHolding(t: String, word: InstrumentWord): Boolean =
        wordsBefore(t, 0, word.range.first).lastOrNull()?.let { HOLDING.matches(it) } == true

    /**
     * True when the masked number [tail] is a wallet's, a policy's, a loan's and so on: the nearest thing named before
     * it is one, or is a card or account of one.
     */
    fun isOfHolding(t: String, tail: Lexicon.MaskedTail): Boolean {
        val word = Lexicon.instrumentWords(t).lastOrNull { it.range.last < tail.digits.first }
        val from = if (word == null) 0 else word.range.last + 1
        for (w in wordsBefore(t, from, tail.range.first).asReversed().take(CUE_REACH)) {
            if (w in NUMBER_WORDS) continue
            if (HOLDING.matches(w)) return true
            if (word == null) break
        }
        return word != null && isHolding(t, word)
    }

    /** True when the message is about a holding: a balance in it may be the holding's, and proves nothing about a card. */
    fun mentionsHolding(t: String): Boolean = HELD_ELSEWHERE.containsMatchIn(t)

    /**
     * True when [sentence] of [t] tells a completed payment from the other party's side:
     *
     * - money received or credited, and the card or account is where it came from ("received via Credit Card 4321",
     *   "received from your a/c XX1234 towards SIP");
     * - money received for, towards or against an account ("received towards your account XX1234"): somebody keeps an
     *   account of the user there;
     * - money paid or sent, and the card or account is where it went ("paid towards your Credit Card XX4321").
     */
    fun isOtherParty(t: String, sentence: IntRange): Boolean {
        val s = t.substring(sentence)
        val verbs = Lexicon.verbs(s).filter { it.completed }
        if (verbs.isEmpty()) return false
        // "Received from your credit card in trading a/c XX22": the trading account is not where the user's bank sees it.
        val words = Lexicon.instrumentWords(t).filter { it.range.first in sentence && !isHolding(t, it) }
        if (words.isEmpty()) return false
        val roles = words.map { it to role(t, sentence, it) }
        val received = verbs.any { s.substring(it.range) == "received" }
        // Whatever else the sentence says ("Purchase of units: Rs 500 received from Credit Card XX4321").
        if (received && roles.all { it.second == Role.SOURCE }) return true
        if (verbs.all { it.direction == Direction.IN }) {
            if (roles.all { it.second == Role.SOURCE }) return true
            return received &&
                roles.all { (w, r) -> r == Role.SOURCE || (w.kind == InstrumentWordKind.ACCOUNT && r == Role.DESTINATION) }
        }
        return verbs.all { it.direction == Direction.OUT && s.substring(it.range) in PAYER_VERBS } &&
            roles.all { it.second == Role.DESTINATION }
    }

    /** "to" after one of these is where the money went; "charged to" and "debited to" name the card that paid. */
    private val PAYER_VERBS = setOf("paid", "sent")

    /** True when [sentence] credits money and names a holding: the credit is the holding's. */
    fun creditsHolding(t: String, sentence: IntRange): Boolean {
        val s = t.substring(sentence)
        val verbs = Lexicon.verbs(s).filter { it.completed }
        return verbs.isNotEmpty() && verbs.all { it.direction == Direction.IN } && HELD_ELSEWHERE.containsMatchIn(s)
    }
}
