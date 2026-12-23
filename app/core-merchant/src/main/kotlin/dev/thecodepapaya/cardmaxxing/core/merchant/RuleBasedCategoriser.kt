package dev.thecodepapaya.cardmaxxing.core.merchant

/**
 * Dictionary and keyword categoriser over [MerchantRules]. Pure and deterministic.
 *
 * Order:
 * 1. **Dictionary.** Every dictionary name found in the key is a candidate:
 *    - the whole key equals the name, with or without spaces: confidence [EXACT];
 *    - the name's tokens appear as a run of whole tokens in the key: [PHRASE]. Names shorter than four characters
 *      (`ioc`, `kfc`, `lic`) only ever match exactly, and single-token names of four or five characters
 *      (`shell`, `lulu`) only as the first token, because short words collide with ordinary words;
 *    - a name of six or more characters inside the key with spaces removed (`zomatoorder` holds `zomato`): [COMPACT];
 *    - when nothing matched exactly, a key of six or more characters whose last token is cut short mid-word
 *      against a longer name, because SMS truncates merchant names (`swiggy instama`): [TRUNCATED].
 *
 *    The longest name wins, then the higher confidence. A null-category name (a blocker) that wins makes the
 *    result unknown and stops the keyword step. Two different categories tied on both is unknown. A one-word
 *    name that is not the whole key is vetoed (unknown) when the key also holds a keyword of another category.
 * 2. **Keywords.** Each category scores the summed length of its keyword phrases found in the key. One category
 *    alone: [KEYWORD_ALONE]. Several: the top score wins with [KEYWORD_CONTESTED] if it is strictly higher, else
 *    unknown.
 * 3. **VPA.** If the key gave nothing, steps 1 and 2 run on the VPA's name part ([MerchantKeyCleaner.vpaName]) and
 *    the confidence is multiplied by [VPA_FACTOR].
 */
class RuleBasedCategoriser internal constructor(private val c: CompiledRules) : MerchantCategoriser {
    constructor(rules: MerchantRules = MerchantRules.bundled()) : this(CompiledRules(rules))

    private val cleaner = MerchantKeyCleaner(c)

    override fun categorise(merchantKey: String?, vpa: String?): CategoryResult {
        val key = MerchantText.basicKey(merchantKey)
        if (key != null) {
            val r = fromText(key)
            if (r != null) return r
        }
        val vpaKey = cleaner.vpaName(vpa) ?: return CategoryResult.UNKNOWN
        val r = fromText(vpaKey) ?: return CategoryResult.UNKNOWN
        if (r.category == null) return CategoryResult.UNKNOWN
        return CategoryResult(r.category, r.confidence * VPA_FACTOR, CategorySource.VPA, r.matched)
    }

    /** Null when neither the dictionary nor a keyword said anything; UNKNOWN when they spoke but disagreed. */
    private fun fromText(key: String): CategoryResult? {
        dictionary(key)?.let { return it }
        return keywords(key)
    }

    private class Candidate(val name: CompiledRules.Name, val confidence: Double)

    private fun dictionary(key: String): CategoryResult? {
        val tokens = MerchantText.tokens(key)
        val compact = MerchantText.compact(key)
        val found = HashMap<String, Candidate>()
        fun offer(n: CompiledRules.Name, conf: Double) {
            val prev = found[n.key]
            if (prev == null || prev.confidence < conf) found[n.key] = Candidate(n, conf)
        }

        c.byKey[key]?.let { offer(it, EXACT) }
        c.byCompact[compact]?.let { offer(it, EXACT) }
        for ((i, t) in tokens.withIndex()) {
            for (n in c.byFirstToken[t].orEmpty()) {
                if (n.compact.length < SHORT) continue
                if (n.tokens.size == 1 && n.compact.length < LONG && i != 0) continue
                if (i + n.tokens.size <= tokens.size && tokens.subList(i, i + n.tokens.size) == n.tokens) {
                    offer(n, PHRASE)
                }
            }
        }
        if (compact.length >= LONG) {
            val exact = found.values.any { it.confidence == EXACT }
            for (n in c.names) {
                if (n.compact.length >= LONG && n.compact != compact && compact.contains(n.compact)) offer(n, COMPACT)
                if (!exact && isTruncationOf(tokens, n.tokens)) offer(n, TRUNCATED)
            }
        }
        if (found.isEmpty()) return null

        val ranked = found.values.sortedWith(
            compareByDescending<Candidate> { it.name.compact.length }.thenByDescending { it.confidence },
        )
        val best = ranked.first()
        val tiedOther = ranked.drop(1).any {
            it.name.compact.length == best.name.compact.length && it.confidence == best.confidence &&
                it.name.category != best.name.category
        }
        if (tiedOther || best.name.category == null) return CategoryResult(null, 0.0, CategorySource.NONE, best.name.key)
        // A one-word name found inside a longer key (`shell` in `shell beach cafe`) is vetoed by a keyword of
        // another category: the word may be part of an unrelated name.
        if (best.name.tokens.size == 1 && best.confidence < EXACT && keywordScores(key).keys.any { it != best.name.category }) {
            return CategoryResult(null, 0.0, CategorySource.NONE, best.name.key)
        }
        return CategoryResult(best.name.category, best.confidence, CategorySource.DICTIONARY, best.name.key)
    }

    /** `swiggy instama` against `swiggy instamart`: leading tokens equal, the last one cut short mid-word. */
    private fun isTruncationOf(key: List<String>, name: List<String>): Boolean {
        if (key.size > name.size) return false
        val last = key.lastIndex
        for (i in 0 until last) if (key[i] != name[i]) return false
        val cut = key[last]
        return cut.length >= MIN_TRUNCATED_TOKEN && cut.length < name[last].length && name[last].startsWith(cut)
    }

    private fun keywords(key: String): CategoryResult? {
        val longest = HashMap<String, CompiledRules.Term>()
        val score = keywordScores(key, longest)
        if (score.isEmpty()) return null
        val ranked = score.entries.sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
        val top = ranked.first()
        val matched = longest[top.key]!!.tokens.joinToString(" ")
        if (ranked.size == 1) return CategoryResult(top.key, KEYWORD_ALONE, CategorySource.KEYWORD, matched)
        if (top.value > ranked[1].value) return CategoryResult(top.key, KEYWORD_CONTESTED, CategorySource.KEYWORD, matched)
        return CategoryResult(null, 0.0, CategorySource.NONE, null)
    }

    /** Category -> summed length of its keyword phrases in [key]; [longest] collects each category's longest. */
    private fun keywordScores(
        key: String,
        longest: MutableMap<String, CompiledRules.Term> = HashMap(),
    ): Map<String, Int> {
        val tokens = MerchantText.tokens(key)
        val score = HashMap<String, Int>()
        for ((i, t) in tokens.withIndex()) {
            for (term in c.termsByFirstToken[t].orEmpty()) {
                if (i + term.tokens.size <= tokens.size && tokens.subList(i, i + term.tokens.size) == term.tokens) {
                    score.merge(term.category, term.length, Int::plus)
                    val prev = longest[term.category]
                    if (prev == null || prev.length < term.length) longest[term.category] = term
                }
            }
        }
        return score
    }

    companion object {
        const val EXACT = 0.95
        const val PHRASE = 0.9
        const val COMPACT = 0.8
        const val TRUNCATED = 0.75
        const val KEYWORD_ALONE = 0.7
        const val KEYWORD_CONTESTED = 0.62
        const val VPA_FACTOR = 0.9

        /** Names shorter than this match only exactly. */
        private const val SHORT = 4

        /** Single-token names shorter than this match only as the first token; compact matching needs this many. */
        private const val LONG = 6

        /** A truncated last token must keep at least this many characters. */
        private const val MIN_TRUNCATED_TOKEN = 3
    }
}
