package dev.thecodepapaya.cardmaxxing.core.parsing.scrub

import dev.thecodepapaya.cardmaxxing.core.parsing.bundledScrubRules
import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Under the rules the app ships (data/pack/scrub_rules.json), every shared fixture in docs/specs/fixtures/scrub gets the verdict, rule and reason the Go check (api/internal/scrubcheck) also asserts.
 */
class ScrubRulesConformanceTest {
    private val fixtures = File(System.getProperty("fixtures.dir"))

    @Test
    fun `every shared fixture`() {
        val files = File(fixtures, "scrub").listFiles { f -> f.name.endsWith(".json") }!!.sortedBy { it.name }
        assertTrue(files.size >= 3)
        val seen = HashSet<String>()
        var n = 0
        for (f in files) {
            for ((i, el) in Json.parseToJsonElement(f.readText()).jsonObject["cases"]!!.jsonArray.withIndex()) {
                val c = el.jsonObject
                val base = c["text"]!!.jsonPrimitive.content
                val text = c["repeat"]?.jsonPrimitive?.int?.let { base.repeat(it) } ?: base
                val v = bundledScrubRules.check(text)
                val where = "${f.name}[$i] ${text.take(60)}"
                if (c["expect"]!!.jsonPrimitive.content == "accept") {
                    assertNull(v, where)
                } else {
                    assertEquals(c["rule"]!!.jsonPrimitive.content, v?.ruleId, where)
                    assertEquals(c["reason"]!!.jsonPrimitive.content, v?.reason, where)
                }
                v?.let { seen += it.ruleId }
                n++
            }
        }
        assertEquals(bundledScrubRules.ruleIds.toSet(), seen, "every rule has a fixture it refuses")
        assertTrue(n > 100)
    }
}
