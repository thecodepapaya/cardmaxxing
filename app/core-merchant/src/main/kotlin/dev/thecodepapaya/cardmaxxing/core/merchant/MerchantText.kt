package dev.thecodepapaya.cardmaxxing.core.merchant

import java.text.Normalizer
import java.util.Locale

/** Text helpers shared by the cleaner and the categoriser. Pure functions. */
object MerchantText {
    /** Separators: anything that is not a letter, digit or combining mark, in any script. */
    private val NON_ALNUM = Regex("[^\\p{L}\\p{N}\\p{M}]+")

    /** Combining marks on a Latin letter (accents). Marks in other scripts, such as Devanagari vowel signs, stay. */
    private val LATIN_MARKS = Regex("(?<=\\p{IsLatin})\\p{M}+")
    private val LETTER_OR_DIGIT = Regex("[\\p{L}\\p{N}]")

    /**
     * Lower case with accents on Latin letters folded away (`Café` -> `cafe`), compatibility forms unfolded
     * (`ﬁ` -> `fi`), locale independent. Text in other scripts keeps its letters and marks, recomposed (NFC).
     */
    fun fold(s: String): String {
        val decomposed = Normalizer.normalize(s, Normalizer.Form.NFKD)
        val stripped = LATIN_MARKS.replace(decomposed, "")
        return Normalizer.normalize(stripped, Normalizer.Form.NFC).lowercase(Locale.ROOT)
    }

    /**
     * The key form of phone-data-model.md `MerchantNormaliser.key`: lower case, every run of non-alphanumerics
     * replaced by one space, trimmed. Letters and digits of every script count as alphanumeric, so a merchant name
     * written in Devanagari keeps a key. Null for null or a string with no letters or digits.
     */
    fun basicKey(s: String?): String? {
        if (s == null) return null
        val k = NON_ALNUM.replace(fold(s), " ").trim()
        return if (LETTER_OR_DIGIT.containsMatchIn(k)) k else null
    }

    fun tokens(key: String): List<String> = if (key.isEmpty()) emptyList() else key.split(' ')

    fun compact(key: String): String = key.replace(" ", "")

    /** True when [needle] occurs in [hay] as a contiguous run of whole tokens. Returns the start index or -1. */
    fun indexOfPhrase(hay: List<String>, needle: List<String>): Int {
        if (needle.isEmpty() || needle.size > hay.size) return -1
        outer@ for (i in 0..hay.size - needle.size) {
            for (j in needle.indices) if (hay[i + j] != needle[j]) continue@outer
            return i
        }
        return -1
    }
}
