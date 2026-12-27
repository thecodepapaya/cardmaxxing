package dev.thecodepapaya.cardmaxxing.core.parsing.detect

/**
 * Currencies other than the rupee and how their figures are written (phone-data-model.md 8.8). A fixed list of codes
 * and symbols; no exchange rate is known here. Text is after [Lexicon.fold].
 */
object ForeignCurrency {
    /** ISO 4217 codes that are read as one next to a number. */
    private val CODES = listOf(
        "usd", "eur", "gbp", "aed", "sgd", "jpy", "aud", "cad", "chf", "cny", "hkd", "thb", "myr", "sar", "qar", "kwd", "omr",
        "bhd", "jod", "tnd", "nzd", "lkr", "npr", "bdt", "btn", "mvr", "mur", "idr", "vnd", "php", "krw", "twd", "zar", "sek",
        "nok", "dkk", "pln", "czk", "huf", "rub", "ils", "egp", "kes", "mxn", "brl", "isk", "ars", "clp", "uah", "kzt", "uzs", "azn",
        "khr", "mmk", "pkr", "ngn", "ghs", "tzs", "ugx", "etb", "bnd", "fjd", "iqd", "lyd",
    )

    /** Codes that are also words: "TRY 1,250.00" is Turkish lira, "try 2 more" is not. Read only before or after two decimals. */
    private val WORD_CODES = listOf("try", "mad", "ron", "cop", "pen", "gel", "mop", "amd", "lak")

    /** Say that a sum is not in rupees, but not in which currency. A figure with one has no value, so it is never an amount. */
    private val UNCLEAR = listOf("dollars", "dollar", "dhs", "dirhams", "dirham", "riyals", "riyal", "ringgit", "baht")

    /** The same, and also short words or initials ("RM 2 MART"): only with two decimals. */
    private val UNCLEAR_WORDS = listOf("rm", "dh")
    private val NEEDS_DECIMALS = (WORD_CODES + UNCLEAR_WORDS).toSet()

    /** Symbols that name their country, then the bare ones, read as Indian banks use them. */
    private val SYMBOLS = listOf(
        "us$" to "USD", "u.s.$" to "USD", "u.s. $" to "USD", "sg$" to "SGD", "s$" to "SGD", "au$" to "AUD", "a$" to "AUD",
        "ca$" to "CAD", "c$" to "CAD", "hk$" to "HKD", "nz$" to "NZD", "cn¥" to "CNY",
        "$" to "USD", "€" to "EUR", "£" to "GBP", "¥" to "JPY",
    )
    private val NAMES = listOf("us dollars" to "USD", "us dollar" to "USD", "euros" to "EUR", "euro" to "EUR")

    /** Currencies whose smallest unit is a thousandth. */
    private val THREE_DECIMALS = setOf("KWD", "BHD", "OMR", "JOD", "TND", "IQD", "LYD")

    /** Every code that is no word, as a regex alternation. */
    val CODE_PATTERN: String = CODES.joinToString("|")
    private val WORD_PATTERN = (CODES + WORD_CODES + NAMES.map { it.first } + UNCLEAR + UNCLEAR_WORDS).joinToString("|")
    private val SYMBOL_PATTERN = SYMBOLS.joinToString("|") { Regex.escape(it.first) }

    /** A mark that may stand before a number; a letter before a bare symbol makes it an unknown one ("R$ 5"). */
    val BEFORE_PATTERN: String = """(?<![a-z0-9])(?:$WORD_PATTERN)[.:\-]?|(?<![a-z])(?:$SYMBOL_PATTERN)|(?<![a-z])[a-z]{1,3}[$€£¥]|[$€£¥]"""
    val AFTER_PATTERN: String = """(?:$WORD_PATTERN)(?![a-z])|$SYMBOL_PATTERN"""

    /** A number in any country's writing. [hundredths] says what it means, or that it cannot be told. */
    const val NUMBER_PATTERN: String = """[0-9]+(?:[.,][0-9]+)*(?![0-9])"""

    /** The ISO code of [mark] (a code, a symbol or a name, any case), or null when it is none known. */
    fun codeOf(mark: String): String? {
        val m = bare(mark)
        SYMBOLS.firstOrNull { it.first == m }?.let { return it.second }
        NAMES.firstOrNull { it.first == m }?.let { return it.second }
        return if (m in CODES || m in WORD_CODES) m.uppercase() else null
    }

    private fun bare(mark: String) = Lexicon.fold(mark).trim(' ', '.', ':', '-')

    /** False for a word such as "try" beside a plain number. */
    internal fun isMoney(mark: String, number: String): Boolean = bare(mark) !in NEEDS_DECIMALS || TWO_DECIMALS.containsMatchIn(number)

    private val TWO_DECIMALS = Regex("""[.,][0-9]{2}$""")
    private val CENTS = Regex("""\.[0-9]{2}""")
    private val PLAIN = Regex("""[0-9]{1,13}""")

    /** Thousands (`1,234,567`), and the Indian way with commas (`1,25,000`). */
    private val COMMA_GROUPS = Regex("""[1-9][0-9]{0,2}(?:,[0-9]{3})+|[1-9][0-9]?(?:,[0-9]{2})+,[0-9]{3}""")
    private val DOT_GROUPS = Regex("""[1-9][0-9]{0,2}(?:\.[0-9]{3})+""")

    /**
     * What [number] says in hundredths of [currency], or null when it can be read two ways or not at all:
     * `14.50` and `14,50` are 1450; `1,234.56` and `1.234,56` are 123456; `1,234` is 123400; `1.234` could be either.
     * A currency with three decimals must have a value that hundredths can hold.
     */
    fun hundredths(number: String, currency: String): Long? {
        val three = currency in THREE_DECIMALS
        // "USD .99": the figure begins at the point.
        if (CENTS.matches(number)) return number.substring(1).toLong()
        val last = number.lastIndexOfAny(charArrayOf('.', ','))
        if (last < 0) return whole(number)?.times(100)
        val mark = number[last]
        val other = if (mark == '.') ',' else '.'
        val head = number.substring(0, last)
        val tail = number.substring(last + 1)
        val isDecimal = when {
            // The other mark before it groups the thousands, so this one is the decimal mark, and there is one.
            other in head -> if (mark in head) return null else true
            mark in head -> false
            tail.length <= 2 -> true
            tail.length > 3 -> return null
            // "1,234" is a thousand and more, except where three decimals are usual; "1.234" is never clear.
            mark == ',' -> if (three) return null else false
            else -> if (three) true else return null
        }
        if (!isDecimal) return whole(number)?.times(100)
        val units = whole(head) ?: return null
        val fraction = when (tail.length) {
            1 -> tail.toLong() * 10
            2 -> tail.toLong()
            3 -> if (three && tail.endsWith('0')) tail.dropLast(1).toLong() else return null
            else -> return null
        }
        return units * 100 + fraction
    }

    /** A whole number, grouped or not. */
    private fun whole(s: String): Long? {
        if (!PLAIN.matches(s) && !COMMA_GROUPS.matches(s) && !DOT_GROUPS.matches(s)) return null
        return s.filter { it in '0'..'9' }.takeIf { it.length <= 13 }?.toLong()
    }
}
