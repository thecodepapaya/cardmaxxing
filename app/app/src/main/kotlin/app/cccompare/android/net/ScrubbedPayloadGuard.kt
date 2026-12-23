package app.cccompare.android.net

/** Thrown when something tried to send text that is not scrubbed. Never caught by the net package: it is a bug. */
class UnscrubbedPayloadError(message: String) : IllegalStateException(message)

/**
 * The last check before SMS-derived text leaves the phone (architecture: only the scrubbed text of an unmatched
 * message may leave). It is a hard assertion, not a filter: a failure throws [UnscrubbedPayloadError] and nothing
 * is sent. The parse pipeline is meant to refuse such text earlier (phone-data-model 8.1 step 6); reaching this
 * check with bad text means a bug upstream. DefaultParsePipeline wraps requestTemplate in a catch-all and queues
 * the message for review, so a refusal here does not crash the app; nothing is sent either way.
 *
 * Rules, at least as strict as the server's (api/openapi.yaml, template-format.md 9.1):
 * - no run of 4 or more digits. The server counts ASCII digits only; this also counts any Unicode decimal digit
 *   (Devanagari and other scripts), so a number cannot slip out in another script;
 * - 1 to 2000 code points, and no line breaks or other whitespace than single spaces (the text is canonical);
 * - sender id is a normalised id, ^[A-Z0-9]{2,20}$.
 */
object ScrubbedPayloadGuard {
    const val MAX_CODE_POINTS = 2000
    private val SENDER_ID = Regex("^[A-Z0-9]{2,20}$")

    /** Null when [text] may be sent, else why not (the reason never quotes the text). */
    fun problem(senderId: String, text: String): String? {
        if (!SENDER_ID.matches(senderId)) return "sender id is not normalised"
        if (text.isBlank()) return "text is empty"
        if (text.codePointCount(0, text.length) > MAX_CODE_POINTS) return "text is longer than $MAX_CODE_POINTS code points"
        if (longestDigitRun(text) >= 4) return "text contains a run of 4 or more digits"
        if (text.any { it != ' ' && Character.isWhitespace(it) }) return "text is not canonical"
        return null
    }

    fun isSendable(senderId: String, text: String): Boolean = problem(senderId, text) == null

    /** Throws [UnscrubbedPayloadError] unless [isSendable]. */
    fun assertSendable(senderId: String, text: String) {
        problem(senderId, text)?.let { throw UnscrubbedPayloadError("refusing to upload: $it") }
    }

    internal fun longestDigitRun(text: String): Int {
        var longest = 0
        var run = 0
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            run = if (Character.isDigit(cp)) run + 1 else 0
            if (run > longest) longest = run
            i += Character.charCount(cp)
        }
        return longest
    }
}
