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
 * - sender id is a normalised id, ^[A-Z0-9]{2,20}$;
 * - the server's other unscrubbed_text checks: no currency marker followed by a digit, no e-mail address or UPI id,
 *   no link.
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
        if (text.any { it != ' ' && (Character.isWhitespace(it) || it in NON_CANONICAL_SPACES) }) return "text is not canonical"
        // The server's further unscrubbed_text checks (api/internal/templating/scrub.go). The server refuses such
        // text only after it has left the phone, so the phone refuses it first.
        if (CURRENCY_AMOUNT.containsMatchIn(text)) return "text contains an unscrubbed amount"
        if (AT_ADDRESS.containsMatchIn(text)) return "text contains an e-mail address or UPI id"
        if (LINK.containsMatchIn(text)) return "text contains a link"
        return null
    }

    /** Characters of template-format.md 5.2's set W that [Character.isWhitespace] does not report. */
    private const val NON_CANONICAL_SPACES = "\u0085\u00A0\u2007\u202F"

    // "\b" written out as an ASCII lookbehind, as in Go's RE2, whatever the platform regex engine does with \b.
    // Unicode case folding, as Go's (?i) does ("rſ" folds to "rs").
    private val CURRENCY_AMOUNT = java.util.regex.Pattern.compile(
        "(?:(?<![A-Za-z0-9_])rs\\.?|(?<![A-Za-z0-9_])inr|\u20B9) ?\\p{Nd}",
        java.util.regex.Pattern.CASE_INSENSITIVE or java.util.regex.Pattern.UNICODE_CASE,
    ).toRegex()
    private val AT_ADDRESS = Regex("[A-Za-z0-9._-]@[A-Za-z]")
    private val LINK = Regex("(?<![A-Za-z0-9_])(?:https?://|www\\.)", setOf(RegexOption.IGNORE_CASE))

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
