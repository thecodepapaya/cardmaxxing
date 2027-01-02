package dev.thecodepapaya.cardmaxxing.core.parsing.detect

import dev.thecodepapaya.cardmaxxing.core.parsing.detect.Lexicon.Direction
import dev.thecodepapaya.cardmaxxing.core.parsing.detect.Lexicon.InstrumentWord
import dev.thecodepapaya.cardmaxxing.core.parsing.detect.Lexicon.InstrumentWordKind
import dev.thecodepapaya.cardmaxxing.core.parsing.rules.FixedWords
import dev.thecodepapaya.cardmaxxing.core.parsing.rules.ParseRules
import dev.thecodepapaya.cardmaxxing.core.parsing.rules.WordList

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
class PaymentSide(rules: ParseRules, private val lexicon: Lexicon) {

    /**
     * How a sentence refers to a card or account: money comes out of it (SOURCE), goes to it (DESTINATION), is paid for its
     * sake (BENEFIT: "towards", "for"), is on it (PLACE), or it is what the sentence is about (SUBJECT).
     */
    internal enum class Role { SOURCE, DESTINATION, BENEFIT, PLACE, SUBJECT }

    private val WORD = Regex("""[a-z0-9&'’/*•.\-]+""")
    private val SOURCE_CUES = FixedWords.SOURCE_CUES
    private val DESTINATION_CUES = FixedWords.DESTINATION_CUES
    private val BENEFIT_CUES = FixedWords.BENEFIT_CUES
    private val PLACE_CUES = FixedWords.PLACE_CUES

    /** What stands right before "a/c", "account" or "card" when it is no bank's card or account: "wallet a/c", "gift card". */
    private val HOLDING_KIND = rules[WordList.HOLDING_WORDS]

    /** "Rewards a/c" is a shop's; "Rewards Card" is how many banks name a credit card. */
    private val HOLDING_ACCOUNT_KIND = rules[WordList.HOLDING_ACCOUNT_WORDS]

    /** Things whose own number may be masked: "order XX4321", "policy no. XX1234". */
    private val NUMBERED = HOLDING_KIND + rules[WordList.NUMBERED_THINGS]

    /**
     * People have a number only when the message says so ("consumer no. XX1234"). Alone these words are how nearly every
     * bank's alert begins ("Dear Customer, A/c XX1234 debited"), and say nothing.
     */
    private val PEOPLE = rules[WordList.PEOPLE_WORDS]
    private val ID_WORDS = setOf("no", "no.", "nos", "number", "id")

    /** Between a holding's name and its number: "policy no. XX1234", "loan account number ending 1234". */
    private val NUMBER_WORDS = setOf("no", "no.", "nos", "number", "id", "ending", "with", "in", "is", "your", "bearing")

    /** In the sentence of a credit, these say the money went to a holding, whatever the number is called. */
    private val HELD_ELSEWHERE = Regex(
        """\b${rules.any(WordList.HOLDING_MENTIONS)}\b""",
    )

    /** Of those, the ones no bank's narration of a credit to an account has. */
    private val FUND_WORDS = Regex("""\b${rules.any(WordList.FUND_WORDS)}\b""")
    private val TRANSFER = Regex("""\b${rules.any(WordList.TRANSFER_RAILS)}\b""")

    /** "Credit card bill", "a/c payment": the word names what was paid, not where the money is. */
    private val NAMES_A_BILL = Regex(""" ${FixedWords.BILL_NOUNS}\b""")

    private fun wordsBefore(t: String, start: Int, end: Int): List<String> =
        WORD.findAll(t.substring(start, end)).map { it.value }.toList()

    /** The nearest cue before [word] in its part of the sentence: a comma, semicolon or colon ends what a cue is about. */
    private fun role(t: String, sentence: IntRange, word: InstrumentWord): Role = roleAt(t, sentence, word.range.first)

    /** [role] of what begins at [at]: an ending may stand with no account word before it. */
    internal fun roleAt(t: String, sentence: IntRange, at: Int): Role {
        val from = maxOf(sentence.first, t.lastIndexOfAny(charArrayOf(',', ';', ':'), at) + 1)
        for (w in wordsBefore(t, from, at).asReversed().take(CUE_REACH)) {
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
        return before.value in HOLDING_KIND ||
            (word.kind == InstrumentWordKind.ACCOUNT && before.value in HOLDING_ACCOUNT_KIND)
    }

    /**
     * True when the masked number [tail] is a wallet's, a policy's, a loan's and so on: what is named right before it is
     * one, or is a card or account of one.
     */
    fun isOfHolding(t: String, tail: Lexicon.MaskedTail): Boolean {
        val word = lexicon.instrumentWords(t).lastOrNull { it.range.last < tail.digits.first }
        val from = if (word == null) 0 else word.range.last + 1
        var numbered = false
        for (w in wordsBefore(t, from, tail.range.first).asReversed()) {
            if (w in NUMBER_WORDS) {
                numbered = numbered || w in ID_WORDS
                continue
            }
            if (w in NUMBERED || (numbered && w in PEOPLE)) return true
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
        val verbs = lexicon.verbs(s).filter { it.completed }
        if (verbs.isEmpty()) return false
        // "Received from your credit card in trading a/c XX22": the trading account is not where the user's bank sees it.
        val words = lexicon.instrumentWords(t).filter {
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
        val word = lexicon.instrumentWords(t).lastOrNull { it.range.last < tail.digits.first } ?: return false
        val sentence = Lexicon.sentenceAt(lexicon.sentences(t), word.range.first) ?: return false
        return role(t, sentence, word) == Role.SOURCE
    }

    /**
     * True when [sentence] says that the reader's own transfer reached somebody ("your NEFT transaction … for Rs 500 has been
     * credited to the … A/c XX1234 of TEST USER"): money that left, although the verb is "credited". "Your transfer … has been
     * received" is what whoever was paid writes, and stays theirs ([isOtherParty]).
     */
    fun isOwnTransfer(t: String, sentence: IntRange): Boolean {
        val s = t.substring(sentence)
        val verbs = lexicon.verbs(s).filter { it.completed && !TRANSFER_NOUN.matches(s.substring(it.range)) }
        return verbs.isNotEmpty() && verbs.all { it.direction == Direction.IN && s.substring(it.range) != "received" } &&
            OWN_TRANSFER.containsMatchIn(s.substring(0, verbs.first().range.first))
    }

    /**
     * True when [tail] is the ending of the other party's account, so nothing in the message is ever filed on it:
     *
     * - the message calls it so, in any sentence ("beneficiary A/c XX1234", "Remitter A/c XX1234");
     * - it is somebody's by name ("A/c XX1234 of TEST USER"), unless the message calls it "your" ([yours]);
     * - the reader's own transfer or payment arrived there ([isOwnTransfer]);
     * - money came in, and from there ("A/c XX5566 is credited … from … A/c XX1234"), or to there from the reader's own;
     * - money went out, and to there, and the message names what it left ("A/c XX5566 is debited … to … A/c XX1234") or
     *   says that it was a transfer ("debited for NEFT to A/c XX1234"). "Charged to card XX4321" alone names the card
     *   that paid;
     * - it stands in an entry of an account named before it ("your account has a debit by NEFT of Rs 500 for A/c XX1234");
     * - the payment came back, and it had gone there ("Rs 500 sent to A/c XX1234 is credited back") or came back from there;
     * - it was sent to the reader, and from there ("TEST USER sent you Rs 500 from A/c XX1234").
     */
    fun isCounterparty(t: String, sentence: IntRange, tail: Lexicon.MaskedTail, yours: Boolean): Boolean {
        val named = lexicon.instrumentWords(t).lastOrNull { it.range.last < tail.digits.first } ?: return false
        if (CALLED_OTHER.containsMatchIn(t.substring(0, named.range.first))) return true
        if (tail.range.first !in sentence || named.range.first !in sentence) return false
        val account = named.kind == InstrumentWordKind.ACCOUNT
        if (!yours && account && OF_SOMEBODY.matchesAt(t, tail.range.last + 1)) return true
        val role = role(t, sentence, named)
        if (isOwnTransfer(t, sentence)) return !yours && role != Role.SOURCE
        val before = t.substring(sentence.first, named.range.first)
        val greeting = GREETING.find(t)?.range?.last ?: -1
        val others = lexicon.instrumentWords(t).filter { it != named && it.range.first in sentence && it.range.first > greeting }
        fun other(test: (InstrumentWord, Role) -> Boolean) = others.any { test(it, role(t, sentence, it)) }
        val verbs = lexicon.verbs(t.substring(sentence)).filter { it.completed }
        // "has a debit …": whose entry it is stands before it. Only a debit says after it which account it is from.
        val entry = verbs.firstOrNull { t.startsWith("has ", sentence.first + it.range.first) }
        if (entry != null) {
            val at = sentence.first + entry.range.first
            val source = entry.direction == Direction.OUT && role == Role.SOURCE && named.range.first > at
            val holder = lexicon.instrumentWords(t).any { it.range.first in sentence.first until at && it.range.first > greeting }
            if (holder && tail.range.first > at && !source) return true
        }
        val back = verbs.lastOrNull { it.direction == Direction.REFUND }
        if (back != null) {
            val out = verbs.lastOrNull { it.direction == Direction.OUT && it.range.last < before.length }
            return !yours && when (role) {
                // "Credited back … from A/c XX1234", not "reversed for your txn from Card XX4321".
                Role.SOURCE -> back.range.last < before.length && !UNDONE.containsMatchIn(before.substring(back.range.last + 1))
                // "Debited to A/c XX5566 has been reversed" is the account that paid.
                Role.DESTINATION -> before.length <= back.range.first && (
                    MOVED.containsMatchIn(before) ||
                        (out != null && !(CHARGED.matches(before.substring(out.range)) && before.startsWith(" to ", out.range.last + 1)))
                    )
                else -> false
            }
        }
        return when (verbs.map { it.direction }.distinct().singleOrNull()) {
            Direction.IN -> when (role) {
                Role.SOURCE -> true
                Role.DESTINATION -> !yours && (
                    other { w, r -> r == Role.SOURCE && YOUR.containsMatchIn(t.substring(sentence.first, w.range.first)) } ||
                        (account && OWN_PAYMENT.containsMatchIn(before))
                    )
                Role.SUBJECT -> FROM_NAME.containsMatchIn(before) && other { _, r -> r != Role.SOURCE }
                else -> false
            }
            Direction.OUT -> {
                // "Debited to A/c XX5566" is the account that paid, whatever else the sentence names.
                val verb = verbs.lastOrNull { it.range.last < before.length }
                val afterCharged = verb?.takeIf { CHARGED.matches(before.substring(it.range)) }?.let { before.substring(it.range.last + 1) }
                val transfer = MOVED.containsMatchIn(afterCharged ?: before)
                when {
                    role == Role.SOURCE -> TO_READER.containsMatchIn(t.substring(sentence))
                    role == Role.DESTINATION && transfer -> true
                    role == Role.DESTINATION && afterCharged?.startsWith(" to ") == true -> false
                    role == Role.DESTINATION || (role == Role.SUBJECT && TO_NAME.containsMatchIn(before)) ->
                        other { w, r -> r == Role.SOURCE || r == Role.PLACE || (r == Role.SUBJECT && account && w.kind == InstrumentWordKind.ACCOUNT) }
                    role == Role.BENEFIT -> (account || TOWARDS.containsMatchIn(before)) && other { w, r -> r == Role.SOURCE && w.kind == InstrumentWordKind.ACCOUNT }
                    else -> false
                }
            }
            else -> false
        }
    }

    /** "beneficiary A/c", "Remitter: TDWT A/c": right before the account word, with a name or a bank's between at most. */
    private val CALLED_OTHER = Regex(
        """\b${rules.any(WordList.OTHER_PARTY_WORDS)}(?:['’]s)?[ :\-]+""" +
            """(?:(?!(?:your|to|into|in|from|for|by|on|is|was|has|and)\b)[a-z&.'’\-]+ ){0,4}$""",
    )
    private val YOUR = Regex("""\byour (?:(?!(?:and|or|to|from|for|by|on|is|was|has)\b)[a-z&.'’\-]+ ){0,8}$""")
    private val OWN_PAYMENT = Regex("""\byour (?:(?!(?:to|from|for|by|on|is|was|has|account|acct|acc|ac|card|cc)\b)[a-z\-]+ ){0,3}?payment\b""")
    private val CHARGED = Regex("""debited|charged""")
    private val MOVED = Regex("""\b(?:transfer|transferred|${rules.any(WordList.TRANSFER_RAILS)})\b""")
    private val UNDONE = Regex("""\b(?:${rules.any(WordList.TXN_NOUNS)}|payment|purchase|order|transfer)\b""")
    private val TO_READER = Regex("""\b(?:sent|paid|transferred)(?: to)? you\b|\bto you\b""")

    /** "from TEST USER, A/c XX1234": the comma does not part the account from whose it is. */
    private val A_NAME = """(?!(?:your|a/c|ac|acct|account|card|cc)\b)[a-z&.'’\-]+(?: (?!(?:your|a/c|ac|acct|account|card|cc)\b)[a-z&.'’\-]+){0,4}, (?:[a-z&.\-]+ ){0,3}$"""
    private val FROM_NAME = Regex("""\b(?:from|by) $A_NAME""")
    private val TO_NAME = Regex("""\bto $A_NAME""")

    /** "your transfer", "your NEFT transaction", with only a bank's name or the like between. "Your salary transfer" came in, and so did
     * "refund for your transaction". */
    private val OWN_TRANSFER = Regex(
        """(?<!\b(?:refund|reversal) (?:for|of|against) )\byour (?:(?!(?:and|or|to|from|for|by|via|in|on|is|was|has|account|acct|acc|ac|card|cc|salary|pension|deposit|refund|inward|incoming)\b)[a-z&.'’\-]+ ){0,4}?""" +
            """${rules.any(WordList.OWN_TRANSFER_NOUNS)}\b""",
    )
    private val TRANSFER_NOUN = Regex("""${rules.any(WordList.TXN_NOUNS)}(?: of|:? ?)""")

    /** "of TEST USER" right after an ending. "Of Northwind Bank" says whose books it is in, not whose it is. */
    private val OF_SOMEBODY = Regex(
        """ of (?!(?:(?!(?:at|with|in|on|is|has)\b)[a-z&.'’\-]+ ){0,4}bank\b)(?!(?:rs|inr|your)\b)[a-z]""",
    )

    /** How the card or account of [tail] stands to the money: out of it, into it, or what the sentence is about. */
    enum class Flow { FROM, TO, ABOUT, OTHER }

    fun flowOf(t: String, sentence: IntRange, tail: Lexicon.MaskedTail): Flow {
        val word = lexicon.instrumentWords(t).lastOrNull { it.range.last < tail.digits.first && it.range.first in sentence } ?: return Flow.OTHER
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
    private val PAYER_VERBS = Regex("""paid|sent|${rules.any(WordList.WITHDRAWAL_NOUNS)} of ?""")
    private val TOWARDS = Regex("""\btowards?\b""")

    /**
     * True when [sentence] credits money and the credit is a holding's: it names one, and not only as the reason after a
     * credit to the user's card or account ("credited to your a/c XX1234 by NEFT from EPFO PF claim").
     */
    fun creditsHolding(t: String, sentence: IntRange): Boolean {
        val s = t.substring(sentence)
        val verbs = lexicon.verbs(s).filter { it.completed }
        if (verbs.isEmpty() || verbs.any { it.direction != Direction.IN }) return false
        val greeting = GREETING.find(s)?.range?.last ?: -1
        val held = HELD_ELSEWHERE.findAll(s).filter { it.range.first > greeting }.toList()
        if (held.isEmpty()) return false
        if (FUND_WORDS.containsMatchIn(s)) return true
        val account = lexicon.instrumentWords(t).firstOrNull {
            it.range.first in sentence && !isHolding(t, it) && role(t, sentence, it) != Role.SOURCE
        } ?: return true
        val named = maxOf(account.range.first - sentence.first, verbs.first().range.first)
        return held.any { it.range.first < named }
    }

    private companion object {
        /** A cue further before the word than this is about something else ("from your Tidewater Small Finance Bank Ltd Credit Card"). */
        const val CUE_REACH = 9
    }
}
