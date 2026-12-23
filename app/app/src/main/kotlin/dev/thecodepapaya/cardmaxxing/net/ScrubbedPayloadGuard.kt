package dev.thecodepapaya.cardmaxxing.net

import dev.thecodepapaya.cardmaxxing.core.parsing.scrub.ScrubRules
import dev.thecodepapaya.cardmaxxing.core.parsing.scrub.ScrubViolation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Thrown when something tried to send text that is not scrubbed. Never caught by the net package: it is a bug. */
class UnscrubbedPayloadError(message: String) : IllegalStateException(message)

/**
 * The last check before SMS-derived text leaves the phone (architecture: only the scrubbed text of an unmatched
 * message may leave). It is a hard assertion, not a filter: a failure throws [UnscrubbedPayloadError] and nothing
 * is sent. The parse pipeline is meant to refuse such text earlier (phone-data-model 8.1 step 6); reaching this
 * check with bad text means a bug upstream. DefaultParsePipeline wraps requestTemplate in a catch-all and queues
 * the message for review, so a refusal here does not crash the app; nothing is sent either way.
 *
 * The text rules are not written here (D68). They are data: docs/specs/scrub-check/scrub-check.json, interpreted by
 * core-parsing's [ScrubRules.shared], which the parse pipeline also uses; the server's check
 * (api/internal/scrubcheck) loads the same file, so none of them can drift (docs/specs/scrub-check.md). The only rule kept in code is the request shape: the sender id must be a normalised
 * id, ^[A-Z0-9]{2,20}$ (template-format.md 5.1), which the server checks when it decodes the request.
 */
object ScrubbedPayloadGuard {
    private val SENDER_ID = Regex("^[A-Z0-9]{2,20}$")

    /** The shared rule set, parsed on first use. Call [preload] from a coroutine to make that happen off the main thread. */
    internal val rules: ScrubRules get() = ScrubRules.shared

    /** Loads and parses the rule file on the IO dispatcher, once. The callers that upload run this first. */
    suspend fun preload() {
        withContext(Dispatchers.IO) { rules }
    }

    /** The shared text check alone, without the sender id. */
    fun check(text: String): ScrubViolation? = rules.check(text)

    /** Null when [text] may be sent, else why not (the reason never quotes the text). */
    fun problem(senderId: String, text: String): String? {
        if (!SENDER_ID.matches(senderId)) return "sender id is not normalised"
        return check(text)?.message
    }

    fun isSendable(senderId: String, text: String): Boolean = problem(senderId, text) == null

    /** Throws [UnscrubbedPayloadError] unless [isSendable]. */
    fun assertSendable(senderId: String, text: String) {
        problem(senderId, text)?.let { throw UnscrubbedPayloadError("refusing to upload: $it") }
    }
}
