package dev.thecodepapaya.cardmaxxing.core.parsing.detect

/**
 * Sender id normalisation of template-format.md 5.1, which catalog-schema.md (Sender) reuses for registry keys:
 * `AD-HDFCBK-S` -> `HDFCBK`, `VM-ICICIT` -> `ICICIT`, `jd-axisbk-t` -> `AXISBK`, `+919000000001` -> invalid.
 */
object SenderKeys {
    private val OPERATOR_PREFIX = Regex("^[A-Z0-9]{2}-(.+)$")
    private val CATEGORY_SUFFIX = Regex("^(.+)-[STPG]$")
    private val VALID = Regex("^[A-Z0-9]{2,20}$")

    /** The normalised id, or null when the header is not a valid sender id. */
    fun normalise(header: String): String? {
        var s = header.trim { it == ' ' || it == '\t' }
        s = buildString(s.length) { for (c in s) append(if (c in 'a'..'z') c - 32 else c) }
        OPERATOR_PREFIX.matchEntire(s)?.let { s = it.groupValues[1] }
        CATEGORY_SUFFIX.matchEntire(s)?.let { s = it.groupValues[1] }
        return if (VALID.matches(s)) s else null
    }
}
