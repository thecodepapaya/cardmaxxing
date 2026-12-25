package dev.thecodepapaya.cardmaxxing.core.model.serialization

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.time.DateTimeException
import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * JSON as the data pack allows it (data-pack.md section 3): UTF-8 without a byte-order mark, no key twice, ASCII keys,
 * integers only and within 2^53 - 1, no unpaired surrogate, at most [MAX_DEPTH] levels. kotlinx.serialization's own
 * parser is laxer (it keeps the last of two equal keys and reads unquoted words), and the scraper and the server refuse
 * what this refuses. Every failure is an [IllegalArgumentException] that never quotes the text.
 */
object StrictJson {
    const val MAX_INTEGER = 9007199254740991L
    private const val MAX_DEPTH = 32

    fun parse(bytes: ByteArray): JsonElement {
        val text = try {
            Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString()
        } catch (e: CharacterCodingException) {
            throw IllegalArgumentException("not UTF-8", e)
        }
        return Parser(text).document()
    }

    /** [parse], then the JSON types [deserializer] declares ([JsonTypeCheck]), then its decode with [CoreJson]. */
    fun <T> decode(deserializer: DeserializationStrategy<T>, bytes: ByteArray): T = decode(deserializer, parse(bytes))

    fun <T> decode(deserializer: DeserializationStrategy<T>, tree: JsonElement): T {
        JsonTypeCheck.firstProblem(deserializer.descriptor, tree)?.let { throw IllegalArgumentException(it) }
        return try {
            CoreJson.decodeFromJsonElement(deserializer, tree)
        } catch (e: DateTimeException) { // from the java.time serializers; the decoder does not wrap it
            throw IllegalArgumentException("a malformed date", e)
        }
    }

    /** Throws unless [values] are ascending and each is there once, the order the parts are written in. */
    fun requireAscending(values: List<String>, what: String) =
        require((1 until values.size).all { values[it - 1] < values[it] }) { "$what are not ascending and unique" }

    private class Parser(private val s: String) {
        private var at = 0

        fun document(): JsonElement {
            val value = value(0)
            space()
            if (at != s.length) fail("text after the value")
            return value
        }

        private fun value(depth: Int): JsonElement {
            space()
            return when (peek()) {
                '{' -> container(depth, ::objectBody)
                '[' -> container(depth, ::arrayBody)
                '"' -> JsonPrimitive(string())
                't' -> word("true", JsonPrimitive(true))
                'f' -> word("false", JsonPrimitive(false))
                'n' -> word("null", JsonNull)
                else -> integer()
            }
        }

        private inline fun container(depth: Int, body: (Int) -> JsonElement): JsonElement {
            if (depth == MAX_DEPTH) fail("nested too deep")
            at++
            space()
            return body(depth + 1)
        }

        private fun objectBody(depth: Int): JsonElement {
            val out = LinkedHashMap<String, JsonElement>()
            if (take('}')) return JsonObject(out)
            do {
                space()
                val key = string()
                if (key.any { it > '\u007f' }) fail("a key is not ASCII")
                space()
                expect(':')
                if (out.put(key, value(depth)) != null) fail("an object has a key twice")
                space()
            } while (take(','))
            expect('}')
            return JsonObject(out)
        }

        private fun arrayBody(depth: Int): JsonElement {
            val out = ArrayList<JsonElement>()
            if (take(']')) return JsonArray(out)
            do {
                out += value(depth)
                space()
            } while (take(','))
            expect(']')
            return JsonArray(out)
        }

        private fun string(): String {
            expect('"')
            val out = StringBuilder()
            while (true) {
                val c = next()
                when {
                    c == '"' -> break
                    c < ' ' -> fail("a control character in a string")
                    c == '\\' -> out.append(escape())
                    else -> out.append(c)
                }
            }
            var i = 0
            while (i < out.length) {
                val cp = out.codePointAt(i)
                if (cp in 0xD800..0xDFFF) fail("an unpaired surrogate")
                i += Character.charCount(cp)
            }
            return out.toString()
        }

        private fun escape(): Char = when (val c = next()) {
            '"', '\\', '/' -> c
            'b' -> '\b'
            'f' -> '\u000c'
            'n' -> '\n'
            'r' -> '\r'
            't' -> '\t'
            'u' -> {
                var n = 0
                repeat(4) {
                    val h = next()
                    val digit = if (h <= 'f') Character.digit(h, 16) else -1
                    if (digit < 0) fail("a bad escape")
                    n = n * 16 + digit
                }
                n.toChar()
            }
            else -> fail("a bad escape")
        }

        private fun integer(): JsonElement {
            val start = at
            take('-')
            val digits = at
            while (at < s.length && s[at] in '0'..'9') at++
            if (at == digits || (s[digits] == '0' && at - digits > 1)) fail("not a value")
            if (at < s.length && s[at] in ".eE") fail("a number is not an integer")
            val n = s.substring(start, at).toLongOrNull()
            if (n == null || n !in -MAX_INTEGER..MAX_INTEGER) fail("an integer out of range")
            return JsonPrimitive(n)
        }

        private fun word(word: String, value: JsonElement): JsonElement {
            if (!s.startsWith(word, at)) fail("not a value")
            at += word.length
            return value
        }

        private fun space() {
            while (at < s.length && s[at] in " \t\n\r") at++
        }

        private fun peek(): Char = if (at < s.length) s[at] else fail("cut short")
        private fun next(): Char = peek().also { at++ }
        private fun take(c: Char): Boolean = (at < s.length && s[at] == c).also { if (it) at++ }
        private fun expect(c: Char) { if (!take(c)) fail("'$c' expected") }
        private fun fail(why: String): Nothing = throw IllegalArgumentException("not strict JSON at $at: $why")
    }
}
