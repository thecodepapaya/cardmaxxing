package dev.thecodepapaya.cardmaxxing.core.parsing.template

import java.util.regex.Pattern
import java.util.regex.PatternSyntaxException

/**
 * The portable regex dialect of template-format.md section 6: a recursive-descent parser for the grammar of 6.1
 * plus the static rules of 6.2. A pattern that passes behaves the same in Go RE2 and in java.util.regex
 * (OpenJDK and Android ICU). Patterns are never rewritten: the engine compiles the original string with flags 0.
 */
object RegexDialect {

    /** Result of a dialect check. [error] is null when the pattern conforms. */
    data class Analysis(
        /** Named groups in order of appearance. Valid only when [error] is null. */
        val groupNames: List<String>,
        /** True when the pattern can match the empty string (rule T11). */
        val matchesEmpty: Boolean,
        /** First grammar or static-rule violation (rule T02), or null. */
        val error: String?,
    ) {
        val conforms: Boolean get() = error == null
    }

    /** Checks the pattern against the grammar of 6.1 and the rules of 6.2 (1 to 3). Never throws. */
    fun analyse(pattern: String): Analysis =
        try {
            val parser = Parser(pattern)
            val ast = parser.parsePattern()
            checkNesting(ast)
            Analysis(parser.names.toList(), nullable(ast), null)
        } catch (e: DialectException) {
            Analysis(emptyList(), false, e.message ?: "pattern outside the dialect")
        }

    /** Rule T03: compile exactly as the engine does, with flags 0. Null when it compiles. */
    fun compileError(pattern: String): String? =
        try {
            Pattern.compile(pattern, 0)
            null
        } catch (e: PatternSyntaxException) {
            e.description ?: "does not compile"
        }

    // ------------------------------------------------------------------------------------------------ AST

    private sealed interface Node

    private data class Alt(val branches: List<Seq>) : Node

    private data class Seq(val pieces: List<Piece>) : Node

    /** max null = unbounded. counted = written as {..}. ranged = written {n,m} (an explicit upper bound). */
    private data class Quant(val min: Int, val max: Int?, val counted: Boolean, val ranged: Boolean = false)

    private data class Piece(val atom: Node, val quant: Quant?) : Node

    private object Lit : Node

    private data class Group(val name: String?, val body: Alt) : Node

    private class DialectException(message: String) : RuntimeException(message)

    // ------------------------------------------------------------------------------------------------ parser

    private const val META = ".^$|?*+()[]{}\\"
    private const val ESCAPABLE = ".^$|?*+()[]{}\\-/"
    private const val CLASS_FORBIDDEN = "[]\\-^&{}"
    private const val CLASS_ESCAPABLE = "[]\\-^&{}.$|?*+()/"
    private val GROUP_NAME = Regex("^[a-z][a-zA-Z0-9]{0,31}$")

    /** The set W of template-format.md 5.2. */
    internal fun isW(cp: Int): Boolean =
        cp in 0x09..0x0D || cp == 0x20 || cp == 0x85 || cp == 0xA0 || cp == 0x1680 || cp in 0x2000..0x200A ||
            cp == 0x2028 || cp == 0x2029 || cp == 0x202F || cp == 0x205F || cp == 0x3000

    private fun isForbiddenRaw(cp: Int): Boolean =
        cp in 0x00..0x1F || cp == 0x7F || (isW(cp) && cp != 0x20)

    private class Parser(pattern: String) {
        private val cps: IntArray = pattern.codePoints().toArray()
        private var pos = 0
        val names = LinkedHashSet<String>()

        private fun peek(offset: Int = 0): Int = if (pos + offset < cps.size) cps[pos + offset] else -1
        private fun atEnd() = pos >= cps.size
        private fun fail(msg: String): Nothing = throw DialectException("$msg at position $pos")
        private fun cpStr(cp: Int) = String(Character.toChars(cp))

        fun parsePattern(): Alt {
            if (cps.isEmpty()) fail("empty pattern")
            if (peek() == '^'.code) pos++
            val alt = parseAlternation(depth = 0)
            if (!atEnd()) {
                // Only a final '$' can remain.
                if (peek() == '$'.code && pos == cps.size - 1) {
                    pos++
                } else {
                    fail("unexpected '${cpStr(peek())}'")
                }
            }
            return alt
        }

        private fun parseAlternation(depth: Int): Alt {
            val branches = mutableListOf(parseSequence(depth))
            while (peek() == '|'.code) {
                pos++
                branches += parseSequence(depth)
            }
            return Alt(branches)
        }

        private fun parseSequence(depth: Int): Seq {
            val pieces = mutableListOf<Piece>()
            while (!atEnd()) {
                val c = peek()
                if (c == '|'.code || c == ')'.code) break
                if (c == '$'.code) {
                    if (depth == 0 && pos == cps.size - 1) break
                    fail("'$' allowed only as the last character")
                }
                val atom = parseAtom(depth)
                val quant = parseQuantifier()
                pieces += Piece(atom, quant)
            }
            return Seq(pieces)
        }

        private fun parseAtom(depth: Int): Node {
            val c = peek()
            when (c) {
                '('.code -> return parseGroup(depth)
                '['.code -> {
                    parseClass()
                    return Lit
                }
                '.'.code -> {
                    pos++
                    return Lit
                }
                '\\'.code -> {
                    val next = peek(1)
                    if (next == -1) fail("trailing backslash")
                    if (next > 0x7F || ESCAPABLE.indexOf(next.toChar()) < 0) fail("escape '\\${cpStr(next)}' not allowed")
                    pos += 2
                    return Lit
                }
                '^'.code -> fail("'^' allowed only as the first character")
                '*'.code, '+'.code, '?'.code -> fail("quantifier without an atom")
                '{'.code, '}'.code -> fail("brace must be escaped")
                ']'.code -> fail("']' must be escaped")
            }
            if (isForbiddenRaw(c)) fail("character U+%04X not allowed".format(c))
            pos++
            return Lit
        }

        private fun parseGroup(depth: Int): Group {
            pos++ // (
            if (peek() != '?'.code) fail("unnamed capturing group; use (?: ... )")
            pos++
            val name: String?
            when (peek()) {
                ':'.code -> {
                    pos++
                    name = null
                }
                '<'.code -> {
                    pos++
                    val sb = StringBuilder()
                    while (!atEnd() && peek() != '>'.code) {
                        sb.appendCodePoint(peek())
                        pos++
                    }
                    if (atEnd()) fail("unterminated group name")
                    pos++ // >
                    val n = sb.toString()
                    if (!GROUP_NAME.matches(n)) fail("bad group name '$n'")
                    if (!names.add(n)) fail("duplicate group name '$n'")
                    name = n
                }
                else -> fail("group construct '(?${if (atEnd()) "" else cpStr(peek())}' not allowed")
            }
            val body = parseAlternation(depth + 1)
            if (peek() != ')'.code) fail("missing ')'")
            pos++
            return Group(name, body)
        }

        private fun parseClass() {
            pos++ // [
            if (peek() == '^'.code) pos++
            var items = 0
            while (true) {
                if (atEnd()) fail("unterminated class")
                if (peek() == ']'.code) {
                    if (items == 0) fail("empty class")
                    pos++
                    return
                }
                val first = parseClassChar()
                if (peek() == '-'.code && peek(1) != ']'.code) {
                    pos++
                    val second = parseClassChar()
                    if (second < first) fail("reversed class range")
                }
                items++
            }
        }

        private fun parseClassChar(): Int {
            val c = peek()
            if (c == -1) fail("unterminated class")
            if (c == '\\'.code) {
                val next = peek(1)
                if (next == -1) fail("trailing backslash")
                if (next > 0x7F || CLASS_ESCAPABLE.indexOf(next.toChar()) < 0) fail("class escape '\\${cpStr(next)}' not allowed")
                pos += 2
                return next
            }
            if (c <= 0x7F && CLASS_FORBIDDEN.indexOf(c.toChar()) >= 0) fail("'${cpStr(c)}' must be escaped in a class")
            if (isForbiddenRaw(c)) fail("character U+%04X not allowed in a class".format(c))
            pos++
            return c
        }

        private fun parseQuantifier(): Quant? {
            val q: Quant = when (peek()) {
                '*'.code -> { pos++; Quant(0, null, false) }
                '+'.code -> { pos++; Quant(1, null, false) }
                '?'.code -> { pos++; Quant(0, 1, false) }
                '{'.code -> parseCounted()
                else -> return null
            }
            if (peek() == '?'.code) pos++ // lazy
            val n = peek()
            if (n == '*'.code || n == '+'.code || n == '?'.code || n == '{'.code) fail("possessive or repeated quantifier")
            return q
        }

        private fun parseCounted(): Quant {
            pos++ // {
            val n = parseNumber() ?: fail("bad counted quantifier")
            var m: Int? = n
            var ranged = false
            if (peek() == ','.code) {
                pos++
                m = if (peek() == '}'.code) null else (parseNumber() ?: fail("bad counted quantifier"))
                ranged = m != null
            }
            if (peek() != '}'.code) fail("bad counted quantifier")
            pos++
            if (n > 100 || (m != null && (m > 100 || m < n))) fail("counted quantifier out of range")
            return Quant(n, m, true, ranged)
        }

        private fun parseNumber(): Int? {
            val start = pos
            while (peek() in '0'.code..'9'.code) pos++
            if (pos == start) return null
            if (pos - start > 3) fail("counted quantifier out of range")
            if (cps[start] == '0'.code && pos - start > 1) fail("leading zero in counted quantifier")
            var v = 0
            for (i in start until pos) v = v * 10 + (cps[i] - '0'.code)
            return v
        }
    }

    // ------------------------------------------------------------------------------------------------ 6.2 rules 2, 3

    private fun checkNesting(alt: Alt) = walkAlt(alt, insideRepeated = false, countedProduct = 1)

    private fun walkAlt(alt: Alt, insideRepeated: Boolean, countedProduct: Int) {
        for (seq in alt.branches) for (piece in seq.pieces) {
            val q = piece.quant
            val unbounded = q != null && q.max == null
            if (insideRepeated && unbounded) {
                throw DialectException("unbounded quantifier inside a repeated group")
            }
            var product = countedProduct
            if (q != null && q.counted && q.max != null) {
                product = countedProduct * maxOf(q.max, 1)
                if (product > 1000) throw DialectException("nested counted quantifiers exceed 1000")
            }
            val atom = piece.atom
            if (atom is Group) {
                // As the Go validator (api/internal/templates): only *, +, {n,} and {n,m} with m > 1 make a group
                // "repeated". A fixed count {n} does not, so (?:[0-9]+){3} is allowed (its bound still counts in rule 3).
                val repeats = q != null && (q.max == null || (q.ranged && q.max > 1))
                walkAlt(atom.body, insideRepeated || repeats, product)
            }
        }
    }

    private fun nullable(node: Node): Boolean = when (node) {
        is Alt -> node.branches.any { nullable(it) }
        is Seq -> node.pieces.all { nullable(it) }
        is Piece -> (node.quant != null && node.quant.min == 0) || nullable(node.atom)
        is Group -> nullable(node.body)
        Lit -> false
    }
}
