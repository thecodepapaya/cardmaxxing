package app.cccompare.core.parsing.template

import app.cccompare.core.ports.TemplateMode
import java.io.File
import java.time.Instant
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestFactory

/**
 * Conformance with template-format.md section 13: every fixture in docs/specs/fixtures/templates, every invalid
 * fixture, and every seed template under db/seeds/templates when that directory exists.
 */
class TemplateConformanceTest {

    private val engine = DefaultTemplateEngine()
    private val validator = TemplateValidator(engine)

    @Test
    fun `fixture directory is not empty`() {
        assertTrue(TemplateFixtures.caseFiles().size >= 30, "expected the template fixtures")
        assertTrue(TemplateFixtures.invalidFiles().isNotEmpty(), "expected the invalid fixtures")
    }

    @TestFactory
    fun `every template fixture`(): List<DynamicTest> = TemplateFixtures.caseFiles().map { file ->
        DynamicTest.dynamicTest(file.nameWithoutExtension) { runCase(TemplateFixtures.Case(file, TemplateFixtures.read(file))) }
    }

    @TestFactory
    fun `every template in the fixtures validates cleanly`(): List<DynamicTest> = TemplateFixtures.caseFiles().flatMap { file ->
        TemplateFixtures.read(file)["templates"]!!.jsonArray.mapIndexed { i, t ->
            DynamicTest.dynamicTest("${file.nameWithoutExtension}[$i]") {
                val r = validator.validate(t)
                assertTrue(r.valid, "${file.name} template $i: ${r.violations}")
            }
        }
    }

    @TestFactory
    fun `every invalid fixture reports its rule`(): List<DynamicTest> = TemplateFixtures.invalidFiles().map { file ->
        DynamicTest.dynamicTest(file.nameWithoutExtension) {
            val json = TemplateFixtures.read(file)
            val expected = json["expected"]!!.jsonObject
            assertEquals(false, expected["valid"]!!.jsonPrimitive.boolean)
            val rule = expected["rule"]!!.jsonPrimitive.content
            val r = validator.validate(json["template"]!!)
            assertEquals(rule, r.lowestRule?.name, "${file.name}: ${r.violations}")
        }
    }

    private fun runCase(c: TemplateFixtures.Case) {
        val report = engine.evaluate(c.sender, c.sms, c.receivedAt, c.mode, c.stored)
        val exp = c.expected
        assertEquals(exp["canonical_text"]!!.jsonPrimitive.content, report.canonicalText, "canonical_text")
        assertEquals(engine.canonicalText(c.sms), report.canonicalText)
        val expSender = exp["normalized_sender"]!!.let { if (it is JsonNull) null else it.jsonPrimitive.content }
        assertEquals(expSender, report.normalizedSender, "normalized_sender")

        val expAttempts = exp["attempts"]!!.jsonArray.map {
            it.jsonObject["template_id"]!!.jsonPrimitive.content to it.jsonObject["outcome"]!!.jsonPrimitive.content
        }
        val actualAttempts = report.attempts.map { it.templateId to it.outcome.name.lowercase() }
        assertEquals(expAttempts, actualAttempts, "attempts; details: ${report.attempts}")

        val shouldMatch = exp["match"]!!.jsonPrimitive.boolean
        val viaInterface = engine.match(c.sender, c.sms, c.receivedAt, c.mode, c.stored)
        if (shouldMatch) {
            val m = checkNotNull(report.match) { "expected a match: ${report.attempts}" }
            val result = exp["result"]!!.jsonObject
            assertEquals(result["template_id"]!!.jsonPrimitive.content, m.template.id)
            assertEquals(result["template_version"]!!.jsonPrimitive.content.toLong(), m.template.version)
            assertEquals(result["event_type"]!!.jsonPrimitive.content, enumJson(m.extraction.eventType))
            assertEquals(result["rail"]!!.let { if (it is JsonNull) null else it.jsonPrimitive.content }, m.extraction.rail?.let { enumJson(it) })
            assertEquals(result["funding_source"]!!.jsonPrimitive.content, enumJson(m.extraction.fundingSource))
            assertEquals(
                TemplateFixtures.normalise(result["fields"]!!.jsonObject),
                TemplateFixtures.normalise(TemplateFixtures.toJson(m.values)),
                "result.fields",
            )
            assertEquals(m.extraction, viaInterface)
        } else {
            assertNull(report.match)
            assertNull(viaInterface)
        }

        (exp["template_state_after"] as? JsonObject)?.let { after ->
            val actual = report.stateAfter(c.stored).associate { it.template.id to it.state }
            for ((id, st) in after) {
                assertEquals(TemplateFixtures.state(id, st.jsonObject), actual[id], "template_state_after[$id]")
            }
        }

        (c.json["rehydration"] as? JsonArray)?.let { runRehydration(c, it) }
    }

    private fun runRehydration(c: TemplateFixtures.Case, items: JsonArray) {
        val t = c.templates.single { it.scrubbedSample != null }
        for (item in items) {
            val o = item.jsonObject
            val set = Placeholders.SampleSet.valueOf(o["sample_set"]!!.jsonPrimitive.content)
            val text = o["text"]!!.jsonPrimitive.content
            assertEquals(text, Placeholders.rehydrate(t.scrubbedSample!!, set)!!.text, "rehydrated text, set $set")
            val report = engine.testDetailed(t, t.senders.first(), text, TemplateValidator.REHYDRATION_RECEIVED_AT)
            val m = checkNotNull(report.match) { "set $set: ${report.attempts}" }
            assertEquals(
                TemplateFixtures.normalise(o["expected_fields"]!!.jsonObject),
                TemplateFixtures.normalise(TemplateFixtures.toJson(m.values)),
                "rehydration set $set",
            )
        }
        assertTrue(validator.rehydrationErrors(t).isEmpty())
    }

    private fun enumJson(e: Enum<*>): String = e.name.lowercase()

    // ------------------------------------------------------------------------------------------------ seeds

    /**
     * Seed templates, when db/seeds/templates exists. Each JSON file holds a template, an array of templates, or
     * {"templates": [...], "samples": [...]}. Every template must validate; every sample
     * ({"sender", "received_at", "sms", and optionally "template_id", "fields", "match"}) must give that outcome.
     */
    @TestFactory
    fun `every seed template and sample`(): List<DynamicTest> {
        val dir = File(TemplateFixtures.repoRoot, "db/seeds/templates")
        assumeTrue(dir.isDirectory, "db/seeds/templates does not exist yet")
        val files = dir.walkTopDown().filter { it.isFile && it.name.endsWith(".json") }.sortedBy { it.path }.toList()
        assumeTrue(files.isNotEmpty(), "no JSON seed files in db/seeds/templates")
        return files.map { file -> DynamicTest.dynamicTest(file.relativeTo(dir).path) { runSeed(file) } }
    }

    private fun runSeed(file: File) {
        val root = app.cccompare.core.model.serialization.CoreJson.parseToJsonElement(file.readText())
        val now = Instant.parse("2026-12-23T00:00:00Z")
        val store = TemplateStore(validator)
        val applied = store.loadJson(root, now)
        assertTrue(applied.rejected.isEmpty(), "${file.name}: ${applied.rejected}")
        val samples = (root as? JsonObject)?.get("samples") as? JsonArray ?: return
        for (s in samples) {
            val o = s.jsonObject
            val receivedAt = TemplateFixtures.instant(o["received_at"]!!.jsonPrimitive.content)
            val report = engine.evaluate(o["sender"]!!.jsonPrimitive.content, o["sms"]!!.jsonPrimitive.content, receivedAt, TemplateMode.NEW, store.all)
            val shouldMatch = o["match"]?.jsonPrimitive?.boolean ?: true
            if (!shouldMatch) {
                assertNull(report.match, "${file.name}: unexpected match ${report.attempts}")
                continue
            }
            val m = checkNotNull(report.match) { "${file.name}: no match ${report.attempts}" }
            o["template_id"]?.let { assertEquals(it.jsonPrimitive.content, m.template.id) }
            (o["fields"] as? JsonObject)?.let {
                assertEquals(TemplateFixtures.normalise(it), TemplateFixtures.normalise(TemplateFixtures.toJson(m.values)))
            }
        }
    }
}
