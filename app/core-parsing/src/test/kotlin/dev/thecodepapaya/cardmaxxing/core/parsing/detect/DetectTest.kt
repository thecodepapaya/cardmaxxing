package dev.thecodepapaya.cardmaxxing.core.parsing.detect

import dev.thecodepapaya.cardmaxxing.core.model.EventType
import dev.thecodepapaya.cardmaxxing.core.model.catalog.Sender
import dev.thecodepapaya.cardmaxxing.core.model.catalog.SenderKind
import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestFactory

class SenderKeysTest {
    @Test
    fun `spec examples`() {
        assertEquals("HDFCBK", SenderKeys.normalise("AD-HDFCBK-S"))
        assertEquals("ICICIT", SenderKeys.normalise("VM-ICICIT"))
        assertEquals("AXISBK", SenderKeys.normalise("jd-axisbk-t"))
        assertNull(SenderKeys.normalise("+919000000001"))
        assertEquals("NWBANK", SenderKeys.normalise(" \tAD-NWBANK-P "))
        assertEquals("NWBANK", SenderKeys.normalise("NWBANK"))
        assertEquals("HDFCBK", SenderKeys.normalise("AD-HDFCBK-X"))
        assertEquals("HDFCBK", SenderKeys.normalise("JM-HDFC-BK"))
        assertNull(SenderKeys.normalise("A"))
        assertNull(SenderKeys.normalise(""))
    }

    @TestFactory
    fun `matches expected normalized_sender of every template fixture`(): List<DynamicTest> =
        File(System.getProperty("fixtures.dir"), "templates").listFiles { f -> f.isFile && f.name.endsWith(".json") }!!
            .sortedBy { it.name }
            .map { file ->
                DynamicTest.dynamicTest(file.name) {
                    val f = Json.parseToJsonElement(file.readText()).jsonObject
                    val expected = f["expected"]!!.jsonObject["normalized_sender"]!!
                    val want = if (expected is JsonNull) null else expected.jsonPrimitive.content
                    assertEquals(want, SenderKeys.normalise(f["sender"]!!.jsonPrimitive.content))
                }
            }
}

class RegistrySenderFilterTest {
    private val hdfc = Sender("HDFCBK", "sample-issuer", SenderKind.TRANSACTIONAL)
    private val svc = Sender("SVCBNK", "sample-issuer", SenderKind.SERVICE)
    private val promo = Sender("OFFERS", "sample-issuer", SenderKind.PROMOTIONAL)
    private val filter = RegistrySenderFilter(listOf(hdfc, svc, promo))

    @Test
    fun `accepts transactional and service, rejects promotional and unknown`() {
        assertSame(hdfc, filter.accept("AD-HDFCBK-S"))
        assertSame(hdfc, filter.accept("VM-HDFCBK-P"))
        assertSame(svc, filter.accept("JD-SVCBNK"))
        assertNull(filter.accept("AD-OFFERS-P"))
        assertNull(filter.accept("AX-OTHERB-T"))
        assertNull(filter.accept("+919000000001"))
        assertEquals(SenderKind.PROMOTIONAL, filter.lookup("OFFERS")?.kind)
        assertEquals("OTHERB", filter.normalise("AX-OTHERB-T"))
    }
}

class KeywordEventDetectorTest {
    private val detector = KeywordEventDetector()

    // Synthetic messages.
    private val cases = mapOf(
        "Spent Rs.1,234.00 On Sample Bank Card 4821 At ACME STORE On 2026-12-21:14:32:05" to EventType.SPEND,
        "Rs.250.00 debited from Sample Credit Card XX7712 to VPA a@ybl on 21-12-26." to EventType.SPEND,
        "Sent Rs.410.00 from A/c XX2208 to b@oksample on 22-DEC 08:41 PM." to EventType.SPEND,
        "Rs.5,000 withdrawn from A/c XXXXXX4417 at ATM SAMPLE NAGAR on 19DEC26 13:02." to EventType.SPEND,
        "Dear Customer, refund of Rs 1,250.00 from SAMPLE TRAVELS has been credited to your Card ending 4821." to EventType.REFUND,
        "Rs.300.00 reversed to your A/c XX1180 for failed UPI txn." to EventType.REFUND,
        "Payment of Rs 25,000.00 received on your Sample Credit Card XX6610. Thank you." to EventType.PAYMENT_RECEIVED,
        "Rs.1,000.00 credited to A/c XX4417 from VPA c@oksbi on 14-12-26." to EventType.PAYMENT_RECEIVED,
        "Statement for Sample Credit Card ending 4821 generated on 12-12-2026. Total due: Rs.34,567.80" to EventType.STATEMENT_GENERATED,
        "Your Sample Card statement is ready. Total amount due INR 8,250 by 7 Jan 2027." to EventType.STATEMENT_GENERATED,
        "Reminder: Payment of Rs.34,567.80 on your Sample Credit Card XX3005 is due on 05-Jan. Ignore if paid." to EventType.DUE_REMINDER,
        "Available balance in your A/c XX1180 is Rs.9,870.55 as on 16-Dec-2026 18:00." to EventType.BALANCE_UPDATE,
        "Available limit on your Sample Credit Card XX4821 is Rs 65,432.10 and outstanding is Rs 34,567.90." to EventType.BALANCE_UPDATE,
        "An annual fee of Rs.1,000.00 plus GST has been charged to your Sample Credit Card ending 4821." to EventType.FEE_CHARGED,
        "Your purchase of Rs 59,999.00 at SAMPLE ELECTRONICS has been converted to 6 EMIs of Rs 10,333.17 each." to EventType.EMI_CONVERSION,
        "1,250 reward points have been credited to your Sample Card XX5521." to EventType.REWARD_POINTS_CREDITED,
        "Your complimentary airport lounge voucher LNG8K2Q7ZX for Sample Debit Card XX9031 is valid till 31-Mar-2027." to EventType.LOUNGE_VOUCHER_ISSUED,
        "Dear Customer, w.e.f. 01-Feb-2027 reward points on rent will be capped on your Sample Credit Card." to EventType.TERMS_CHANGE,
    )

    @Test
    fun `detects each event type`() {
        for ((sms, type) in cases) {
            val d = detector.detect("SAMPLE", sms)
            assertTrue(d.likelyEvent, sms)
            assertEquals(type, d.type, sms)
            assertEquals(1.0f, d.score)
        }
    }

    @Test
    fun `otp, promotions and chatter are not events`() {
        listOf(
            "123456 is the OTP for txn of Rs.2,500.00 on Sample Bank Card 4821 at SAMPLE SHOP. Do not share.",
            "Use one-time password 4411 to log in.",
            "Get a pre-approved loan of up to Rs.5,00,000 on your Card 4821! Apply now: https://example.com/x",
            "Shop now and get up to 10% cashback on Sample Card.",
            "Your new debit card has been dispatched.",
            "Spent on something without any amount.",
            "",
        ).forEach { sms ->
            val d = detector.detect("SAMPLE", sms)
            assertFalse(d.likelyEvent, sms)
            assertNull(d.type, sms)
            assertEquals(0.0f, d.score)
        }
    }

    @Test
    fun `transactional messages with security or promotional footers are still events`() {
        mapOf(
            "Rs.500.00 spent on Sample Bank Card XX4821 at ACME STORE on 21-12-26. Never share your OTP with anyone" to EventType.SPEND,
            "INR 1,200.00 debited from A/c XX345 on 21-12-26. Do not share OTP/PIN with anyone" to EventType.SPEND,
            "Rs 250 spent on card 4821. To dispute click here https://example.com/d" to EventType.SPEND,
            "Rs 99 spent on your card XX4821 at ACME STORE. Win exciting rewards!" to EventType.SPEND,
            "Rs.1,000.00 credited to A/c XX4417. Never share OTP, PIN or CVV. Apply now for a pre-approved loan" to EventType.PAYMENT_RECEIVED,
        ).forEach { (sms, type) ->
            val d = detector.detect("SAMPLE", sms)
            assertTrue(d.likelyEvent, sms)
            assertEquals(type, d.type, sms)
        }
    }

    @Test
    fun `otp delivery shapes are not events`() {
        listOf(
            "Your OTP is 482113 for login. Valid for 5 mins.",
            "OTP: 773120 for txn on card XX4821. Do not share.",
            "OTP for txn of Rs.2,500.00 on card XX4821 at SAMPLE SHOP is 551902. Do not share.",
            "Use 9182 as your verification code for Rs.10.00 debit on A/c XX345.",
            "Enter OTP 662211 to complete your purchase of Rs 4,999.00 on card 4821",
        ).forEach { sms -> assertFalse(detector.detect("SAMPLE", sms).likelyEvent, sms) }
    }

    @Test
    fun `sender rules`() {
        val sms = "Rs.250.00 debited from Sample Credit Card XX7712."
        assertFalse(detector.detect("", sms).likelyEvent)
        val restricted = KeywordEventDetector(knownSenderKeys = setOf("HDFCBK"))
        assertTrue(restricted.detect("HDFCBK", sms).likelyEvent)
        assertFalse(restricted.detect("OTHERB", sms).likelyEvent)
    }

    @TestFactory
    fun `template fixtures - positives are events, OTP and promotional are not`(): List<DynamicTest> =
        File(System.getProperty("fixtures.dir"), "templates").listFiles { f -> f.isFile && f.name.endsWith(".json") }!!
            .sortedBy { it.name }
            .map { file ->
                DynamicTest.dynamicTest(file.name) {
                    val f = Json.parseToJsonElement(file.readText()).jsonObject
                    val text = f["expected"]!!.jsonObject["canonical_text"]!!.jsonPrimitive.content
                    val d = detector.detect("SAMPLE", text)
                    when {
                        file.name.contains("otp") || file.name.contains("promotional") -> assertFalse(d.likelyEvent, text)
                        else -> assertTrue(d.likelyEvent, text)
                    }
                }
            }
}
