package dev.thecodepapaya.cardmaxxing.core.parsing.scrub

import dev.thecodepapaya.cardmaxxing.core.model.serialization.StrictJson
import java.util.regex.Pattern
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.longOrNull

/** The first rule a text breaks (docs/specs/scrub-check.md). [message] never quotes the text. */
data class ScrubViolation(val ruleId: String, val reason: String, val message: String)

/**
 * Interpreter of docs/specs/scrub-check.md: the one scrubbed-text check of the phone (D68). The rules are the data pack's
 * `scrub_rules` part, and only the active pack's apply (D107); the Go API runs the same file. The parse pipeline (before
 * consent) and the last check before upload (net/ScrubbedPayloadGuard) both use this class. Unknown kinds, steps,
 * properties or format versions are errors, so a rule this build does not understand refuses its pack and is never
 * skipped. Patterns are compiled with [Pattern.compile] and no flags, as in template-format.md 6.
 */
class ScrubRules private constructor(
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

    fun check(text: String): ScrubViolation? {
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
            if (broken) return ScrubViolation(r.id, r.reason, r.message)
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
        private val ID = Regex("[a-z][a-z0-9_]{0,39}")
        private val CODE_POINTS = Regex("U\\+([0-9A-F]{4,6})(?:-U\\+([0-9A-F]{4,6}))?")
        private val REASONS = setOf("text_empty", "text_too_long", "not_canonical", "unscrubbed_text")

        /** Throws [IllegalArgumentException] for a file that breaks scrub-check.schema.json, has a rule id twice or a pattern that does not compile. */
        fun parse(bytes: ByteArray): ScrubRules {
            val root = StrictJson.parse(bytes) as? JsonObject
            require(root != null && root.keys == setOf("format_version", "description", "pattern_input", "rules")) { "scrub rules: bad properties" }
            require(root.integer("format_version") == 1L) { "scrub rules: unknown format" }
            root.text("description")
            val steps = root.list("pattern_input").map { (it as? JsonPrimitive)?.takeIf(JsonPrimitive::isString)?.content }
            require(steps.toSet().size == steps.size && steps.all { it == "fold_decimal_digits" || it == "pad_with_spaces" }) { "scrub rules: bad pattern_input" }
            val rules = root.list("rules").map { requireNotNull(it as? JsonObject) { "scrub rules: a rule is not an object" }.toRule() }
            require(rules.isNotEmpty()) { "scrub rules: no rules" }
            require(rules.distinctBy { it.id }.size == rules.size) { "scrub rules: a rule id is used twice" }
            return ScrubRules("fold_decimal_digits" in steps, "pad_with_spaces" in steps, rules)
        }

        private fun JsonObject.toRule(): Rule {
            val id = text("id")
            val kind = text("kind")
            val reason = text("reason")
            val message = text("message")
            require(ID.matches(id) && reason in REASONS && length(message) in 1..120) { "scrub rules: a rule has a bad id, reason or message" }
            val own = when (kind) {
                "require_match", "reject_match" -> "pattern"
                "max_code_points" -> "max"
                "forbid_code_points" -> "code_points"
                else -> throw IllegalArgumentException("scrub rule $id: unknown kind")
            }
            require(keys == setOf("id", "kind", "reason", "message", own)) { "scrub rule $id: bad properties" }
            return when (own) {
                "pattern" -> text(own).let { pattern ->
                    require(length(pattern) in 1..1000) { "scrub rule $id: bad pattern length" }
                    Rule(id, kind, reason, message, pattern = Pattern.compile(pattern, 0))
                }
                "max" -> Rule(id, kind, reason, message, max = integer(own).also { require(it >= 1) { "scrub rule $id: bad max" } }.coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
                else -> Rule(id, kind, reason, message, ranges = list(own).map(::range).also { require(it.isNotEmpty()) { "scrub rule $id: no code points" } })
            }
        }

        private fun range(e: JsonElement): IntRange {
            val (from, to) = requireNotNull((e as? JsonPrimitive)?.takeIf { it.isString }?.let { CODE_POINTS.matchEntire(it.content) }) { "scrub rules: bad code points" }.destructured
            val first = from.toInt(16)
            val last = if (to.isEmpty()) first else to.toInt(16)
            require(last in first..Character.MAX_CODE_POINT) { "scrub rules: bad code points" }
            return first..last
        }

        private fun length(s: String) = s.codePointCount(0, s.length)

        private fun JsonObject.text(k: String): String =
            requireNotNull((this[k] as? JsonPrimitive)?.takeIf { it.isString }) { "scrub rules: $k is not a string" }.content

        private fun JsonObject.integer(k: String): Long =
            requireNotNull((this[k] as? JsonPrimitive)?.takeIf { !it.isString }?.longOrNull) { "scrub rules: $k is not an integer" }

        private fun JsonObject.list(k: String): JsonArray = requireNotNull(this[k] as? JsonArray) { "scrub rules: $k is not a list" }
    }
}
