package dev.thecodepapaya.cardmaxxing.core.parsing.template

import dev.thecodepapaya.cardmaxxing.core.ports.SenderHeader

/** Input normalisation of template-format.md section 5. */
object Normalization {

    private val OPERATOR_PREFIX = Regex("^[A-Z0-9]{2}-(.+)$")
    private val CATEGORY_SUFFIX = Regex("^(.+)-([A-Z])$")
    private val VALID_ID = Regex("^[A-Z0-9]{2,20}$")

    /**
     * Section 5.1 with the category kept: "AD-HDFCBK-S" -> (HDFCBK, 'S'), "VM-ICICIT" -> (ICICIT, null),
     * "ad-hdfcbk-x" -> (HDFCBK, 'X'), "JM-HDFC-BK" -> (HDFCBK, null). Null when the sender is invalid (for example a
     * phone number). Any single suffix letter is dropped, not a fixed list, and inner hyphens are removed. The category
     * is upper case, or null when the header had none; the template engine ignores it, the phone's sender filter uses it.
     */
    fun senderHeader(raw: String): SenderHeader? {
        var s = raw.trim { it == ' ' || it == '\t' }
        s = buildString(s.length) { for (c in s) append(if (c in 'a'..'z') c - 32 else c) }
        OPERATOR_PREFIX.matchEntire(s)?.let { s = it.groupValues[1] }
        var category: Char? = null
        CATEGORY_SUFFIX.matchEntire(s)?.let {
            s = it.groupValues[1]
            category = it.groupValues[2][0]
        }
        s = s.replace("-", "")
        return if (VALID_ID.matches(s)) SenderHeader(s, category) else null
    }

    /**
     * Section 5.1: "AD-HDFCBK-S" -> "HDFCBK", "jd-axisbk-t" -> "AXISBK". Null when the sender is invalid
     * (for example a phone number), in which case no template applies.
     */
    fun senderId(raw: String): String? = senderHeader(raw)?.key

    /**
     * Section 5.2: every maximal run of W characters becomes one U+0020, then one leading and one trailing space
     * are removed. Nothing else changes.
     */
    fun canonicalText(body: String): String {
        val sb = StringBuilder(body.length)
        var inRun = false
        var i = 0
        while (i < body.length) {
            val cp = body.codePointAt(i)
            if (RegexDialect.isW(cp)) {
                if (!inRun) sb.append(' ')
                inRun = true
            } else {
                sb.appendCodePoint(cp)
                inRun = false
            }
            i += Character.charCount(cp)
        }
        var start = 0
        var end = sb.length
        if (end > 0 && sb[0] == ' ') start = 1
        if (end > start && sb[end - 1] == ' ') end--
        return sb.substring(start, end)
    }

    /**
     * For each UTF-16 index i of [body] (and body.length), the index in [canonicalText] of body where that char lands.
     * A char of a W run maps to where the run's single space would sit; a non-W char maps to its own position.
     * So a span [s, e) of non-W chars at both ends lands at [off[s], off[e - 1] + 1).
     */
    fun canonicalOffsets(body: String): IntArray {
        val off = IntArray(body.length + 1)
        var n = 0
        var pending = false
        var i = 0
        while (i < body.length) {
            val cp = body.codePointAt(i)
            val size = Character.charCount(cp)
            if (RegexDialect.isW(cp)) {
                pending = true
                for (k in 0 until size) off[i + k] = n
            } else {
                if (pending && n > 0) n++
                pending = false
                for (k in 0 until size) off[i + k] = n + k
                n += size
            }
            i += size
        }
        off[body.length] = n
        return off
    }
}
