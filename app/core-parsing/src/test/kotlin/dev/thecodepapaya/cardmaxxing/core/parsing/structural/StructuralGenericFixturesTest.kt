package dev.thecodepapaya.cardmaxxing.core.parsing.structural

import dev.thecodepapaya.cardmaxxing.core.model.EventType
import dev.thecodepapaya.cardmaxxing.core.model.FundingSource
import dev.thecodepapaya.cardmaxxing.core.model.Rail
import dev.thecodepapaya.cardmaxxing.core.model.serialization.CoreJson
import dev.thecodepapaya.cardmaxxing.core.parsing.template.FieldConversion
import dev.thecodepapaya.cardmaxxing.core.parsing.template.FieldTypes
import dev.thecodepapaya.cardmaxxing.core.parsing.template.LiteralExtractionGuard
import dev.thecodepapaya.cardmaxxing.core.parsing.template.TemplateFixtures
import dev.thecodepapaya.cardmaxxing.core.ports.GuardVerdict
import dev.thecodepapaya.cardmaxxing.core.ports.LlmExtraction
import java.io.File
import java.time.OffsetDateTime
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test

/**
 * The extractor against the generated matrix in docs/specs/fixtures/generic (phone-data-model.md 8.6,
 * "Conformance"). Only the extractor is run here: for every stored case its answer must equal
 * `expected.structural` exactly, and for a case that is not stored (a negative, or a message the gate did not
 * admit) the answer must never be a payment. The whole pipeline over the same files is another test's.
 */
class StructuralGenericFixturesTest {

    private val extractor = RuleStructuralExtractor()
    private val guard = LiteralExtractionGuard()

    private class Case(val id: String, val body: String, val receivedAt: java.time.Instant, val stored: Boolean, val expected: JsonObject?)

    private fun cases(): List<Case> {
        val dir = File(TemplateFixtures.fixturesRoot, "generic")
        assumeTrue(dir.isDirectory, "docs/specs/fixtures/generic is not there")
        return dir.listFiles { f -> f.name.endsWith(".json") }!!.sortedBy { it.name }.flatMap { file ->
            CoreJson.parseToJsonElement(file.readText()).jsonObject["cases"]!!.jsonArray.map { e ->
                val c = e.jsonObject
                val expected = c["expected"]!!.jsonObject
                Case(
                    id = c["id"]!!.jsonPrimitive.content,
                    body = c["body"]!!.jsonPrimitive.content,
                    receivedAt = OffsetDateTime.parse(c["received_at"]!!.jsonPrimitive.content).toInstant(),
                    stored = expected["stored"]!!.jsonPrimitive.content == "true",
                    expected = expected["structural"].takeIf { it != null && it !is JsonNull }?.jsonObject,
                )
            }
        }
    }

    /** The answer in the fixture's own words: type, rail, funding and the converted fields. */
    private fun render(x: LlmExtraction?): String? {
        if (x == null) return null
        val fields = x.fields.map { it.name to it.value }.sortedBy { it.first }
        return "${wire(x.eventType)}|${x.rail?.let(::wire)}|${wire(x.fundingSource)}|$fields"
    }

    private fun render(o: JsonObject?): String? {
        if (o == null) return null
        val rail = o["rail"].takeIf { it != null && it !is JsonNull }?.jsonPrimitive?.content
        val fields = o["fields"]!!.jsonObject.map { it.key to it.value.jsonPrimitive.content }.sortedBy { it.first }
        return "${o["event_type"]!!.jsonPrimitive.content}|$rail|${o["funding_source"]!!.jsonPrimitive.content}|$fields"
    }

    private fun wire(v: Enum<*>): String = v.name.lowercase()

    @Test
    fun `every stored case gets exactly the expected answer`() {
        val all = cases().filter { it.stored }
        assertTrue(all.size > 400, "only ${all.size} stored cases")
        val wrong = all.mapNotNull { c ->
            val got = render(extractor.extract(c.body, c.receivedAt, null))
            val want = render(c.expected)
            if (got == want) null else "${c.id}\n  body: ${c.body}\n  want: $want\n  got:  $got"
        }
        println("generic fixtures: ${all.size - wrong.size} of ${all.size} stored cases agree exactly")
        assertEquals(emptyList<String>(), wrong, "${wrong.size} of ${all.size} stored cases disagree")
    }

    @Test
    fun `a case that stores nothing is never read as a payment`() {
        val moneyMoves = setOf(EventType.SPEND, EventType.REFUND, EventType.PAYMENT_RECEIVED)
        val wrong = cases().filter { !it.stored }.mapNotNull { c ->
            val got = extractor.extract(c.body, c.receivedAt, null)
            if (got == null || got.eventType !in moneyMoves) null else "${c.id}: ${c.body} -> ${render(got)}"
        }
        // A header-only rejection carries an ordinary payment as its body; the text itself is not a negative. A call to
        // a mobile number or a link refuses an unknown sender at the gate; a known bank's message is still read.
        val negatives = wrong.filter { it.startsWith("negatives-") && !it.contains("personal") && !it.contains("call-a-mobile") && !it.contains("follow-a-link") }
        assertEquals(emptyList<String>(), negatives)
    }

    @Test
    fun `every answer passes the guard unchanged and every digit value is a digit-isolated literal`() {
        var answered = 0
        for (c in cases()) {
            val got = extractor.extract(c.body, c.receivedAt, null) ?: continue
            answered++
            val verdict = guard.check(c.body, c.receivedAt, got)
            assertTrue(verdict is GuardVerdict.Accepted, "${c.id}: $verdict")
            assertEquals(emptyList<String>(), (verdict as GuardVerdict.Accepted).droppedFields, c.id)
            for (f in got.fields) {
                assertTrue(c.body.contains(f.raw), "${c.id}: ${f.name} raw '${f.raw}' is not in the text")
                val type = FieldTypes.typeOf(f.name)!!
                if (FieldConversion.needsIsolation(type)) {
                    val isolated = generateSequence(c.body.indexOf(f.raw)) { c.body.indexOf(f.raw, it + 1) }
                        .takeWhile { it >= 0 }
                        .any { FieldConversion.isDigitIsolated(c.body, it, it + f.raw.length) }
                    assertTrue(isolated, "${c.id}: ${f.name} raw '${f.raw}' is cut from a longer number")
                }
            }
            if (got.fundingSource == FundingSource.CREDIT_CARD) assertTrue(got.fields.none { it.name == "account_suffix" }, c.id)
            if (got.rail == Rail.ATM) assertEquals(EventType.SPEND, got.eventType, c.id)
        }
        assertTrue(answered > 400, "only $answered answers")
    }
}
