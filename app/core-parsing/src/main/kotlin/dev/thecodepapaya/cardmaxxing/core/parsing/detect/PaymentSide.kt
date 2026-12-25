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

    /**
     * How a sentence refers to a card or account: money comes out of it (SOURCE), goes to it (DESTINATION), is paid for its
     * sake (BENEFIT: "towards", "for"), is on it (PLACE), or it is what the sentence is about (SUBJECT).
     */
    private enum class Role { SOURCE, DESTINATION, BENEFIT, PLACE, SUBJECT }

    private val WORD = Regex("""[a-z0-9&'’/*•.\-]+""")
    private val SOURCE_CUES = setOf("from", "via", "using", "by", "through", "thru", "with")
    private val DESTINATION_CUES = setOf("to", "into")
    private val BENEFIT_CUES = setOf("towards", "toward", "for", "against")
    private val PLACE_CUES = setOf("in", "on", "at")

    /** A cue further before the word than this is about something else ("from your Tidewater Small Finance Bank Ltd Credit Card"). */
    private const val CUE_REACH = 9

    /** What stands right before "a/c", "account" or "card" when it is no bank's card or account: "wallet a/c", "gift card". */
    private val HOLDING_KIND = Regex(
        """wallet|fastag|loan|policy|folio|demat|trading|epf|pf|ppf|nps|uan|loyalty|membership|broadband|postpaid|prepaid|""" +
            """gift|metro|sim|health|forex|meal|merchant|pay ?later""",
    )

    /** "Rewards a/c" is a shop's; "Rewards Card" is how many banks name a credit card. */
    private val HOLDING_ACCOUNT_KIND = Regex("""rewards?|points""")

    /** Things whose own number may be masked: "order XX4321", "policy no. XX1234". */
    private val NUMBERED = Regex("""${HOLDING_KIND.pattern}|sip|rewards?|subscription|order|booking|ticket|invoice|mobile|connection""")

    /**
     * People have a number only when the message says so ("consumer no. XX1234"). Alone these words are how nearly every
     * bank's alert begins ("Dear Customer, A/c XX1234 debited"), and say nothing.
     */
    private val PEOPLE = Regex("""member|customer|consumer|subscriber|user""")
    private val ID_WORDS = setOf("no", "no.", "nos", "number", "id")

    /** Between a holding's name and its number: "policy no. XX1234", "loan account number ending 1234". */
    private val NUMBER_WORDS = setOf("no", "no.", "nos", "number", "id", "ending", "with", "in", "is", "your", "bearing")

    /** In the sentence of a credit, these say the money went to a holding, whatever the number is called. */
    private val HELD_ELSEWHERE = Regex(
        """\b(?:wallet|fastag|folio|policy|premium|epf|pf|ppf|nps|uan|sip|nav|units|recharge|demat|gift card|prepaid|pay ?later)\b""",
    )

    /** Of those, the ones no bank's narration of a credit to an account has. */
    private val FUND_WORDS = Regex("""\b(?:folio|nav|units|uan)\b""")
    private val TRANSFER = Regex("""\b(?:neft|imps|rtgs)\b""")

    /** "Credit card bill", "a/c payment": the word names what was paid, not where the money is. */
    private val NAMES_A_BILL = Regex(""" (?:bill|payment|dues)\b""")

    private fun wordsBefore(t: String, start: Int, end: Int): List<String> =
        WORD.findAll(t.substring(start, end)).map { it.value }.toList()

    /** The nearest cue before [word] in its part of the sentence: a comma, semicolon or colon ends what a cue is about. */
    private fun role(t: String, sentence: IntRange, word: InstrumentWord): Role {
        val from = maxOf(sentence.first, t.lastIndexOfAny(charArrayOf(',', ';', ':'), word.range.first) + 1)
        for (w in wordsBefore(t, from, word.range.first).asReversed().take(CUE_REACH)) {
            when (w) {
                in SOURCE_CUES -> return Role.SOURCE
                in DESTINATION_CUES -> return Role.DESTINATION
                in BENEFIT_CUES -> return Role.BENEFIT
                in PLACE_CUES -> return Role.PLACE
            }
        }
        return Role.SUBJECT
    }

    /**
     * True for "wallet a/c", "loan account", "gift card": the word before says it is not a bank card or account. Only a word
     * that touches it: "Dear Member, A/c" and "for your wallet. A/c" name the account and something else.
     */
    private fun isHolding(t: String, word: InstrumentWord): Boolean {
        val at = word.range.first
        if (at == 0 || t[at - 1] != ' ') return false
        val before = WORD.findAll(t.substring(0, at - 1)).lastOrNull() ?: return false
        if (before.range.last != at - 2) return false
        return HOLDING_KIND.matches(before.value) ||
            (word.kind == InstrumentWordKind.ACCOUNT && HOLDING_ACCOUNT_KIND.matches(before.value))
    }

    /**
     * True when the masked number [tail] is a wallet's, a policy's, a loan's and so on: what is named right before it is
     * one, or is a card or account of one.
     */
    fun isOfHolding(t: String, tail: Lexicon.MaskedTail): Boolean {
        val word = Lexicon.instrumentWords(t).lastOrNull { it.range.last < tail.digits.first }
        val from = if (word == null) 0 else word.range.last + 1
        var numbered = false
        for (w in wordsBefore(t, from, tail.range.first).asReversed()) {
            if (w in NUMBER_WORDS) {
                numbered = numbered || w in ID_WORDS
                continue
            }
            if (NUMBERED.matches(w) || (numbered && PEOPLE.matches(w))) return true
            break
        }
        return word != null && isHolding(t, word)
    }

    /** True when the message is about a holding: a balance in it may be the holding's, and proves nothing about a card. */
    fun mentionsHolding(t: String): Boolean = HELD_ELSEWHERE.containsMatchIn(t.substring((GREETING.find(t)?.range?.last ?: -1) + 1))

    /** "Dear Policy Holder," says who is written to, not what the message is about. */
    private val GREETING = Regex("""^(?:dear|hello|hi|greetings)\b[^,:!.]{0,40}[,:!]""")

    /**
     * True when [sentence] of [t] tells a completed payment from the other party's side:
     *
     * - money received or credited, and the card or account is where it came from ("received via Credit Card 4321",
     *   "received from your a/c XX1234 towards SIP");
     * - money received for, towards or against an account ("received towards your account XX1234"): somebody keeps an
     *   account of the user there. "Received to your a/c" and "received for a/c XX1234 by NEFT" are the bank's own;
     * - money paid or sent, and the card or account is where it went ("paid towards your Credit Card XX4321", "Credit
     *   card bill paid: Rs 500 for card ending 4321").
     */
    fun isOtherParty(t: String, sentence: IntRange): Boolean {
        val s = t.substring(sentence)
        val verbs = Lexicon.verbs(s).filter { it.completed }
        if (verbs.isEmpty()) return false
        // "Received from your credit card in trading a/c XX22": the trading account is not where the user's bank sees it.
        val words = Lexicon.instrumentWords(t).filter {
            it.range.first in sentence && !isHolding(t, it) && !NAMES_A_BILL.matchesAt(t, it.range.last + 1)
        }
        if (words.isEmpty()) return false
        val roles = words.map { it to role(t, sentence, it) }
        val received = verbs.any { s.substring(it.range) == "received" }
        // Whatever else the sentence says ("Purchase of units: Rs 500 received from Credit Card XX4321").
        if (received && roles.all { it.second == Role.SOURCE }) return true
        if (verbs.all { it.direction == Direction.IN }) {
            if (roles.all { it.second == Role.SOURCE }) return true
            // A biller takes a card or a UPI payment "for account XX1234"; a bank transfer arrives there.
            val arrived = TRANSFER.containsMatchIn(s) && !TOWARDS.containsMatchIn(s)
            return received && !arrived &&
                roles.all { (w, r) -> r == Role.SOURCE || (w.kind == InstrumentWordKind.ACCOUNT && r == Role.BENEFIT) }
        }
        return verbs.all { it.direction == Direction.OUT && PAYER_VERBS.matches(s.substring(it.range)) } &&
            roles.all { it.second == Role.DESTINATION || it.second == Role.BENEFIT }
    }

    /**
     * True when the card or account [tail] is named as what to pay with ("pay using Credit Card XX4321", "from your a/c"): a
     * bill in the same message is somebody else's.
     */
    fun isPaidFrom(t: String, tail: Lexicon.MaskedTail): Boolean {
        val word = Lexicon.instrumentWords(t).lastOrNull { it.range.last < tail.digits.first } ?: return false
        val sentence = Lexicon.sentenceAt(Lexicon.sentences(t), word.range.first) ?: return false
        return role(t, sentence, word) == Role.SOURCE
    }

    /** How the card or account of [tail] stands to the money: out of it, into it, or what the sentence is about. */
    enum class Flow { FROM, TO, ABOUT, OTHER }

    fun flowOf(t: String, sentence: IntRange, tail: Lexicon.MaskedTail): Flow {
        val word = Lexicon.instrumentWords(t).lastOrNull { it.range.last < tail.digits.first && it.range.first in sentence } ?: return Flow.OTHER
        return when (role(t, sentence, word)) {
            Role.SOURCE -> Flow.FROM
            Role.DESTINATION -> Flow.TO
            Role.SUBJECT -> Flow.ABOUT
            else -> Flow.OTHER
        }
    }

    /**
     * "to" after one of these is where the money went; "charged to" and "debited to" name the card that paid. A withdrawal to
     * an account left something that is not the account (a fund, a wallet).
     */
    private val PAYER_VERBS = Regex("""paid|sent|(?:withdrawal|wdl) of ?""")
    private val TOWARDS = Regex("""\btowards?\b""")

    /**
     * True when [sentence] credits money and the credit is a holding's: it names one, and not only as the reason after a
     * credit to the user's card or account ("credited to your a/c XX1234 by NEFT from EPFO PF claim").
     */
    fun creditsHolding(t: String, sentence: IntRange): Boolean {
        val s = t.substring(sentence)
        val verbs = Lexicon.verbs(s).filter { it.completed }
        if (verbs.isEmpty() || verbs.any { it.direction != Direction.IN }) return false
        val greeting = GREETING.find(s)?.range?.last ?: -1
        val held = HELD_ELSEWHERE.findAll(s).filter { it.range.first > greeting }.toList()
        if (held.isEmpty()) return false
        if (FUND_WORDS.containsMatchIn(s)) return true
        val account = Lexicon.instrumentWords(t).firstOrNull {
            it.range.first in sentence && !isHolding(t, it) && role(t, sentence, it) != Role.SOURCE
        } ?: return true
        val named = maxOf(account.range.first - sentence.first, verbs.first().range.first)
        return held.any { it.range.first < named }
    }
}
