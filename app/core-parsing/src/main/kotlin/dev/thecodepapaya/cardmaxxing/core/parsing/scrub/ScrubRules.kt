package dev.thecodepapaya.cardmaxxing.core.parsing.scrub

import java.util.regex.Pattern
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** The first rule a text breaks (docs/specs/scrub-check.md). [message] never quotes the text. */
data class ScrubViolation(val ruleId: String, val reason: String, val message: String)

/**
 * Interpreter of docs/specs/scrub-check.md: the one scrubbed-text check of the phone (D68). The rule file is
 * docs/specs/scrub-check/scrub-check.json, packaged into this module's jar as the Java resource `scrub-check.json`
 * (core-parsing/build.gradle.kts); the Go API loads the same file. The parse pipeline (before consent) and the app's
 * last check before upload (net/ScrubbedPayloadGuard) both use [shared], so they run the same code on the same file. Unknown kinds, steps or format versions are errors, so an old build never
 * silently skips a rule it does not understand. Patterns are compiled with [Pattern.compile] and no flags, as in
 * template-format.md 6.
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
        private const val RESOURCE = "scrub-check.json"

        /** The packaged rule set, read and parsed once, on first use (callers on the main thread should warm it elsewhere). */
        val shared: ScrubRules by lazy {
            val stream = ScrubRules::class.java.classLoader?.getResourceAsStream(RESOURCE) ?: error("$RESOURCE is not packaged")
            parse(stream.use { it.readBytes().toString(Charsets.UTF_8) })
        }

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
