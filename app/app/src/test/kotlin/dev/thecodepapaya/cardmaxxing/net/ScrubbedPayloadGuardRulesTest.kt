package dev.thecodepapaya.cardmaxxing.net

import dev.thecodepapaya.cardmaxxing.core.parsing.scrub.RuleScrubber
import dev.thecodepapaya.cardmaxxing.core.parsing.scrub.ScrubRules
import dev.thecodepapaya.cardmaxxing.core.parsing.template.Normalization
import java.io.File
import kotlin.random.Random
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.put
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The last check before text leaves the phone applies the same rule file as the server (docs/specs/scrub-check.md,
 * D68): the shared fixtures prove both reach the same verdict, rule and reason. All messages here are synthetic.
 */
class ScrubbedPayloadGuardRulesTest {

    private fun refused(text: String) = !ScrubbedPayloadGuard.isSendable("TSTBNK", text)

    // ------------------------------------------------------------------- the shared fixtures (docs/specs/fixtures/scrub)

    private val specs: File = generateSequence(File("").absoluteFile) { it.parentFile }
        .map { File(it, "docs/specs") }
        .first { File(it, "scrub-check/scrub-check.json").isFile }

    @Test
    fun theRulesComeFromTheSpecFile() {
        val packaged = ScrubbedPayloadGuard::class.java.classLoader!!.getResourceAsStream("scrub-check.json")!!.use { it.readBytes() }
        assertTrue("the packaged scrub-check.json is not docs/specs/scrub-check/scrub-check.json",
            packaged.contentEquals(File(specs, "scrub-check/scrub-check.json").readBytes()))
    }

    /** Every shared fixture; the Go check (api/internal/scrubcheck) runs the same files and must agree. */
    @Test
    fun conformanceFixtures() {
        val files = File(specs, "fixtures/scrub").listFiles { f -> f.name.endsWith(".json") }!!.sortedBy { it.name }
        assertTrue(files.size >= 3)
        val seen = HashSet<String>()
        var n = 0
        for (f in files) {
            for ((i, el) in Json.parseToJsonElement(f.readText()).jsonObject["cases"]!!.jsonArray.withIndex()) {
                val c = el.jsonObject
                val base = c["text"]!!.jsonPrimitive.content
                val text = c["repeat"]?.jsonPrimitive?.int?.let { base.repeat(it) } ?: base
                val v = ScrubbedPayloadGuard.check(text)
                val where = "${f.name}[$i] ${text.take(60)}"
                when (c["expect"]!!.jsonPrimitive.content) {
                    "accept" -> assertNull("$where: want accept, got $v", v)
                    else -> {
                        assertEquals(where, c["rule"]!!.jsonPrimitive.content, v?.ruleId)
                        assertEquals(where, c["reason"]!!.jsonPrimitive.content, v?.reason)
                    }
                }
                v?.let { seen += it.ruleId }
                n++
            }
        }
        assertEquals("every rule has a fixture it refuses", ScrubbedPayloadGuard.rules.ruleIds.toSet(), seen)
        assertTrue(n > 100)
    }

    @Test
    fun reasonNeverQuotesTheText() {
        for (t in listOf("Rs.500 debited", "card 4821 used", "pay x@ybl", "go https://e.example/abcd", "a\u00A0b")) {
            val reason = ScrubbedPayloadGuard.problem("TSTBNK", t)!!
            assertFalse(reason, reason.contains("500") || reason.contains("4821") || reason.contains("x@ybl") || reason.contains("e.example"))
        }
    }

    @Test
    fun badRuleFilesAreRefusedNotSkipped() {
        val rule = """{"id":"a","kind":"reject_match","pattern":"x","reason":"unscrubbed_text","message":"m"}"""
        for (bad in listOf(
            """{"format_version":2,"pattern_input":[],"rules":[$rule]}""",
            """{"format_version":1,"pattern_input":["lowercase"],"rules":[$rule]}""",
            """{"format_version":1,"pattern_input":[],"rules":[{"id":"a","kind":"fuzzy","reason":"r","message":"m"}]}""",
            """{"format_version":1,"pattern_input":[],"rules":[]}""",
        )) {
            assertTrue(bad, runCatching { ScrubRules.parse(bad) }.isFailure)
        }
    }

    // ---------------------------------------------------------------------------------------- with the real scrubber

    private val scrubber = RuleScrubber()

    @Test
    fun everyTemplateFixtureScrubsToSendableTextAndItsRawTextIsRefused() {
        val dir = generateSequence(File("").absoluteFile) { it.parentFile }
            .map { File(it, "docs/specs/fixtures/templates") }
            .first { it.isDirectory }
        val files = dir.listFiles { f -> f.name.endsWith(".json") }!!.sortedBy { it.name }
        assertTrue(files.size >= 30)
        var checked = 0
        for (f in files) {
            val root = Json.parseToJsonElement(f.readText()).jsonObject
            val sms = root["sms"]?.jsonPrimitive?.content ?: continue
            val canonical = Normalization.canonicalText(sms)
            if (canonical.isEmpty()) continue
            val scrubbed = scrubber.scrub(canonical).scrubbedText
            assertNull("${f.name}: $scrubbed", ScrubbedPayloadGuard.problem("TSTBNK", scrubbed))
            if (Regex("[0-9]{4}").containsMatchIn(canonical)) assertTrue(f.name, refused(canonical))
            checked++
        }
        assertTrue(checked >= 30)
    }

    @Test
    fun generatedMessagesScrubToSendableTextWhileTheOriginalsAreRefused() {
        val rnd = Random(20261223)
        repeat(3000) { i ->
            val sms = Generated.message(rnd, i)
            val scrubbed = scrubber.scrub(sms).scrubbedText
            assertNull("$sms -> $scrubbed", ScrubbedPayloadGuard.problem("TSTBNK", scrubbed))
            assertTrue(sms, refused(sms))
        }
    }

    /**
     * docs/specs/fixtures/scrub/generated.json: the first [CORPUS] generated messages and their scrubbed forms, with
     * this interpreter's verdicts. The Go tests assert the same verdicts from the same file, so the 3000-message
     * differential reaches both sides through the shared rules. Regenerate with UPDATE_SCRUB_FIXTURES=1
     * (`UPDATE_SCRUB_FIXTURES=1 ./gradlew --no-daemon :app:testDebugUnitTest --tests '*ScrubbedPayloadGuardRulesTest*'`).
     */
    @Test
    fun generatedCorpusFixtureIsCurrent() {
        val rnd = Random(20261223)
        val cases = ArrayList<String>()
        for (i in 0 until CORPUS) {
            val sms = Generated.message(rnd, i)
            val scrubbed = scrubber.scrub(sms).scrubbedText
            val v = ScrubbedPayloadGuard.check(sms)!!
            cases += caseJson(sms, v.ruleId, v.reason)
            cases += caseJson(scrubbed, null, null)
        }
        val content = "{\n  \"fixture_format\": 1,\n  \"name\": \"generated\",\n" +
            "  \"description\": \"Generated by app ScrubbedPayloadGuardRulesTest.generatedCorpusFixtureIsCurrent: synthetic bank-like " +
            "messages (refused) and their RuleScrubber output (accepted). Do not edit by hand.\",\n" +
            "  \"cases\": [\n    " + cases.joinToString(",\n    ") + "\n  ]\n}\n"
        val file = File(specs, "fixtures/scrub/generated.json")
        if (System.getenv("UPDATE_SCRUB_FIXTURES") == "1") file.writeText(content)
        assertTrue("${file.path} is stale: regenerate it (see this test's comment)", file.isFile && file.readText() == content)
    }

    private fun caseJson(text: String, rule: String?, reason: String?): String = buildJsonObject {
        put("text", text)
        put("expect", if (rule == null) "accept" else "reject")
        if (rule != null) {
            put("rule", rule)
            put("reason", reason)
        }
    }.toString()

    /** Synthetic bank-like messages; every value is invented. */
    private companion object {
        const val CORPUS = 300
    }

    private object Generated {
        private val merchants = listOf("ACME STORE", "BLUE KETTLE CAFE", "SAMPLE MART", "TEST TRAVELS")
        private val months = listOf("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec")

        private fun digits(r: Random, n: Int) = (1..n).joinToString("") { r.nextInt(10).toString() }
        private fun pad(n: Int) = n.toString().padStart(2, '0')

        private fun amount(r: Random): String {
            val rupees = r.nextLong(1, 9_99_999).toString()
            val grouped = if (rupees.length > 3 && r.nextBoolean()) {
                rupees.dropLast(3).reversed().chunked(2).joinToString(",").reversed() + "," + rupees.takeLast(3)
            } else {
                rupees
            }
            return if (r.nextBoolean()) "$grouped.${pad(r.nextInt(100))}" else grouped
        }

        fun message(r: Random, i: Int): String {
            val amt = amount(r)
            val card = digits(r, 4)
            val acct = digits(r, r.nextInt(4, 7))
            val ref = digits(r, 12)
            val date = "${pad(r.nextInt(1, 29))}-${months[r.nextInt(12)]}-${pad(r.nextInt(24, 28))}"
            val m = merchants[r.nextInt(merchants.size)]
            return when (i % 5) {
                0 -> "Rs.$amt spent on Sample Bank Card XX$card at $m on $date. Avl Lmt Rs.${amount(r)}"
                1 -> "INR $amt debited from A/c XX$acct on $date to VPA user${digits(r, 3)}@oksample. UPI Ref $ref"
                2 -> "₹$amt credited to your Sample Card XX$card on $date. Ref:$ref"
                3 -> "Rs $amt sent from A/c XX$acct on $date. Details at https://sample.example/t/${digits(r, 6)}"
                else -> "Payment of INR $amt received on card ending $card on $date. Outstanding Rs.${amount(r)}"
            }
        }
    }
}
