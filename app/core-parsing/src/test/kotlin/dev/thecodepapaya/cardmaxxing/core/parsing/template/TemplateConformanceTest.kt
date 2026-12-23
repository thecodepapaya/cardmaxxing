package dev.thecodepapaya.cardmaxxing.core.parsing.template

import dev.thecodepapaya.cardmaxxing.core.ports.TemplateMode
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
 * fixture, and every seed template and sample under db/seeds/templates and db/seeds/templates-more.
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
     * Curated seed templates under db/seeds/templates and db/seeds/templates-more (whichever exist). Every JSON file
     * is scanned; each element (a top-level object, an array item, or an item of {"templates": [...]} /
     * {"samples": [...]}) is classified by shape: an object with "pattern" is a template, one with "sms" is a sample,
     * anything else (sender registries) is skipped. Seed templates may omit "version", which the server assigns
     * on load; the test gives them version 1. Every template must validate and load; every sample
     * ({"sender", "received_at", "sms", and optionally "template_id", "expected_fields" or "fields", "match"}; an
     * explicit "template_id": null means no match) must give that outcome against all seed templates together, in mode new.
     * Seed files in the section 13 fixture format are run as self-contained conformance cases instead.
     */
    @TestFactory
    fun `every seed template and sample`(): List<DynamicTest> {
        val roots = SEED_ROOTS.map { File(TemplateFixtures.repoRoot, it) }.filter { it.isDirectory }
        assumeTrue(roots.isNotEmpty(), "no seed template directory yet")
        val files = roots.flatMap { root ->
            root.walkTopDown().filter { it.isFile && it.name.endsWith(".json") }.map { root to it }.toList()
        }.sortedBy { it.second.path }
        assumeTrue(files.isNotEmpty(), "no JSON seed files under $SEED_ROOTS")
        // Files in the fixture format of template-format.md 13 ("fixture_format") are self-contained cases: they run
        // with their own templates and their own "expected" block, exactly like docs/specs/fixtures/templates.
        val (fixtureFiles, seedFiles) = files.partition { (_, f) -> isFixtureCase(f) }
        val fixtureTests = fixtureFiles.map { (root, file) ->
            DynamicTest.dynamicTest("${root.name}/${file.relativeTo(root).path}") {
                runCase(TemplateFixtures.Case(file, TemplateFixtures.read(file)))
            }
        }
        val parsed = seedFiles.map { (root, f) -> Triple(root, f, seedItems(f)) }
        val templateItems = parsed.flatMap { (_, _, items) -> items.filter { "pattern" in it } }
        val store by lazy { seedStore(templateItems) }
        return fixtureTests + parsed.mapNotNull { (root, file, items) ->
            val templates = items.filter { "pattern" in it }
            val samples = items.filter { "sms" in it }
            if (templates.isEmpty() && samples.isEmpty()) return@mapNotNull null
            val name = "${root.name}/${file.relativeTo(root).path}"
            DynamicTest.dynamicTest(name) {
                if (templates.isNotEmpty()) {
                    val r = TemplateStore(validator).loadJson(JsonArray(templates.map(::withSeedVersion)), SEED_NOW)
                    assertTrue(r.rejected.isEmpty(), "$name: ${r.rejected}")
                }
                for (s in samples) runSeedSample(name, s, store)
            }
        }
    }

    private fun isFixtureCase(file: File): Boolean {
        val root = dev.thecodepapaya.cardmaxxing.core.model.serialization.CoreJson.parseToJsonElement(file.readText())
        return root is JsonObject && "fixture_format" in root && "expected" in root
    }

    private fun seedItems(file: File): List<JsonObject> {
        val root = dev.thecodepapaya.cardmaxxing.core.model.serialization.CoreJson.parseToJsonElement(file.readText())
        return when (root) {
            is JsonArray -> root.mapNotNull { it as? JsonObject }
            is JsonObject -> {
                val nested = listOf("templates", "samples").flatMap { k -> (root[k] as? JsonArray)?.mapNotNull { it as? JsonObject }.orEmpty() }
                if ("pattern" in root || "sms" in root) listOf(root) + nested else nested
            }
            else -> emptyList()
        }
    }

    private fun withSeedVersion(t: JsonObject): JsonObject =
        if ("version" in t) t else JsonObject(t + ("version" to kotlinx.serialization.json.JsonPrimitive(1)))

    private fun seedStore(templates: List<JsonObject>): TemplateStore {
        // Invalid templates are reported by their own file's test; samples run against the valid rest.
        val store = TemplateStore(validator)
        store.loadJson(JsonArray(templates.map(::withSeedVersion)), SEED_NOW)
        return store
    }

    private fun runSeedSample(name: String, o: JsonObject, store: TemplateStore) {
        val receivedAt = TemplateFixtures.instant(o["received_at"]!!.jsonPrimitive.content)
        val sms = o["sms"]!!.jsonPrimitive.content
        val report = engine.evaluate(o["sender"]!!.jsonPrimitive.content, sms, receivedAt, TemplateMode.NEW, store.all)
        // "match": false, or an explicit "template_id": null, means the message must match no template.
        val shouldMatch = o["match"]?.jsonPrimitive?.boolean ?: (o["template_id"] !is JsonNull)
        if (!shouldMatch) {
            assertNull(report.match, "$name: unexpected match for '$sms': ${report.attempts}")
            return
        }
        val m = checkNotNull(report.match) { "$name: no match for '$sms': ${report.attempts}" }
        o["template_id"]?.let { assertEquals(it.jsonPrimitive.content, m.template.id, "$name: '$sms'") }
        ((o["expected_fields"] ?: o["fields"]) as? JsonObject)?.let {
            assertEquals(TemplateFixtures.normalise(it), TemplateFixtures.normalise(TemplateFixtures.toJson(m.values)), "$name: '$sms'")
        }
    }

    private companion object {
        val SEED_ROOTS = listOf("db/seeds/templates", "db/seeds/templates-more")
        val SEED_NOW: Instant = Instant.parse("2026-12-23T00:00:00Z")
    }
}
