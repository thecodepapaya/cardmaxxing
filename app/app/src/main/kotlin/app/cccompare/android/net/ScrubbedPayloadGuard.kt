package app.cccompare.android.net

import java.util.regex.Pattern
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** Thrown when something tried to send text that is not scrubbed. Never caught by the net package: it is a bug. */
class UnscrubbedPayloadError(message: String) : IllegalStateException(message)

/**
 * The last check before SMS-derived text leaves the phone (architecture: only the scrubbed text of an unmatched
 * message may leave). It is a hard assertion, not a filter: a failure throws [UnscrubbedPayloadError] and nothing
 * is sent. The parse pipeline is meant to refuse such text earlier (phone-data-model 8.1 step 6); reaching this
 * check with bad text means a bug upstream. DefaultParsePipeline wraps requestTemplate in a catch-all and queues
 * the message for review, so a refusal here does not crash the app; nothing is sent either way.
 *
 * The text rules are not written here (D68). They are data: docs/specs/scrub-check/scrub-check.json, packaged as the
 * Java resource `scrub-check.json` (app/app/build.gradle.kts) and loaded once. The server's check
 * (api/internal/scrubcheck) loads the same file, so the two cannot drift; this object is a generic interpreter of it
 * (docs/specs/scrub-check.md). The only rule kept in code is the request shape: the sender id must be a normalised
 * id, ^[A-Z0-9]{2,20}$ (template-format.md 5.1), which the server checks when it decodes the request.
 */
object ScrubbedPayloadGuard {
    private val SENDER_ID = Regex("^[A-Z0-9]{2,20}$")
    private const val RESOURCE = "scrub-check.json"

    /** The first rule [text] breaks, in file order, or null. */
    data class Violation(val ruleId: String, val reason: String, val message: String)

    /** The packaged rule set, parsed on first use. Call [preload] from a coroutine to make that happen off the main thread. */
    internal val rules: ScrubRules by lazy {
        val stream = ScrubbedPayloadGuard::class.java.classLoader?.getResourceAsStream(RESOURCE)
            ?: error("$RESOURCE is not packaged")
        ScrubRules.parse(stream.use { it.readBytes().toString(Charsets.UTF_8) })
    }

    /** Loads and parses the rule file on the IO dispatcher, once. The callers that upload run this first. */
    suspend fun preload() {
        withContext(Dispatchers.IO) { rules }
    }

    /** The shared text check alone, without the sender id. */
    fun check(text: String): Violation? = rules.check(text)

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

/**
 * Interpreter of docs/specs/scrub-check.md. Unknown kinds, steps or format versions are errors, so an old build never
 * silently skips a rule it does not understand. Patterns are compiled with [Pattern.compile] and no flags, as in
 * template-format.md 6.
 */
internal class ScrubRules private constructor(
    private val foldDigits: Boolean,
    private val pad: Boolean,
    private val rules: List<Rule>,
) {
    private class Rule(
        val id: String,
        val kind: String,
        val reason: String,
        val message: String,
        val pattern: Pattern? = null,
        val max: Int = 0,
        val ranges: List<IntRange> = emptyList(),
    )

    val ruleIds: List<String> get() = rules.map { it.id }

    fun check(text: String): ScrubbedPayloadGuard.Violation? {
        var input: String? = null
        for (r in rules) {
            val broken = when (r.kind) {
                "require_match", "reject_match" -> {
                    val s = input ?: patternInput(text).also { input = it }
                    r.pattern!!.matcher(s).find() == (r.kind == "reject_match")
                }
                "max_code_points" -> text.codePointCount(0, text.length) > r.max
                "forbid_code_points" -> anyCodePoint(text) { cp -> r.ranges.any { cp in it } }
                else -> error("unreachable")
            }
            if (broken) return ScrubbedPayloadGuard.Violation(r.id, r.reason, r.message)
        }
        return null
    }

    /** Calls [f] on each code point of [s] until it returns true; a lone surrogate is one code point. */
    private inline fun anyCodePoint(s: String, f: (Int) -> Boolean): Boolean {
        var i = 0
        while (i < s.length) {
            val cp = s.codePointAt(i)
            if (f(cp)) return true
            i += Character.charCount(cp)
        }
        return false
    }

    private fun patternInput(text: String): String {
        var s = text
        if (foldDigits) {
            val sb = StringBuilder(s.length)
            anyCodePoint(s) { cp ->
                if ((cp < '0'.code || cp > '9'.code) && Character.getType(cp) == Character.DECIMAL_DIGIT_NUMBER.toInt()) {
                    sb.append('0')
                } else {
                    sb.appendCodePoint(cp)
                }
                false
            }
            s = sb.toString()
        }
        if (pad) s = " $s "
        return s
    }

    companion object {
        fun parse(json: String): ScrubRules {
            val root = Json.parseToJsonElement(json).jsonObject
            require(root["format_version"]?.jsonPrimitive?.int == 1) { "unsupported format_version" }
            var fold = false
            var pad = false
            for (step in root["pattern_input"]?.jsonArray.orEmpty()) {
                when (val name = step.jsonPrimitive.content) {
                    "fold_decimal_digits" -> fold = true
                    "pad_with_spaces" -> pad = true
                    else -> throw IllegalArgumentException("unknown pattern_input step $name")
                }
            }
            val rules = (root["rules"] as JsonArray).map { it.jsonObject.toRule() }
            require(rules.isNotEmpty()) { "no rules" }
            return ScrubRules(fold, pad, rules)
        }

        private fun JsonObject.str(k: String): String = this[k]?.jsonPrimitive?.content ?: throw IllegalArgumentException("missing $k")

        private fun JsonObject.toRule(): Rule {
            val id = str("id")
            val kind = str("kind")
            val reason = str("reason")
            val message = str("message")
            return when (kind) {
                "require_match", "reject_match" -> Rule(id, kind, reason, message, pattern = Pattern.compile(str("pattern"), 0))
                "max_code_points" -> Rule(id, kind, reason, message, max = this["max"]!!.jsonPrimitive.int.also { require(it >= 1) })
                "forbid_code_points" -> Rule(
                    id, kind, reason, message,
                    ranges = this["code_points"]!!.jsonArray.map { parseRange(it.jsonPrimitive.content) }.also { require(it.isNotEmpty()) },
                )
                else -> throw IllegalArgumentException("rule $id: unknown kind $kind")
            }
        }

        private fun parseCp(s: String): Int {
            require(s.startsWith("U+")) { "bad code point $s" }
            return s.substring(2).toInt(16).also { require(it in 0..0x10FFFF) { "bad code point $s" } }
        }

        private fun parseRange(s: String): IntRange {
            val parts = s.split('-')
            require(parts.size in 1..2) { "bad range $s" }
            val lo = parseCp(parts[0])
            val hi = if (parts.size == 2) parseCp(parts[1]) else lo
            require(hi >= lo) { "bad range $s" }
            return lo..hi
        }
    }
}
