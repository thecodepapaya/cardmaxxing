package dev.thecodepapaya.cardmaxxing.core.parsing.scrub

import dev.thecodepapaya.cardmaxxing.core.parsing.template.DateTimeFormats
import dev.thecodepapaya.cardmaxxing.core.ports.Placeholder
import dev.thecodepapaya.cardmaxxing.core.ports.ScrubResult
import java.io.File
import java.time.OffsetDateTime
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestFactory

class RuleScrubberTest {
    private val scrubber = RuleScrubber()

    // All SMS below are synthetic: invented card digits, names, merchants, ids.

    @Test
    fun `generated fixture 35 scrubs to its scrubbed_sample`() {
        val f = fixture("35-generated-template-and-rehydration.json")
        assertEquals(sampleOf(f), scrubber.scrub(canonicalOf(f)).scrubbedText)
    }

    @Test
    fun `generated fixture 36 scrubs to its scrubbed_sample`() {
        val f = fixture("36-generated-upi-yearless-12h.json")
        assertEquals(sampleOf(f), scrubber.scrub(canonicalOf(f)).scrubbedText)
    }

    @TestFactory
    fun `every template fixture SMS scrubs safely`(): List<DynamicTest> = fixtureFiles().map { file ->
        DynamicTest.dynamicTest(file.name) {
            val f = Json.parseToJsonElement(file.readText()).jsonObject
            val canonical = canonicalOf(f)
            val result = scrubber.scrub(canonical)
            assertScrubbedSafely(canonical, result)
            val receivedAt = OffsetDateTime.parse(f["received_at"]!!.jsonPrimitive.content).toInstant()
            for (span in result.spans) {
                val raw = canonical.substring(span.start, span.end)
                when (span.placeholder) {
                    Placeholder.DATE -> {
                        val fmt = span.text.removePrefix("{DATE:").removeSuffix("}")
                        assertNull(DateTimeFormats.dateFormatError(fmt), "bad date format $fmt")
                        if (!file.name.contains("impossible-date")) {
                            assertNotNull(DateTimeFormats.parseDate(raw, fmt, receivedAt), "'$raw' does not parse as $fmt")
                        }
                    }
                    Placeholder.TIME -> {
                        val fmt = span.text.removePrefix("{TIME:").removeSuffix("}")
                        assertNull(DateTimeFormats.timeFormatError(fmt), "bad time format $fmt")
                        assertNotNull(DateTimeFormats.parseTime(raw, fmt), "'$raw' does not parse as $fmt")
                    }
                    else -> assertEquals("{${span.placeholder.token}}", span.text)
                }
            }
        }
    }

    @Test
    fun `card spend keeps wording and hides every value`() {
        val sms = "Spent Rs.1,23,456.78 On SAMPLE Bank Card 4821 At ACME ELECTRONICS On 2026-12-21:14:32:05 " +
            "Not You? Call 18000000000/SMS BLOCK CC 4821 to 9000000000"
        assertEquals(
            "Spent Rs.{AMT} On SAMPLE Bank Card {CARD4} At {MERCHANT} On {DATE:yyyy-MM-dd}:{TIME:HH:mm:ss} " +
                "Not You? Call {PHONE}/SMS BLOCK CC {CARD4} to {PHONE}",
            scrubber.scrub(sms).scrubbedText,
        )
    }

    @Test
    fun `balance after a spend is BAL and the spend is AMT`() {
        val sms = "Rs.640.00 spent on Sample Bank Debit Card XX9031 at BLUE KETTLE CAFE on 2026-12-20:09:15:44. Avl bal: Rs.52,310.25"
        assertEquals(
            "Rs.{AMT} spent on Sample Bank Debit Card XX{CARD4} at {MERCHANT} on {DATE:yyyy-MM-dd}:{TIME:HH:mm:ss}. Avl bal: Rs.{BAL}",
            scrubber.scrub(sms).scrubbedText,
        )
    }

    @Test
    fun `limit and outstanding are both BAL, dues are AMT`() {
        assertEquals(
            "Available limit on your Sample Credit Card XX{CARD4} is Rs {BAL} and outstanding is Rs {BAL} as of {DATE:dd/MM/yy}.",
            scrubber.scrub("Available limit on your Sample Credit Card XX4821 is Rs 65,432.10 and outstanding is Rs 34,567.90 as of 12/12/26.").scrubbedText,
        )
        assertEquals(
            "Statement for Sample Credit Card ending {CARD4} generated on {DATE:dd-MM-yyyy}. Total due: Rs.{AMT}, Min due: Rs.{AMT}, payable by {DATE:dd-MM-yyyy}.",
            scrubber.scrub("Statement for Sample Credit Card ending 4821 generated on 12-12-2026. Total due: Rs.34,567.80, Min due: Rs.1,730.00, payable by 01-01-2027.").scrubbedText,
        )
    }

    @Test
    fun `account digits, payee name and repeated account digits`() {
        val sms = "Sample Bank Acct XX345 debited for Rs 1,500.00 on 21-Dec-26; Test Payee credited. UPI:600298760002. " +
            "Call 18000000000 for dispute. SMS BLOCK 345 to 9000000000."
        assertEquals(
            "Sample Bank Acct XX{ACCT} debited for Rs {AMT} on {DATE:dd-MMM-yy}; {NAME} credited. UPI:{REF}. " +
                "Call {PHONE} for dispute. SMS BLOCK {ACCT} to {PHONE}.",
            scrubber.scrub(sms).scrubbedText,
        )
    }

    @Test
    fun `atm withdrawal with long mask and compact date`() {
        assertEquals(
            "Rs.{AMT} withdrawn from A/c XXXXXX{ACCT} at {MERCHANT} on {DATE:ddMONyy} {TIME:HH:mm}. Avl Bal Rs.{BAL} -Sample Bank",
            scrubber.scrub("Rs.5,000 withdrawn from A/c XXXXXX4417 at ATM SAMPLE NAGAR on 19DEC26 13:02. Avl Bal Rs.18,442.10 -Sample Bank").scrubbedText,
        )
    }

    @Test
    fun `salutation names, e-mail, url and vpa`() {
        val r = scrubber.scrub("Dear Test User, Rs.99 paid to Sample Person via test.user-9@oksample. Mail x.y@example.org or see https://example.com/a1?t=zz9.")
        assertEquals("Dear {NAME}, Rs.{AMT} paid to {NAME} via {VPA}. Mail {EMAIL} or see {URL}.", r.scrubbedText)
        assertEquals("Dear Customer, your card is blocked.", scrubber.scrub("Dear Customer, your card is blocked.").scrubbedText)
    }

    @Test
    fun `payee of a slash-delimited UPI info string is hidden and the channel code kept`() {
        val sms = "Acct XX345 debited for Rs 300.00 on 21-Dec-26. Amt Rs 300 Info: UPI/P2P/612345678901/Sunita Devi"
        val r = scrubber.scrub(sms)
        assertEquals("Acct XX{ACCT} debited for Rs {AMT} on {DATE:dd-MMM-yy}. Amt Rs {AMT} Info: UPI/P2P/{REF}/{NAME}", r.scrubbedText)
        assertScrubbedSafely(sms, r)
        assertEquals(
            "Rs {AMT} debited. Info: UPI/P2M/{REF}/{MERCHANT}/Payment. Avl Bal Rs {BAL}",
            scrubber.scrub("Rs 120.00 debited. Info: UPI/P2M/612345678902/sample cafe/Payment. Avl Bal Rs 5,000.00").scrubbedText,
        )
        assertEquals(
            "Rs {AMT} credited via UPI/{REF}/{NAME} on {DATE:dd-MM-yy}",
            scrubber.scrub("Rs 75 credited via UPI/612345678903/ravi sharma on 21-12-26").scrubbedText,
        )
    }

    @Test
    fun `greeting names and lower-case payees in transfers are hidden`() {
        assertEquals(
            "Hi {NAME}, Rs. {AMT} credited to your A/c XX{ACCT}.",
            scrubber.scrub("Hi Neha Joshi, Rs. 5 credited to your A/c XX345.").scrubbedText,
        )
        assertEquals("Hello {NAME}: your card is ready.", scrubber.scrub("Hello rahul verma: your card is ready.").scrubbedText)
        assertEquals("Hello Customer, hi there, ok", scrubber.scrub("Hello Customer, hi there, ok").scrubbedText)
        assertEquals(
            "Rs {AMT} sent to {NAME} on {DATE:dd-MM-yy} from A/c XX{ACCT}",
            scrubber.scrub("Rs 410 sent to amit kumar on 21-12-26 from A/c XX345").scrubbedText,
        )
        assertEquals(
            "Rs {AMT} received from {NAME} in your A/c XX{ACCT}. Call us to block.",
            scrubber.scrub("Rs 410 received from priya nair in your A/c XX345. Call us to block.").scrubbedText,
        )
    }

    @Test
    fun `upper case merchant after on, refund merchant after from`() {
        assertEquals(
            "USD {AMT} spent on Sample Bank Card XX{CARD4} on {DATE:dd-MMM-yy} on {MERCHANT}. Avl Limit: INR {BAL}.",
            scrubber.scrub("USD 12.99 spent on Sample Bank Card XX3005 on 20-Dec-26 on SAMPLE STREAMING. Avl Limit: INR 1,50,000.00.").scrubbedText,
        )
        assertEquals(
            "refund of Rs {AMT} from {MERCHANT} has been credited to your Sample Credit Card ending {CARD4} on {DATE:dd/MM/yyyy}.",
            scrubber.scrub("refund of Rs 1,250.00 from SAMPLE TRAVELS has been credited to your Sample Credit Card ending 4821 on 17/12/2026.").scrubbedText,
        )
    }

    @Test
    fun `points, tenure and voucher codes`() {
        assertEquals(
            "{NUM} reward points have been credited to your Sample Card XX{CARD4}. Total points balance: {NUM}.",
            scrubber.scrub("1,250 reward points have been credited to your Sample Card XX5521. Total points balance: 18,400.").scrubbedText,
        )
        assertEquals(
            "converted to {NUM} EMIs of Rs {AMT} each. Your lounge voucher {REF} is valid till {DATE:dd-MMM-yyyy}.",
            scrubber.scrub("converted to 6 EMIs of Rs 10,333.17 each. Your lounge voucher LNG8K2Q7ZX is valid till 31-Mar-2027.").scrubbedText,
        )
    }

    @Test
    fun `month name, yearless and twelve hour formats follow the text`() {
        assertEquals("due by {DATE:d MMM yyyy}", scrubber.scrub("due by 7 Jan 2027").scrubbedText)
        assertEquals("on {DATE:MMMM dd, yyyy} at {TIME:h:mm a}", scrubber.scrub("on December 05, 2026 at 9:05 am").scrubbedText)
        assertEquals("on {DATE:dd-mon} {TIME:hh:mma}", scrubber.scrub("on 22-dec 08:41PM").scrubbedText)
    }

    @Test
    fun `spans point at the original text in order`() {
        val sms = "Rs.250.00 debited from Sample Credit Card XX7712 to VPA sample.shop@okicici on 21-12-26. UPI Ref No 600112340001."
        val r = scrubber.scrub(sms)
        assertEquals(
            listOf(Placeholder.AMT, Placeholder.CARD4, Placeholder.VPA, Placeholder.DATE, Placeholder.REF),
            r.spans.map { it.placeholder },
        )
        assertEquals("7712", sms.substring(r.spans[1].start, r.spans[1].end))
        assertEquals("sample.shop@okicici", sms.substring(r.spans[2].start, r.spans[2].end))
    }

    @Test
    fun `empty and digit-free text pass through`() {
        assertEquals(ScrubResult("", emptyList()), scrubber.scrub(""))
        assertEquals("Your statement is ready.", scrubber.scrub("Your statement is ready.").scrubbedText)
    }

    @Test
    fun `non ASCII digits are hidden too`() {
        val r = scrubber.scrub("Rs.\u0967\u0968\u0969\u096A debited")
        assertEquals("Rs.{NUM} debited", r.scrubbedText)
    }

    private fun fixtureFiles(): List<File> =
        File(System.getProperty("fixtures.dir"), "templates").listFiles { f -> f.isFile && f.name.endsWith(".json") }!!
            .sortedBy { it.name }

    private fun fixture(name: String): JsonObject =
        Json.parseToJsonElement(File(File(System.getProperty("fixtures.dir"), "templates"), name).readText()).jsonObject

    private fun canonicalOf(f: JsonObject): String = f["expected"]!!.jsonObject["canonical_text"]!!.jsonPrimitive.content

    private fun sampleOf(f: JsonObject): String =
        f["templates"]!!.jsonArray.first().jsonObject["scrubbed_sample"]!!.jsonPrimitive.content

    companion object {
        private val FOUR_DIGITS = Regex("[0-9]{4}")
        private val PLACEHOLDER = Regex("""\{(?:AMT|BAL|CARD4|ACCT|REF|DATE|TIME|NAME|VPA|MERCHANT|NUM|PHONE|EMAIL|URL)(?::[^}]*)?\}""")
        /** The fixed UPI channel codes stay literal: `UPI/P2P/`. */
        private val UPI_CHANNEL = Regex("""(?i)(?<![A-Za-z])(?:upi|imps|neft)/p2[pma]/""")
        private val AMOUNT = Regex("""(?i)(?:rs\.?|inr|₹|usd) ?[0-9]|[0-9]+(?:,[0-9]{2,3})*\.[0-9]{1,2}""")

        /** The safety properties every scrub result must have. */
        fun assertScrubbedSafely(original: String, result: ScrubResult) {
            val out = result.scrubbedText
            assertFalse(FOUR_DIGITS.containsMatchIn(out), "4-digit run left in: $out")
            assertFalse(AMOUNT.containsMatchIn(out), "amount left in: $out")
            assertFalse(UPI_CHANNEL.replace(PLACEHOLDER.replace(out, ""), "").any { Character.isDigit(it) }, "digit left in: $out")
            // Spans are ordered, disjoint, inside the original, and rebuild the scrubbed text exactly.
            var pos = 0
            val rebuilt = StringBuilder()
            for (s in result.spans) {
                assertTrue(s.start >= pos && s.end > s.start && s.end <= original.length, "bad span $s")
                rebuilt.append(original, pos, s.start).append(s.text)
                pos = s.end
            }
            rebuilt.append(original, pos, original.length)
            assertEquals(out, rebuilt.toString())
        }
    }
}
