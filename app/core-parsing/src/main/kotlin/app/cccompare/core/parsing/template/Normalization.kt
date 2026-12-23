package app.cccompare.core.parsing.template

/** Input normalisation of template-format.md section 5. */
object Normalization {

    private val OPERATOR_PREFIX = Regex("^[A-Z0-9]{2}-(.+)$")
    private val CATEGORY_SUFFIX = Regex("^(.+)-[STPG]$")
    private val VALID_ID = Regex("^[A-Z0-9]{2,20}$")

    /**
     * Section 5.1: "AD-HDFCBK-S" -> "HDFCBK", "jd-axisbk-t" -> "AXISBK". Null when the sender is invalid
     * (for example a phone number), in which case no template applies.
     */
    fun senderId(raw: String): String? {
        var s = raw.trim { it == ' ' || it == '\t' }
        s = buildString(s.length) { for (c in s) append(if (c in 'a'..'z') c - 32 else c) }
        OPERATOR_PREFIX.matchEntire(s)?.let { s = it.groupValues[1] }
        CATEGORY_SUFFIX.matchEntire(s)?.let { s = it.groupValues[1] }
        return if (VALID_ID.matches(s)) s else null
    }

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
}
