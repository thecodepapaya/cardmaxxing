package dev.thecodepapaya.cardmaxxing.it

import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.thecodepapaya.cardmaxxing.net.ScrubbedPayloadGuard
import dev.thecodepapaya.cardmaxxing.core.parsing.scrub.ScrubRules
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Every shared scrubbed-text fixture (docs/specs/fixtures/scrub, packaged as androidTest assets) through the guard on
 * the device, where java.util.regex is backed by ICU, not OpenJDK (template-format.md 6.2). Same verdict, rule and
 * reason as the JVM tests and the Go check (docs/specs/scrub-check.md).
 */
@RunWith(AndroidJUnit4::class)
class ScrubFixturesOnDeviceTest {

    @Test
    fun everySharedFixtureGetsTheSameVerdictOnIcu() {
        val names = It.instrumentation.context.assets.list("scrub")!!.filter { it.endsWith(".json") }.sorted()
        assertTrue("scrub fixtures packaged: $names", names.size >= 3)
        val seen = HashSet<String>()
        var n = 0
        for (name in names) {
            val root = Json.parseToJsonElement(It.fixture("scrub/$name").toString(Charsets.UTF_8)).jsonObject
            for ((i, el) in root["cases"]!!.jsonArray.withIndex()) {
                val c = el.jsonObject
                val base = c["text"]!!.jsonPrimitive.content
                val text = c["repeat"]?.jsonPrimitive?.int?.let { base.repeat(it) } ?: base
                val v = ScrubbedPayloadGuard.check(text)
                val where = "$name[$i] ${text.take(60)}"
                if (c["expect"]!!.jsonPrimitive.content == "accept") {
                    assertNull("$where: want accept, got $v", v)
                } else {
                    assertEquals(where, c["rule"]!!.jsonPrimitive.content, v?.ruleId)
                    assertEquals(where, c["reason"]!!.jsonPrimitive.content, v?.reason)
                }
                v?.let { seen += it.ruleId }
                n++
            }
        }
        assertEquals("every rule refuses some fixture", ScrubRules.shared.ruleIds.toSet(), seen)
        assertTrue(n > 100)
    }
}
