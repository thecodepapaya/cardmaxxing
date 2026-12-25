package dev.thecodepapaya.cardmaxxing.net

import dev.thecodepapaya.cardmaxxing.core.parsing.scrub.ScrubRules

/** Thrown when something tried to send text that is not scrubbed. Never caught by the net package: it is a bug. */
class UnscrubbedPayloadError(message: String) : IllegalStateException(message)

/**
 * The last check before SMS-derived text leaves the phone (architecture: only the scrubbed text of an unmatched
 * message may leave). It is a hard assertion, not a filter: a failure throws [UnscrubbedPayloadError] and nothing
 * is sent. The parse pipeline is meant to refuse such text earlier (phone-data-model 8.1 step 6); reaching this
 * check with bad text means a bug upstream. DefaultParsePipeline wraps requestTemplate in a catch-all and queues
 * the message for review, so a refusal here does not crash the app; nothing is sent either way.
 *
 * The text rules are not written here (D68). They are data, the `scrub_rules` part of the active data pack, given by the
 * caller; the parse pipeline and the server interpret the same file (docs/specs/scrub-check.md). The only rule kept in
 * code is the request shape: the sender id must be a normalised id, ^[A-Z0-9]{2,20}$ (template-format.md 5.1).
 */
object ScrubbedPayloadGuard {
    private val SENDER_ID = Regex("^[A-Z0-9]{2,20}$")

    /** Null when [text] may be sent, else why not (the reason never quotes the text). */
    fun problem(senderId: String, text: String, rules: ScrubRules): String? =
        if (!SENDER_ID.matches(senderId)) "sender id is not normalised" else rules.check(text)?.message

    /** Throws [UnscrubbedPayloadError] unless [text] may be sent. */
    fun assertSendable(senderId: String, text: String, rules: ScrubRules) {
        problem(senderId, text, rules)?.let { throw UnscrubbedPayloadError("refusing to upload: $it") }
    }
}
