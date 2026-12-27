package dev.thecodepapaya.cardmaxxing.core.parsing.detect

/**
 * The words and shapes every bank's alert shares (phone-data-model.md 8.5, 8.6): money figures, transaction verbs,
 * masked instrument tails, card and account words, balance and bill labels, sentences. Used by the admission gate,
 * the detector's negative rules and the structural extractor, so the three never disagree about what a money figure
 * or a sentence is. It names no bank, card or merchant.
 *
 * Every function takes text already passed through [fold], and every range is in UTF-16 indices of that text.
 * [fold] keeps the length, so a range also addresses the canonical text it was folded from: a raw substring for
 * the literal-presence guard is `canonicalText.substring(range)`.
 *
 * Pure and stateless. English only.
 */
object Lexicon {

    /** ASCII letters to lower case, nothing else. Unlike `lowercase()` it never changes the length. */
    fun fold(text: String): String {
        var i = 0
        while (i < text.length && text[i] !in 'A'..'Z') i++
        if (i == text.length) return text
        val out = CharArray(text.length) { text[it] }
        while (i < out.size) {
            if (out[i] in 'A'..'Z') out[i] = out[i] + 32
            i++
        }
        return String(out)
    }

    // ------------------------------------------------------------------------------------------------ money

    /**
     * A currency mark next to a number. [range] covers both, [number] the digits with their separators, [mark] the mark.
     * For a figure that is not in rupees, [currency] is its ISO code and [hundredths] its value; either is null when the
     * text does not say for certain (8.8), and then the figure must not be used as an amount.
     */
    data class Money(
        val range: IntRange,
        val number: IntRange,
        val mark: IntRange,
        val currency: String? = "INR",
        val hundredths: Long? = null,
    ) {
        val isRupees: Boolean get() = currency == "INR"
    }

    private const val NUM = """[0-9]+(?:,[0-9]+)*(?:\.[0-9]{1,2})?(?![0-9])"""

    /**
     * "USD .99", "Rs .50": less than one unit, printed with no digit before the point. Only after a mark that ends before the
     * point: in "Rs.50" the point is the mark's, and three digits or one are not cents. Nor is ".50 lakh", or a date. The number
     * starts at the point.
     */
    private const val CENTS = """(?<=[ ₹$€£¥])\.[0-9]{2}(?![0-9]|[.,/\-][0-9]| ?(?:lakh|lac|crore)s?\b)"""
    private const val NOT_AFTER_TOKEN = """(?<![a-z0-9*•.,/:\-])"""

    // "INR Dr. 500" on a bill is 500 owed. "INR Cr. 500" is money the bank owes the user, so it is no figure here.
    private val INR_BEFORE = Regex("""(?:(?<![a-z0-9])(?:rs|inr)[.:]?|₹) ?(?:dr\.? ?)?($NUM|$CENTS)""")
    private val INR_AFTER = Regex("""$NOT_AFTER_TOKEN($NUM) ?(?:(?:inr|rs)(?![a-z])|₹)(?! ?[0-9])""")
    private val CODES = ForeignCurrency.CODE_PATTERN
    private val FOREIGN_BEFORE = Regex("""(${ForeignCurrency.BEFORE_PATTERN}) ?(${ForeignCurrency.NUMBER_PATTERN}|$CENTS)""")
    private val FOREIGN_AFTER = Regex("""$NOT_AFTER_TOKEN(${ForeignCurrency.NUMBER_PATTERN}) ?\(?(${ForeignCurrency.AFTER_PATTERN})(?! ?[0-9])""")
    private val LOOSE_MONEY = Regex(
        """(?:\brs[.:]?|\binr[.:]?|₹|\b(?:$CODES)|[$€£¥]) ?(?:[dc]r\.? ?)?(?:[0-9]|$CENTS)|[0-9][0-9,]*\.[0-9]{2}\b|[0-9] ?(?:inr|rs\b|(?:$CODES)\b|[$€£¥])""",
    )

    /**
     * Rupee figures (8.5 item 1): `rs`, `rs.`, `rs:`, `inr` or `₹` next to a number, mark first or number first, in text
     * order. A number that sits between two marks ("XX4321 INR 500") belongs to the mark before it.
     */
    fun money(folded: String): List<Money> = figures(folded, INR_BEFORE, INR_AFTER)

    /**
     * Figures in another currency (8.8): a code such as `usd`, a symbol or a name, next to a number, in text order. One
     * whose number or mark can be read two ways is there with no value.
     */
    fun foreignMoney(folded: String): List<Money> {
        val out = ArrayList<Money>()
        fun add(all: IntRange, mark: IntRange, number: IntRange) {
            if (out.any { it.number.first <= number.last && number.first <= it.number.last }) return
            val m = folded.substring(mark)
            val n = folded.substring(number)
            if (!ForeignCurrency.isMoney(m, n)) return
            val code = ForeignCurrency.codeOf(m)
            out += Money(all, number, mark, code, code?.let { ForeignCurrency.hundredths(n, it) })
        }
        for (m in FOREIGN_BEFORE.findAll(folded)) add(m.range, m.groups[1]!!.range, m.groups[2]!!.range)
        for (m in FOREIGN_AFTER.findAll(folded)) add(m.range, m.groups[2]!!.range, m.groups[1]!!.range)
        out.sortBy { it.range.first }
        return out
    }

    /**
     * Every money figure, [money] and [foreignMoney], in text order. A number between two marks belongs to
     * the one before it ("INR 500 USD"), unless a number stands before that one too ("25.00 USD 2,104.55 INR"): then no one can tell.
     */
    fun figures(folded: String): List<Money> {
        val rupees = money(folded)
        val foreign = foreignMoney(folded)
        if (foreign.isEmpty()) return rupees
        fun Money.markFirst() = mark.first < number.first
        fun overlap(a: Money, b: Money) = a.number.first <= b.number.last && b.number.first <= a.number.last
        fun afterANumber(m: Money) = folded.substring(0, m.mark.first).trimEnd().lastOrNull() in '0'..'9'
        fun Money.orUnclear(others: List<Money>) =
            if (markFirst() && afterANumber(this) && others.any { !it.markFirst() && overlap(it, this) }) copy(currency = null, hundredths = null) else this
        return (
            rupees.filter { r -> r.markFirst() || foreign.none { it.markFirst() && overlap(it, r) } }.map { it.orUnclear(foreign) } +
                foreign.filter { f -> f.markFirst() || rupees.none { overlap(it, f) } }.map { it.orUnclear(rupees) }
            ).sortedBy { it.range.first }
    }

    /**
     * The detector's wider test: any rupee or foreign figure, unmarked rupees, or a bare number with two decimals. Used to decide
     * whether a sentence talks about money at all, never to read an amount.
     */
    fun mentionsMoney(folded: String): Boolean = LOOSE_MONEY.containsMatchIn(folded) || UnmarkedRupees.of(folded).isNotEmpty()

    private fun figures(t: String, before: Regex, after: Regex): List<Money> {
        val out = ArrayList<Money>()
        for (m in before.findAll(t)) {
            val number = m.groups[1]!!.range
            out += Money(m.range, number, m.range.first until number.first)
        }
        for (m in after.findAll(t)) {
            val number = m.groups[1]!!.range
            if (out.none { it.number.first <= number.last && number.first <= it.number.last }) {
                out += Money(m.range, number, number.last + 1..m.range.last)
            }
        }
        out.sortBy { it.range.first }
        return out
    }

    // ------------------------------------------------------------------------------------------------ verbs

    /** Which way the money went, by the verb (8.6, "Type and direction"). */
    enum class Direction { OUT, IN, REFUND }

    /**
     * A transaction word. [completed] is true for the verbs of 8.5 item 2 (the money has moved); false for the
     * nouns "refund" and "reversal", which give a direction but do not say it happened.
     */
    data class Verb(val range: IntRange, val direction: Direction, val completed: Boolean)

    private val VERBS = listOf(
        Triple(Regex("""\b(?:spent|debited|paid|sent|withdrawn|purchase|txn of|transaction of|charged)\b"""), Direction.OUT, true),
        Triple(Regex("""\b(?:credited(?! back\b)|received|deposited)\b"""), Direction.IN, true),
        Triple(Regex("""\b(?:refunded|reversed|credited back)\b"""), Direction.REFUND, true),
        Triple(Regex("""\b(?:refund|reversal)\b"""), Direction.REFUND, false),
    )

    private val FIGURE_NEXT = """(?=(?:rs|inr|₹|[0-9]|(?:$CODES)[.:]? ?\.?[0-9]|[a-z.]{0,4}[$€£¥]))"""
    private val MARKED_FIGURE = """(?=(?:(?:rs|inr)[.:]?|₹) ?(?:dr\.? ?)?\.?[0-9]|(?:$CODES)[.:]? ?\.?[0-9]|[$€£¥] ?\.?[0-9])"""
    /** A whole figure, mark first, for the forms that say what stands right after it. */
    private val PLAIN_FIGURE = """(?:(?:rs|inr)[.:]?|₹|(?:$CODES)\.?|[$€£¥]) ?(?:[0-9][0-9,]*(?:\.[0-9]{1,2})?|\.[0-9]{2})"""
    private val FIGURE_AHEAD = """(?=[^.!?]{0,120}?(?:\brs|\binr|₹|\b(?:$CODES) ?\.?[0-9]|[$€£¥]|[0-9] ?(?:$CODES)\b))"""

    /** The card or account was used: "has been used for Rs 500", "was used at … for Rs 500". Not "can be used". */
    private val USED = Regex("""(?<!\bbe )(?<!\bnot )\b(?:used|swiped) (?:for|at|to|in|on)\b$FIGURE_AHEAD""")

    /** "Thank you for using your … Card ending 4321 for Rs 500": the thanks are for a payment already made. */
    private val THANKED = Regex(
        """\bthank(?:s| you) for using (?:[a-z&.'’\-]+ ){0,8}?(?:cards?|cc|a/c|ac|acct|account)(?![a-z0-9])$FIGURE_AHEAD""",
    )

    /** The payment named as a thing that happened: "cash withdrawal of Rs 500 from A/c …". */
    private val WITHDRAWAL = Regex("""\b(?:withdrawal|wdl) of $FIGURE_NEXT""")
    private val NOT_A_WITHDRAWAL = Regex("""\b(?:requests?|requested|pending|under process|in process|limit|up ?to|free|charges?|fees?)\b""")

    /** "Auto-debit of Rs 500 … was successful": only the outcome says it happened. */
    private val DEBIT_OF = Regex("""\b(?:auto[- ]?)?debit of $FIGURE_NEXT""")
    private val SUCCEEDED = Regex("""\b(?:(?:was|is|has been|been) )(?:successful|completed|done|processed|successfully [a-z]+)\b""")

    /**
     * "Txn Rs 500 on Card XX4321": the noun, its figure, and the card or account it was made on. Not one that is asked for or
     * talked about ("approve txn Rs 500 on …", "OTP for txn Rs 500 on …", "max txn Rs 500 on …").
     */
    private const val ASKED = """approve|authori[sz]e|confirm|complete|attempt|allow|decline|for|to|if|per|every|any|each|max\.?|maximum|min\.?|minimum|suspicious"""
    private val TXN_FIGURE = """(?<!\b(?:$ASKED) )(?<!\b(?:$ASKED) (?:the|your|this|a) )\b(?:txn|transaction):? $MARKED_FIGURE"""
    private val TXN_NAMED = Regex(TXN_FIGURE)
    private val TXN = Regex(
        TXN_FIGURE + """(?=[^!?]{0,40}?(?<![a-z0-9])(?:on|using|via|from|with|through) (?:[a-z&.'’\-]+ ){0,8}?(?:cards?|cc|a/c|ac|acct|account)(?![a-z0-9]))""",
    )

    /** "Your A/c XX1234 has a debit by NACH of Rs 500", "has credit for … of Rs 500": the entry named as a noun. */
    private val ENTRY = Regex("""\bhas (?:an? )?(debit|credit)(?= (?:(?:by|for|from|to)\b[^!?]{0,80}? )?of $MARKED_FIGURE)""")

    /**
     * "Your payment of Rs 500 for Card XX4321 has been processed": the card's bill was paid. The ending stands right before the
     * outcome, so a purchase at a shop is not one, nor is a payment for anything but a card. One that names the account or card it was paid
     * from is told by whoever paid.
     */
    private val PROCESSED = Regex(
        """\bpayment of $PLAIN_FIGURE (?:for|to|towards) (?:your )?(?:(?!(?:on|at|by|from|via|using|with|through|debit)\b)[a-z&.'’\-]+ ){0,6}?(?:credit)?(?:card|cc)(?: (?:no\.?|number|ending(?: with| in)?))? """ +
            """?[0-9x*•.]*[0-9]{4} (?:has been|was|is) (?:successfully )?(processed)\b(?! (?:from|by|via|using|through) [^.!?]{0,60}?\b(?:a/c|acct?|acc|account|cards?|cc)\b)""",
    )

    /**
     * "TT Payment to 011-xxx***-778 USD 500.00+", "Transfer from 011-xxx***-778 USD 20.00-": a line of the account's book. The sign
     * after the figure says which way the money went, and "from" or "to" before the account must say the same.
     * Group 1 is that word, 2 the account number, 3 its ending, 4 the figure, 5 the sign.
     */
    private val BOOKED = Regex(
        """(?<![a-z0-9])(from|to) ([0-9x*•\-]*[x*•]-([0-9]{3,18})) ($PLAIN_FIGURE)([+\-])(?![0-9a-z])""",
    )
    private val UNDONE_ENTRY = Regex("""\b(?:reversal|refund) (?:of|for)\b""")
    private val BY_CARD = Regex("""^ ?(?:by|using|via|with|on) (?:your )?(?:[a-z]+ ){0,3}?(?:cards?|cc)\b""")

    /** Beside a payment told by a noun alone: it is to come, was only tried, is held, or came back. */
    private val NOT_MADE = Regex(
        """\b(?:due|reminder|upcoming|pending|scheduled|awaiting|under process|in process|being processed|initiated|on hold|blocked|approval|under review|disputed|""" +
            """attempted|did you|denied|timed out|could not|not (?:permitted|allowed|approved|authori[sz]ed)|returned|bounced|dishonou?red|unpaid|pre-?auth[a-z]*)\b""",
    )

    /** Every transaction word, in text order. */
    fun verbs(folded: String): List<Verb> =
        (
            VERBS.flatMap { (re, direction, completed) -> re.findAll(folded).map { Verb(it.range, direction, completed) } } +
                spentByForm(folded).map { Verb(it, Direction.OUT, true) } +
                entries(folded)
            ).sortedBy { it.range.first }

    /** Payments told without a verb of [VERBS]: the passive, the thanking and the noun forms. */
    private fun spentByForm(t: String): List<IntRange> {
        val out = ArrayList<IntRange>()
        for (m in USED.findAll(t)) {
            val before = t.substring(sentenceStart(t, m.range.first), m.range.first)
            if (CARD_WORD.containsMatchIn(before) || ACCOUNT_WORD.containsMatchIn(before)) out += m.range
        }
        THANKED.findAll(t).mapTo(out) { it.range }
        for (m in TXN.findAll(t)) if (isMade(t, m)) out += m.range
        for (m in WITHDRAWAL.findAll(t)) if (!NOT_A_WITHDRAWAL.containsMatchIn(sentenceAround(t, m.range.first))) out += m.range
        for (m in DEBIT_OF.findAll(t)) if (SUCCEEDED.containsMatchIn(sentenceAround(t, m.range.first))) out += m.range
        return out
    }

    private fun entries(t: String): List<Verb> =
        ENTRY.findAll(t).filter { isMade(t, it) }
            .map { Verb(it.range, if (it.groupValues[1] == "debit") Direction.OUT else Direction.IN, true) }.toList() +
            PROCESSED.findAll(t).filter { isMade(t, it) }.map { Verb(it.groups[1]!!.range, Direction.IN, true) } +
            BOOKED.findAll(t).filter { isMade(t, it) }.mapNotNull { m -> booked(t, m)?.let { Verb(m.groups[4]!!.range, it, true) } }

    /** Which way [m] of [BOOKED] says the money went; null when its sign and its words do not agree. */
    private fun booked(t: String, m: MatchResult): Direction? {
        val out = m.groupValues[1] == "from"
        val undone = UNDONE_ENTRY.containsMatchIn(t.substring(sentenceStart(t, m.range.first), m.range.first))
        return when (m.groupValues[5]) {
            "-" -> Direction.OUT.takeIf { out && !undone }
            else -> if (undone) Direction.REFUND.takeIf { out } else Direction.IN.takeIf { !out }
        }
    }

    /** The entries of [BOOKED] that name no card after them ("… USD 5.00- by Card ending 4321"): the account is what they are on. */
    private fun bookedAccounts(t: String): List<MatchResult> =
        BOOKED.findAll(t).filter { !BY_CARD.containsMatchIn(t.substring(it.range.last + 1)) }.toList()

    /** A footer that runs on from the payment ("…, if disputed call …") says nothing about it. */
    private fun isMade(t: String, m: MatchResult): Boolean {
        val sentence = sentenceAt(sentences(t), m.range.first) ?: t.indices
        val footer = NegativeRules.FOOTER.find(t, m.range.last + 1)?.range?.first ?: t.length
        return !NOT_MADE.containsMatchIn(t.substring(sentence.first, minOf(footer, sentence.last + 1)))
    }

    /**
     * For the detector: a payment out, or in, that only a noun tells ("txn Rs 500", "has a debit by NACH of Rs 500"). Wider than
     * [verbs] in one way: "txn Rs 500" with no card or account near it is kept for review.
     */
    fun namesPayment(folded: String, direction: Direction): Boolean =
        entries(folded).any { it.direction == direction } ||
            (direction == Direction.OUT && TXN_NAMED.findAll(folded).any { isMade(folded, it) })

    private fun sentenceAround(t: String, at: Int): String = sentenceAt(sentences(t), at)?.let { t.substring(it) } ?: t

    private fun sentenceStart(t: String, at: Int): Int = sentenceAt(sentences(t), at)?.first ?: 0

    /** True when the text has a completed-transaction verb (8.5 item 2). */
    fun hasCompletedVerb(folded: String): Boolean =
        VERBS.any { (re, _, completed) -> completed && re.containsMatchIn(folded) } || spentByForm(folded).isNotEmpty() || entries(folded).isNotEmpty()

    // ------------------------------------------------------------------------------------------------ instruments

    enum class InstrumentWordKind { CARD, ACCOUNT }

    /** "card", "cc" (card) or "a/c", "ac", "acct", "account" (account). A "credit card a/c" is a card. */
    data class InstrumentWord(val range: IntRange, val kind: InstrumentWordKind)

    private val CARD_WORD = Regex("""(?<![a-z0-9])(?:(?:credit|debit)?cards?|cc)(?![a-z0-9])""")

    /** "acc" is also a company's name, so it is a word for an account only right before a masked ending. */
    private const val ACC = """acc(?=(?: (?:no|number)\b)?[.:]? ?(?:[x*•.]+[0-9]|ending\b))"""
    private val ACCOUNT_WORD = Regex("""(?<![a-z0-9])(?<!credit card )(?:a/c|ac|$ACC|acct|accounts?)(?:(?![a-z0-9])|(?=x+[0-9]))""")

    /** Card and account words, in text order. */
    fun instrumentWords(folded: String): List<InstrumentWord> =
        (
            CARD_WORD.findAll(folded).map { InstrumentWord(it.range, InstrumentWordKind.CARD) } +
                ACCOUNT_WORD.findAll(folded).map { InstrumentWord(it.range, InstrumentWordKind.ACCOUNT) } +
                // The number without its ending stands for the word.
                bookedAccounts(folded).map { InstrumentWord(it.groups[2]!!.range.first until it.groups[3]!!.range.first, InstrumentWordKind.ACCOUNT) }
            ).sortedBy { it.range.first }.toList()

    /** A masked ending. [digits] is the whole digit run (3 to 18, digit-isolated); [range] adds the mask or word. */
    data class MaskedTail(val range: IntRange, val digits: IntRange)

    /** Not inside a VPA or an email address: "*1234@bank" is who was paid. */
    private const val NOT_AN_ADDRESS = """(?![a-z0-9._\-]*@)"""

    // A mask is `x`, `*` or `•` (one or more), or two or more dots; one dot is a decimal point or a full stop.
    private val MASK_TAIL = Regex("""(?:(?:(?<![a-z])|(?<=a/c)|(?<=acct)|(?<=\bacc))x|[*•]|\.\.)[x*•.]*([0-9]{3,18})(?![0-9])$NOT_AN_ADDRESS""")
    private val ENDING_TAIL = Regex("""\bending(?: with| in)? ([0-9]{3,18})(?![0-9])""")

    /** "a/c 011-223***-566": the mask is in the middle of the number, and a dash parts it from the ending. Only right after the word. */
    private val MIDDLE_MASK_TAIL = Regex(
        """(?<![a-z0-9])(?:a/c|ac|acct|account|card)(?: (?:no|number)\b\.?)?:? ?([0-9x*•\-]*[x*•]-([0-9]{3,18}))(?![0-9]|-[0-9])$NOT_AN_ADDRESS""",
    )

    /** "card ** 54321": the mask stands apart from the ending. */
    private val SPACED_MASK_TAIL = Regex("""(?<![a-z0-9*•])[x*•]{2,} ([0-9]{4,6})(?![0-9]|[.,/:\-][0-9])$NOT_AN_ADDRESS""")

    /**
     * "Card 4321": four digits with no mask, right after a card word. Not the first of several groups ("card 1800 123 4567")
     * and not a count ("credit card 5000 limit").
     */
    private val BARE_CARD_TAIL = Regex(
        """(?<![a-z0-9])(?:credit|debit)?(?:card|cc) ([0-9]{4})(?![0-9a-z%]|[.,/:\-][0-9]| ?%| [0-9]{3,4}(?![0-9.,/\-])| (?:limit|lmt|points?|offers?)\b)$NOT_AN_ADDRESS""",
    )

    /**
     * "Sent Rs 500 from Northwind Bank A/c 5566 to …": four digits with no mask after an account word, only where the money of the
     * sentence left that account.
     */
    private val BARE_ACCOUNT_TAIL = Regex(
        """(?<!\bbe )(?<!\bbeing )\b(?:sent|paid|debited|withdrawn) $PLAIN_FIGURE from (?:your )?(?:(?!(?:to|for|by|a/c|ac|acct|account)\b)[a-z&.'’\-]+ ){0,6}?""" +
            """(?:a/c|ac|acct|account) ([0-9]{4})(?![0-9a-z%]|[.,/:\-][0-9]| [0-9]{3})$NOT_AN_ADDRESS""",
    )

    /**
     * Masked instrument tails (8.5 item 3), in text order: digits after a mask (`XX4401`, `*4401`, `A/c ...4401`)
     * or after "ending", "ending with", "ending in"; the mask may be in the middle of the number (`A/c 011-223***-566`) or
     * apart from the ending (`card ** 54321`). Empty when the message has no card or account word, because
     * a masked number alone can be an order or a ticket.
     */
    fun maskedTails(folded: String): List<MaskedTail> {
        val booked = bookedAccounts(folded).map { MaskedTail(it.groups[3]!!.range, it.groups[3]!!.range) }
        if (!CARD_WORD.containsMatchIn(folded) && !ACCOUNT_WORD.containsMatchIn(folded)) return booked
        return (MASK_TAIL.findAll(folded) + ENDING_TAIL.findAll(folded) + SPACED_MASK_TAIL.findAll(folded))
            .map { MaskedTail(it.range, it.groups[1]!!.range) }
            .plus(MIDDLE_MASK_TAIL.findAll(folded).map { MaskedTail(it.groups[1]!!.range, it.groups[2]!!.range) })
            .plus(booked)
            .distinctBy { it.digits }
            .sortedBy { it.range.first }
            .toList()
    }

    /**
     * [maskedTails] and the four bare digits right after a card word ("Card 4321"), or after the account the money left, in a sentence with a money figure, in text
     * order: what the structural extractor reads. A footer ("SMS BLOCK CC 4321 to …") names no ending of its own. The
     * admission gate asks for a mask, so an unknown sender still needs one.
     */
    fun endings(folded: String): List<MaskedTail> {
        val bare = (BARE_CARD_TAIL.findAll(folded) + BARE_ACCOUNT_TAIL.findAll(folded)).map { it.groups[1]!!.range }.toList()
        if (bare.isEmpty()) return maskedTails(folded)
        val money = figures(folded)
        val told = sentences(folded).filter { s -> money.any { it.range.first in s } }
        return (maskedTails(folded) + bare.filter { b -> told.any { b.first in it } }.map { MaskedTail(it, it) }).sortedBy { it.range.first }
    }

    // ------------------------------------------------------------------------------------------------ labels

    /** What a figure after the label is, when it is not the transaction amount (8.6, `amount` and "Balances"). */
    enum class Label {
        /** "bal", "balance", with or without "avl", "available", "closing", "current", "ledger". */
        BALANCE,

        /** "limit", "lmt", with or without "avl", "available", "credit". */
        LIMIT,

        /** "avl" or "available" with neither word after it, or with "amt" or "amount". */
        AVAILABLE,
        OUTSTANDING,

        /** "total due", "amount due", "total amount due"; "total amt" with the minimum beside it. */
        TOTAL_DUE,

        /** "min", "minimum", "min due", "minimum amount due". */
        MINIMUM_DUE,
    }

    /** [available] is true when the label says "avl", "avbl", "avail" or "available". */
    data class LabelHit(val range: IntRange, val label: Label, val available: Boolean)

    private const val AVL = """(?:avlbl|avl|avbl|available|avail)\.?"""
    private val AVAILABLE_WORD = Regex("""\b$AVL""")
    private val LABELS = listOf(
        Label.MINIMUM_DUE to Regex("""\bmin(?:imum)?\b\.?(?: (?:amt\b\.?|amount))?(?: ?(?:due|payable)(?: (?:amt|amount)\b)?)?"""),
        Label.TOTAL_DUE to Regex("""\b(?:total (?:(?:amt\b\.?|amount) )?due(?: (?:amt|amount)\b)?|(?:amt\b\.?|amount) due)\b|\btotal (?:amt|amount)\b(?=[^!?]{0,40}\bmin(?:imum)?\b)"""),
        Label.OUTSTANDING to Regex("""\b(?:total )?outstanding\b"""),
        Label.LIMIT to Regex("""\b(?:$AVL ?)?(?:(?:credit|cr\.?) )?(?:limit|lmt)\b"""),
        Label.BALANCE to Regex("""\b(?:(?:$AVL|closing|current|ledger|clear|total) ?)?(?:bal|balance)\b"""),
        Label.AVAILABLE to Regex("""\b$AVL(?: (?:amt|amount)\b)?"""),
    )

    /** Balance and bill labels, in text order, longest reading first, never overlapping. */
    fun labels(folded: String): List<LabelHit> {
        val out = ArrayList<LabelHit>()
        for ((label, re) in LABELS) {
            for (m in re.findAll(folded)) {
                if (out.any { it.range.first <= m.range.last && m.range.first <= it.range.last }) continue
                out += LabelHit(m.range, label, AVAILABLE_WORD.containsMatchIn(m.value))
            }
        }
        out.sortBy { it.range.first }
        return out
    }

    /** What comes right before the day a bill is due (8.6, "Bills"). */
    const val DUE_CUE: String = """(?:(?:due|payable) (?:on|by|before)|pay (?:by|before)|due date|last date)"""

    /** "statement", "e-statement", "stmt". */
    const val STATEMENT_WORD: String = """(?:e-?)?(?:statement|stmt)"""

    // ------------------------------------------------------------------------------------------------ sentences

    private val NOT_A_STOP = setOf("rs", "inr", "no", "a/c", "ac", "acc", "acct", "ref", "txn", "avl", "bal")

    /**
     * Sentences (8.5): one ends at `.`, `!` or `?` followed by a space or the end, or at a dot between a digit
     * and a letter. A dot inside a number, or after `rs`, `inr`, `no`, `a/c`, `ac`, `acc`, `acct`, `ref`, `txn`, `avl`, `bal` or
     * a single letter ("w.e.f."), or after a currency code before its number ("USD. 25"), does not end one. Each range runs from the first character that is not a space to the closing mark, so the ranges cover the text
     * except the spaces between them. Blank text gives no sentence.
     */
    fun sentences(folded: String): List<IntRange> {
        val out = ArrayList<IntRange>()
        var start = 0
        fun close(endInclusive: Int) {
            var s = start
            while (s <= endInclusive && folded[s] == ' ') s++
            if (s <= endInclusive) out += s..endInclusive
            start = endInclusive + 1
        }
        for (i in folded.indices) {
            val c = folded[i]
            if (c != '.' && c != '!' && c != '?') continue
            // "on 24-12-26.Not you?", "Rs.500.Avl bal": many banks leave the space out.
            val runsOn = c == '.' && i > 0 && folded[i - 1] in '0'..'9' && i + 1 < folded.length && folded[i + 1] in 'a'..'z'
            if (i + 1 < folded.length && folded[i + 1] != ' ' && !runsOn) continue
            if (c == '.' && (abbreviationBefore(folded, start, i) || codeOfNextFigure(folded, i))) continue
            close(i)
        }
        if (start < folded.length) close(folded.length - 1)
        return out
    }

    private fun abbreviationBefore(t: String, start: Int, dot: Int): Boolean {
        var j = dot
        while (j > start && (t[j - 1] in 'a'..'z' || t[j - 1] in '0'..'9' || t[j - 1] == '/')) j--
        val token = t.substring(j, dot)
        return token in NOT_A_STOP || (token.length == 1 && token[0] in 'a'..'z')
    }

    /** "USD. 25 spent": the dot belongs to the mark. "Spent 25 USD. Not you?" ends a sentence. */
    private fun codeOfNextFigure(t: String, dot: Int): Boolean =
        DOTTED_CODE.containsMatchIn(t.substring(maxOf(0, dot - 4), dot)) && t.substring(dot + 1, minOf(t.length, dot + 3)).trimStart().firstOrNull() in '0'..'9'

    private val DOTTED_CODE = Regex("""(?:^|[^a-z0-9])(?:$CODES)$""")

    /** The sentence of [sentences] that holds [index], or null when the index sits between two. */
    fun sentenceAt(sentences: List<IntRange>, index: Int): IntRange? = sentences.firstOrNull { index in it }

    // ------------------------------------------------------------------------------------------------ not an alert

    private const val OTP_WORD =
        """(?:\botp\b|one[- ]time password|verification code|security code|\bpasscode\b|\bauth(?:entication)? code\b)"""
    private const val CODE = """[0-9]{4,8}\b"""

    /** Shapes that deliver a code. Warnings such as "do not share your OTP/PIN" match none of them. */
    private val OTP_DELIVERY = listOf(
        // "123456 is your OTP", "123456 is the one-time password", "use 4411 as OTP"
        Regex("""\b$CODE (?:is|as) (?:your |the |ur )?$OTP_WORD"""),
        // "OTP is 123456", "OTP: 123456", "OTP - 123456", "your verification code is 4411"
        Regex("""$OTP_WORD ?(?:is|:|-|=) ?$CODE"""),
        // "OTP for txn of Rs.2,500.00 on card 4821 is 123456"
        Regex("""$OTP_WORD (?:for|to) [^\n]{0,100}? is:? $CODE"""),
        // "Use one-time password 4411 to log in", "enter OTP 123456"
        Regex("""\b(?:use|enter) (?:the |your )?$OTP_WORD:? $CODE"""),
    )
    private val PROMO = Regex(
        """pre-?approved|apply now|click here|limited period|\bhurry\b|offer valid|exclusive offer|get up to|""" +
            """\bupto [0-9]+% off|loan of up to|eligible for a\b|upgrade now|avail now|shop now|book now|\buse code\b|""" +
            """\bwin\b|congratulations! you are eligible|instant loan""",
    )

    private val GREETING = Regex("""^(?:(?:dear|hello|hi|greetings)\b[^,:!.]{0,40}[,:!] ?|(?:alert|update|reminder|hey)[:!] ?)+""")

    /** A sentence that begins by telling the reader to do something: "Get a loan …", "Win Rs 5,000 …", "Claim your …". */
    private val INVITES = Regex(
        """^(?:(?:now|just|simply|hurry),? )?(?:get|win|earn|avail|enjoy|grab|unlock|upgrade|redeem|activate|save|refer|apply|borrow|convert|""" +
            """looking for|need|want|claim (?:your|now|rs|inr|a|an|up)|you can|you could|you may)\b(?!:)""",
    )

    /** What a reader would get, not what happened: "gets you an entry", "to win", "pre-approved", "you are eligible". */
    private val PROMISES = Regex(
        """\bgets? you\b|\b(?:can|could|may|to|and|or) (?:get|win|earn|avail)\b|\bpre-?approved\b|\bpre-?qualified\b|""" +
            """\byou(?: are|'re|’re) (?:eligible|entitled)\b|\bon (?:spends?|spending)\b|\bget up ?to\b""",
    )

    /** Words of offers that a real credit may also have. They decide only where nothing shows that the credit happened. */
    private val SELLS = Regex(
        """\b(?:instantly|instant|up ?to|eligible|offers?|in (?:just )?[0-9]+ (?:min|sec|hour|hr)[a-z]*|within (?:minutes|[0-9]+ (?:min|sec|hour|hr)[a-z]*)|in minutes|on approval|when you|once you|after you|on your next)\b|""" +
            """\bavail\b(?!\.? ?(?:bal|balance|lmt|limit|amt|amount|cr|credit)\b)""",
    )
    private val HAPPENED = Regex(
        """\b(?:has|have|had) been\b|\b(?:is|was|were) (?:[a-z]+ )?(?:credited|deposited|received|refunded|reversed)\b|""" +
            """\b(?:ref|refno|utr|rrn|upi|neft|imps|rtgs)\b|(?<![0-9])[0-9]{1,2}[-/. ]?(?:[0-9]{2}|[a-z]{3})[-/. ]?[0-9]{2,4}(?![0-9])|[0-9]{4}-[0-9]{2}-[0-9]{2}""",
    )
    private val PART_END = Regex("""[,;|]| [-–] """)

    /**
     * [sentence] without its greeting, up to where the payment it states is complete: what follows after a comma or a dash
     * is a footer that lost its full stop ("… at ACME STORE, get up to 10% off next time").
     */
    fun paymentPart(sentence: String): String {
        val from = GREETING.find(sentence)?.range?.last?.plus(1) ?: 0
        val s = sentence.substring(from)
        val end = PART_END.findAll(s).map { it.range.first }.firstOrNull { i ->
            val part = s.substring(0, i)
            figures(part).isNotEmpty() && hasCompletedVerb(part) && maskedTails(part).isNotEmpty()
        } ?: s.length
        return s.substring(0, end).trim()
    }

    /** [sentence] without an offer that follows its payment after a comma or a dash ("…, get up to 10% off next time"). */
    fun beforeOffer(sentence: String): String {
        val part = paymentPart(sentence)
        val end = sentence.indexOf(part) + part.length
        val rest = sentence.substring(end).trimStart(',', ';', '|', '-', '–', ' ')
        return if (hasPromotionalWording(rest) || INVITES.containsMatchIn(rest)) sentence.substring(0, end) else sentence
    }

    /**
     * True when [sentence] states money as an offer does (8.5, "Offers"): it invites, it promises, or it sells a credit that
     * nothing shows to have happened. Then its verb is no completed payment ("Get a loan of Rs 5,00,000 credited to your
     * A/c XX1234 instantly"). Only the part that states the payment counts ([paymentPart]).
     */
    fun isOffer(sentence: String): Boolean {
        val part = paymentPart(sentence)
        if (INVITES.containsMatchIn(part) || PROMISES.containsMatchIn(part)) return true
        val moved = verbs(part).filter { it.completed }
        return moved.isNotEmpty() && moved.all { it.direction == Direction.IN } && SELLS.containsMatchIn(part) && !HAPPENED.containsMatchIn(part)
    }

    /** True when the text hands over a one-time code. */
    fun deliversOtp(folded: String): Boolean = OTP_DELIVERY.any { it.containsMatchIn(folded) }

    /** True when the text has offer wording ("pre-approved", "apply now", "click here"). */
    fun hasPromotionalWording(folded: String): Boolean = PROMO.containsMatchIn(folded)
}
