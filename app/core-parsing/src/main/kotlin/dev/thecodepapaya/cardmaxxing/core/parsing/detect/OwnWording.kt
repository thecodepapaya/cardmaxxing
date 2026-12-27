package dev.thecodepapaya.cardmaxxing.core.parsing.detect

/**
 * The message's own words, apart from the names in it (phone-data-model.md 8.5, "Names"). A shop may be called "Chai
 * Points", "Fee Bazaar" or "Declined Cafe"; there the word says nothing about the payment. [of] finds the phrase that names
 * the other party first and blanks the deciding words inside it, so the rules after it (verbs, offers, failed and
 * not-yet markers, labels, declined types) read only what the sender says itself.
 *
 * A phrase follows "at", "to", "from", "towards" or "for", or the time in alerts that stack their parts, in a sentence with
 * a money figure. A word in it is part of the name when it is written like one, and:
 *
 * - it is a naming word ("points", "fee", "interest", "win") and the phrase has another word of a name; after "towards" or
 *   "for", which also give a reason ("towards annual fee"), only when it comes first and a name goes on after it; or
 * - it says how a payment went ("declined", "paid") and comes straight after "at" or "to" with a name going on after it.
 *   Anywhere else it is taken for the sender's own ("at ACME STORE DECLINED"): missing a payment is better than booking
 *   one that failed.
 *
 * In text that is all capitals or all small letters the writing shows nothing, and only the word right after "at" or "to"
 * can be told to be a name's. No name of a shop or bank is known here. Pure.
 */
object OwnWording {

    /** [canonical] after [Lexicon.fold], same length, with each deciding word of a party's name replaced by `z`s. */
    fun of(canonical: String): String {
        val t = Lexicon.fold(canonical)
        if (!DECIDES.containsMatchIn(t)) return t
        val money = UnmarkedRupees.figures(t)
        if (money.isEmpty()) return t
        val tails = Lexicon.maskedTails(t)
        var out: CharArray? = null
        for (sentence in Lexicon.sentences(t)) {
            if (money.none { it.range.first in sentence }) continue
            for (cue in CUE.findAll(t, sentence.first).takeWhile { it.range.last < sentence.last }) {
                val words = phrase(canonical, t, cue.range.last + 1, sentence.last) { r ->
                    money.any { it.range.first <= r.last && r.first <= it.range.last } || tails.any { it.range.first <= r.last && r.first <= it.range.last }
                }
                for (word in namesDeciding(words, cueOf(canonical, t, cue))) {
                    val chars = out ?: t.toCharArray().also { out = it }
                    for (i in word.range) if (chars[i] in 'a'..'z') chars[i] = 'z'
                }
            }
        }
        return out?.let { String(it) } ?: t
    }

    private enum class Kind { PLACE, SOURCE, REASON, TIME }

    /** [written]: names are told from other words by how they are written. */
    private class Cue(val kind: Kind, val written: Boolean)

    private class Word(val range: IntRange, val text: String, val capital: Boolean) {
        val naming get() = NAMING.matches(text)
        val outcome get() = OUTCOME.matches(text)

        /** A word only a name would have here: neither one the rules know nor a word that goes with those. */
        val name get() = !naming && !outcome && text.length > 1 && text.all { it in 'a'..'z' || it in "&'’.-" } && !PLAIN.matches(text)
    }

    private fun cueOf(canonical: String, t: String, m: MatchResult): Cue {
        val word = m.groupValues[1].ifEmpty { m.groupValues[2] }
        val kind = when {
            word == "from" -> Kind.SOURCE
            word == "towards" || word == "for" -> Kind.REASON
            word == "at" || word == "to" || word == "@" -> Kind.PLACE
            else -> Kind.TIME
        }
        // "AT" is of a message in capitals, "at" and "At" of one that writes names in its own way.
        val written = if (kind == Kind.TIME || word == "@") canonical != canonical.uppercase() else canonical[m.range.first + 1] == t[m.range.first + 1]
        return Cue(kind, written)
    }

    /** The words from [start] on, up to the first that no name goes past. Empty when an account or card is named there. */
    private fun phrase(canonical: String, t: String, start: Int, last: Int, taken: (IntRange) -> Boolean): List<Word> {
        val out = ArrayList<Word>()
        var at = start
        while (at <= last) {
            val m = TOKEN.matchAt(t, at) ?: break
            val end = m.range.last - (m.value.length - m.value.trimEnd('.', '!', '?').length)
            if (end < m.range.first) break
            val range = m.range.first..end
            val text = t.substring(range)
            if (taken(range) || ENDS_NAME.matches(text) || (out.isNotEmpty() && text == "-")) break
            if (text in INSTRUMENT || text == "your") return emptyList()
            out += Word(range, text, canonical[range.first] in 'A'..'Z')
            if (m.range.last + 1 > last || t[m.range.last + 1] != ' ') break
            at = m.range.last + 2
        }
        return out
    }

    private fun namesDeciding(words: List<Word>, cue: Cue): List<Word> {
        if (words.isEmpty() || QUANTITY.matches(words[0].text)) return emptyList()
        fun written(w: Word) = !cue.written || w.capital
        val out = ArrayList<Word>()
        // "at DECLINED CAFE", "at APPLY NOW STORE": the name begins with the word and goes on.
        val lead = words.takeWhile { (it.naming || (cue.kind == Kind.PLACE && it.outcome)) && written(it) }
        val next = words.getOrNull(lead.size)
        if (next != null && next.name && written(next) && (cue.written || cue.kind == Kind.PLACE) && cue.kind != Kind.TIME) out += lead
        // "at CHAI POINTS": the word is anywhere in a phrase that is written as a name.
        if (cue.written && cue.kind != Kind.REASON && words.any { it.name && it.capital }) out += words.filter { it.naming && it.capital }
        return out
    }

    // "Due to insufficient funds" and "convert to EMI" lead to no party.
    private val CUE = Regex("""(?<![a-z0-9])(?:(?<!\bdue )(?<!\bconvert )(?<!\bconverted )(at|to|from|towards|for)|(?<= )(@)|[0-9]{2}:[0-9]{2}(?::[0-9]{2})?(?: ist)?) """)
    private val TOKEN = Regex("""[^ ,;:()/]+""")
    private val INSTRUMENT = setOf("card", "cards", "cc", "a/c", "ac", "acct", "account", "accounts", "atm", "vpa")
    private val ENDS_NAME = Regex(
        """on|ref|refno|upi|avl|avbl|avail|available|bal|not|via|using|through|thru|vide|rrn|utr|txn|has|have|is|was|will|from|by|to|at|for|""" +
            """towards|if|with|in|you|we|call|sms|neft|imps|rtgs|.*[0-9]{2}.*""",
    )
    private val QUANTITY = Regex("""no|nil|zero|low|just|only|flat|.*[0-9%].*""")

    /** Words the rules decide by that shops also put in their names. */
    private val NAMING = Regex(
        """points?|miles|fees?|charges?|penalty|surcharge|markup|emis?|instal?lments?|vouchers?|terms|interest|gst|cashback|""" +
            """rewards?|offers?|save|earn|win|off|convert|apply|now|hurry|statement|stmt|dues?|refunds?|reversal|limit|lmt|""" +
            """balance|outstanding|minimum|min|total|eligible|instant|instantly|get|avail|loan|deal|deals""",
    )

    /** Words that say how a payment went. */
    private val OUTCOME = Regex(
        """declined|failed|unsuccessful|cancelled|canceled|rejected|insufficient|blocked|scheduled|mandate|request|initiated|""" +
            """registered|approved|created|spent|debited|paid|sent|withdrawn|purchase|credited|received|deposited|refunded|""" +
            """reversed|charged|used|successful|completed""",
    )
    private val DECIDES = Regex("""\b(?:${NAMING.pattern}|${OUTCOME.pattern})\b""")

    /** Words that go with a fee, an instalment or a transfer, so they do not make a phrase a name. */
    private val PLAIN = Regex(
        """annual|late|joining|renewal|processing|monthly|quarterly|yearly|payment|payments|service|finance|cash|bank|credit|""" +
            """debit|home|personal|car|conversion|transaction|bill|transfer|the|and|of|or|your|jan[a-z]*|feb[a-z]*|march|""" +
            """apr(?:il)?|may|june?|july?|aug(?:ust)?|sep[a-z]*|oct(?:ober)?|nov(?:ember)?|dec(?:ember)?|due|to|as|a|an""",
    )
}
