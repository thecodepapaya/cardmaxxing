package app.cccompare.core.merchant

import java.text.Normalizer
import java.util.Locale

/** Text helpers shared by the cleaner and the categoriser. Pure functions. */
object MerchantText {
    private val NON_ALNUM = Regex("[^a-z0-9]+")
    private val MARKS = Regex("\\p{M}+")

    /** Lower case with accents folded away (`Café` -> `cafe`), locale independent. */
    fun fold(s: String): String =
        MARKS.replace(Normalizer.normalize(s, Normalizer.Form.NFKD), "").lowercase(Locale.ROOT)

    /**
     * The key form of phone-data-model.md `MerchantNormaliser.key`: lower case, every run of non-alphanumerics
     * replaced by one space, trimmed. Null for null or a string with no letters or digits.
     */
    fun basicKey(s: String?): String? {
        if (s == null) return null
        val k = NON_ALNUM.replace(fold(s), " ").trim()
        return k.ifEmpty { null }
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
