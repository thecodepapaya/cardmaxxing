package app.cccompare.android.net

import app.cccompare.core.parsing.scrub.RuleScrubber
import app.cccompare.core.parsing.template.Normalization
import java.io.File
import kotlin.random.Random
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The last check before text leaves the phone must be at least as strict as the server's (api/openapi.yaml,
 * POST /v1/templates/generate, 422 unscrubbed_text): the server also refuses a currency marker followed by a digit,
 * an e-mail or UPI id, and a link. Text the server would refuse has already left the phone by the time it refuses,
 * so the phone must refuse it first. All messages here are synthetic.
 */
class ScrubbedPayloadGuardRulesTest {

    private fun refused(text: String) = !ScrubbedPayloadGuard.isSendable("TSTBNK", text)

    @Test
    fun refusesWhatTheServerRefusesAsUnscrubbed() {
        val unscrubbed = listOf(
            // Currency marker followed by a digit: an amount the scrubber missed, even below four digits.
            "Rs.500 debited from A/c XX{ACCT}",
            "Rs 75 spent at {MERCHANT}",
            "INR 99.50 credited",
            "inr 5 debited",
            "₹ 120 paid to {NAME}",
            "₹7 cashback",
            "paid RS.250 today",
            // E-mail address or UPI id.
            "Rs.{AMT} sent to someone@ybl on {DATE:dd-MM-yy}",
            "write to help.desk@example on {DATE:dd-MM-yy}",
            // Links can carry a personal token.
            "Track at https://ex.example/t/abc",
            "Track at HTTP://ex.example/t",
            "visit www.example.test for {MERCHANT}",
        )
        for (t in unscrubbed) assertTrue("must refuse: $t", refused(t))
    }

    @Test
    fun acceptsTextThatOnlyResemblesThoseShapes() {
        val fine = listOf(
            "Rs.{AMT} spent on card XX{CARD4} at {MERCHANT}",
            "INR {AMT} debited. Avl Bal INR {BAL}",
            "₹{AMT} sent to {VPA}",
            "Hrs 5 left", // "rs" inside a word is not a currency marker
            "Mail {EMAIL} or visit {URL}",
            "call 180 for help",
            "Pay @ counter 12",
            "3 EMIs of Rs.{AMT} each",
        )
        for (t in fine) assertNull("must accept: $t", ScrubbedPayloadGuard.problem("TSTBNK", t))
    }

    @Test
    fun refusesEveryLineBreakAndSpaceCharacterTheCanonicalTextRemoves() {
        // template-format.md 5.2, the set W, other than U+0020. Java's isWhitespace misses U+0085, U+00A0, U+2007 and U+202F.
        val w = listOf(0x09, 0x0A, 0x0B, 0x0C, 0x0D, 0x85, 0xA0, 0x1680) + (0x2000..0x200A) + listOf(0x2028, 0x2029, 0x202F, 0x205F, 0x3000)
        for (cp in w) {
            val t = "Rs.{AMT}" + String(Character.toChars(cp)) + "spent"
            assertTrue("U+%04X must be refused".format(cp), refused(t))
        }
    }

    @Test
    fun reasonNeverQuotesTheText() {
        for (t in listOf("Rs.500 debited", "card 4821 used", "pay x@ybl", "go https://e.example/abcd", "a\u00A0b")) {
            val reason = ScrubbedPayloadGuard.problem("TSTBNK", t)!!
            assertFalse(reason, reason.contains("500") || reason.contains("4821") || reason.contains("x@ybl") || reason.contains("e.example"))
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

    @Test
    fun longestDigitRunCountsCodePointsAcrossScripts() {
        assertEquals(0, ScrubbedPayloadGuard.longestDigitRun(""))
        assertEquals(4, ScrubbedPayloadGuard.longestDigitRun("12३४"))
        assertEquals(3, ScrubbedPayloadGuard.longestDigitRun("12 345"))
        // Mathematical bold digits are outside the BMP (two chars each) and are still digits.
        val bold = (0..3).joinToString("") { String(Character.toChars(0x1D7CE + it)) }
        assertEquals(4, ScrubbedPayloadGuard.longestDigitRun(bold))
        assertTrue(refused("ref $bold"))
    }

    /** Synthetic bank-like messages; every value is invented. */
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
