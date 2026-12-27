package dev.thecodepapaya.cardmaxxing.core.parsing.detect

import dev.thecodepapaya.cardmaxxing.core.model.EventType
import dev.thecodepapaya.cardmaxxing.core.parsing.bundledWording
import dev.thecodepapaya.cardmaxxing.core.parsing.detect.NegativeRules.Verdict
import dev.thecodepapaya.cardmaxxing.core.ports.SenderVerdict
import kotlin.random.Random
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * The admission gate and the negative rules of phone-data-model.md 8.5. Every message is synthetic; banks and shops
 * are invented (Northwind, Tidewater, ACME STORE, Blue Kettle Cafe).
 */
class AdmissionAndNegativeRulesTest {
    private val gate = StructuralAdmissionGate(bundledWording)
    private val detector = KeywordEventDetector(bundledWording)

    private fun negative(sms: String) = bundledWording.negativeRules.check(Lexicon.fold(sms))

    private val admitted = listOf(
        "Rs.1,234.00 spent on Northwind Credit Card XX4321 at ACME STORE on 21-12-26.",
        "INR 250.00 debited from A/c XX556 on 21-12-26 to VPA shop@oksample. UPI Ref 123456789012.",
        "Your A/c no. XXXXXXXX5566 is credited with Rs 1,000.00 on 14-12-26.",
        "Paid ₹75 at Blue Kettle Cafe with card ending 4321.",
        "Rs 5000 withdrawn from A/c ...4401 at ATM on 19DEC26.",
        "Sent Rs.410.00 from Tidewater Bank AC *4401 to b@oksample.",
        "Payment of Rs 25,000.00 received on your card ending with 54321. Thank you.",
        "Refund of 1,250.00 INR has been reversed to your Card x4321.",
        "Txn of INR 99 on card ••4321 at ACME STORE.",
        "Dear Customer, transaction of Rs. 2,000 done on your acct XX556. Avl Bal Rs. 9,870.55",
        "Rs 300 deposited in account ending in 556 by cash.",
        "Rs 59 charged to your cc **4321 for ACME STORE.",
        "Purchase of Rs 799 on card XX4321 at Blue Kettle Cafe.",
        "Rs 1,499 refunded to card XX4321 by ACME STORE.",
    )

    @Test
    fun `a completed payment with a money figure, a verb and a masked tail is admitted`() {
        for (sms in admitted) assertTrue(gate.admits(sms), sms)
    }

    @Test
    fun `the gate needs all three parts`() {
        listOf(
            // No money figure.
            "Your Northwind Credit Card XX4321 was debited at ACME STORE.",
            "500 spent on card XX4321 at ACME STORE.",
            // No completed verb.
            "Rs 500 on your card XX4321 at ACME STORE.",
            "Total due on card XX4321 is Rs 34,567.80, pay by 05-Jan.",
            "Available balance in A/c XX556 is Rs 9,870.55.",
            "Refund of Rs 500 for card XX4321.",
            // No masked tail.
            "Rs 500 spent at ACME STORE.",
            "Rs 500 spent on your card at ACME STORE.",
            "Rs 500 spent on card 4321 at ACME STORE.",
            "Rs 500 spent on card XX43.",
            // A masked number but no card or account word.
            "Rs 500 paid for order XX4321 at ACME STORE.",
            "Your order ending 4321 is confirmed. Rs 500 paid.",
            "",
            " ",
        ).forEach { sms -> assertFalse(gate.admits(sms), sms) }
    }

    @Test
    fun `a payment told from the other party's side is admitted from nobody, however the sentence is built`() {
        listOf(
            "Purchase of units: Rs 1,000 received from Credit Card XX4321. Folio XX95594.",
            "Rs 2,000 received from your Credit Card XX4321 in trading a/c XX94011. Avl bal Rs 847.58.",
            "Payment of Rs 500 sent to your Tidewater Small Finance Bank Ltd Credit Card XX4321 successfully.",
            "Rs 500 paid towards your Tidewater Co-operative Bank Credit Card ending 4321. Txn id 600112345.",
            "Wallet a/c XX5566 credited with Rs 300 via Credit Card XX4321. Avl bal Rs 900.",
        ).forEach { sms ->
            assertFalse(gate.admits(sms), sms)
            assertFalse(gate.admitsFromLearned(sms), sms)
        }
        // The bank's own side of the same.
        listOf(
            "Rs 500 received from TEST USER in A/c XX8842 via NEFT.",
            "Rs 500 debited from A/c XX8842 towards TEST FUND. Avl bal Rs 900.",
            "Payment of Rs 500 received on Credit Card XX4321.",
        ).forEach { sms -> assertTrue(gate.admits(sms), sms) }
    }

    @Test
    fun `a greeting is never read as somebody's account`() {
        val greetings = listOf(
            "Dear Customer,", "Dear Customer", "Dear Cardmember,", "Dear Member,", "Hello Member,", "Dear Sir/Madam,", "Dear TEST USER,",
            "Dear Subscriber,", "Dear Consumer,", "Dear Valued Customer -", "DEAR CUSTOMER:", "Hi Customer!", "Dear UPI user", "Dear Merchant,",
            "Greetings from Tidewater Bank!", "Dear Policy holder,",
        )
        val alerts = listOf(
            "A/c XX1234 debited by Rs 500.00 on 24-Dec-26. Avl Bal Rs 10,000.00",
            "Acct XX123 is credited with Rs 500.00 on 12-Dec-26 from TEST USER. UPI:600112345678",
            "Account XX1234 has been credited with INR 5,000.00 on 24-Dec-26. Avl Bal INR 15,000.00",
            "Card ending 4321 was charged Rs 500 at ACME STORE.",
            "Credit Card XX4321 has been used for a transaction of Rs 500 at ACME STORE.",
            "Rs 500 debited from a/c XX1234",
        )
        for (g in greetings) for (a in alerts) assertTrue(gate.admits("$g $a"), "$g $a")
    }

    @Test
    fun `a dispute line after the payment changes nothing, whatever it asks for`() {
        val payment = "Rs 500 spent on Credit Card XX4321 at ACME STORE on 24-12-26"
        listOf(
            ". Not you? Call 9000000001.", ". If not done by you, call +91 9000000001.", ". To dispute click https://example.com/d",
            ". To dispute, call 18000000002/SMS BLOCK 4321 to 9000000001", ".Not you? SMS BLOCK 4321 to 919000000001", ". Report at www.example.com",
            ", if not you call 9000000001", ". Not done by you? To dispute click here example.com/d", ", if you are unable to recognise it call us",
        ).forEach { line -> assertTrue(gate.admits(payment + line), payment + line) }
        // A made-up alert reads the same: that one message opens nothing is what holds it back (AnySenderPipelineTest).
        assertTrue(gate.admits("Dear customer, your a/c XX1234 debited Rs 49,999. If not you call 9000000001 immediately."))
    }

    @Test
    fun `money that reached the account is the bank's own report, whatever the narration names`() {
        listOf(
            "Rs 500 received from TEST USER to your a/c XX1234",
            "You have received Rs 500 to your a/c XX1234 from TEST USER",
            "Rs 500 received for a/c XX1234 by NEFT",
            "Rs 50,000 credited to your a/c XX1234 by NEFT from EPFO PF claim",
            "Rs 50,000 credited to your a/c XX1234 towards policy maturity",
            "A/c XX1234 credited with Rs 500, wallet refund.",
            "Rs 500 received via UPI, A/c XX1234. Avl Bal Rs 900",
        ).forEach { sms -> assertTrue(gate.admits(sms), sms) }
        listOf(
            "Rs 500 received towards your account XX1234.",
            "Rs 500 received for your account XX1234 via UPI.",
            "Payment of Rs 500 received towards account XX1234 by NEFT.",
            "Credit card bill paid: Rs 5,000 for card ending 4321.",
            "Your EPF contribution of Rs 3,600 has been credited to your account XX5566",
            "Rs 500 received. Consumer no. XX1234 of your account.",
            "Rs 5,000 credited to your folio from a/c XX1234.",
            "Rs 500 credited to your rewards a/c XX1234.",
        ).forEach { sms -> assertFalse(gate.admits(sms), sms) }
    }

    @Test
    fun `one-time codes are never admitted`() {
        listOf(
            "123456 is the OTP for txn of Rs.2,500.00 on card XX4321 at ACME STORE. Do not share.",
            "OTP for txn of Rs.2,500.00 on card XX4321 at ACME STORE is 551902.",
            "Use 9182 as your verification code for Rs.10.00 debited on A/c XX556.",
            "Enter OTP 662211 to complete your purchase of Rs 4,999.00 on card XX4321",
            "Rs 500 paid on card XX4321? OTP: 773120",
        ).forEach { sms -> assertFalse(gate.admits(sms), sms) }
    }

    @Test
    fun `an offer fails the gate, and a line of one after a payment from the card does not hide the payment`() {
        listOf(
            "Rs 500 spent on card XX4321 at ACME STORE. Apply now for a pre-approved loan",
            "Rs 500 spent on card XX4321. To dispute click here https://example.com/d",
            "You have paid Rs 99 on card XX4321. Win exciting rewards!",
        ).forEach { sms -> assertTrue(gate.admits(sms), sms) }
        listOf(
            "Pre-approved offer: Rs 500 cashback on Rs 2,400 spent on card XX4321. Apply now.",
            "Rs 5,000 cashback credited to A/c XX556. Click here to claim.",
            "Rs 500 spent. Get a pre-approved loan on your card XX4321.",
            "Get a pre-approved loan of up to Rs.5,00,000 on your Card XX4321! Rs 0 charged as fee.",
        ).forEach { sms ->
            assertFalse(gate.admits(sms), sms)
        }
        assertTrue(detector.detect("NWBANK", "Rs 500 spent on card XX4321 at ACME STORE. Apply now for a pre-approved loan").likelyEvent)
    }

    private val failed = listOf(
        "Txn of Rs 500 on card XX4321 at ACME STORE declined.",
        "Your payment of Rs.1,200.00 from A/c XX556 has failed.",
        "Transaction of INR 250 on card XX4321 was unsuccessful.",
        "Txn of Rs 500 on card XX4321 was not successful.",
        "Rs 500 could not be debited from A/c XX556.",
        "Rs 500 couldn't be debited from A/c XX556.",
        "We were unable to process the payment of Rs 500 charged to card XX4321.",
        "Txn of Rs 500 was blocked on card XX4321.",
        "Txn of Rs 500 on card XX4321 is blocked for your safety.",
        "Your purchase of Rs 500 on card XX4321 at ACME STORE was cancelled.",
        "Your purchase of Rs 500 on card XX4321 at ACME STORE was canceled.",
        "Txn of Rs 500 on card XX4321 rejected by the bank.",
        "Txn of Rs 500 on card XX4321 not completed.",
        "Txn of Rs 500 on card XX4321 not processed.",
        "Rs 500 not debited from A/c XX556 due to insufficient balance.",
        "Txn of Rs 500 on card XX4321 declined. Avl limit Rs 10,000.00.",
    )

    @Test
    fun `a failed payment is not an event for any sender, and never admitted`() {
        for (sms in failed) {
            assertEquals(Verdict.FAILED, negative(sms), sms)
            assertFalse(gate.admits(sms), sms)
            val d = detector.detect("NWBANK", sms)
            assertFalse(d.likelyEvent, sms)
            assertNull(d.type, sms)
        }
    }

    private val notYet = listOf(
        "Rs 500 will be debited from A/c XX556 on 05-01-27 towards your mandate.",
        "Rs 500 will be auto-debited from your card XX4321 on 05-Jan.",
        "INR 1,499 will be automatically debited from A/c XX556 tomorrow.",
        "Refund of Rs 500 will be credited to card XX4321 in 5 days.",
        "Rs 500 to be charged to card XX4321 on renewal.",
        "Rs 500 to be deducted from A/c XX556.",
        "Rs 500 will be received in your A/c XX556 on 05-01-27.",
        "Rs 500 to be sent from A/c XX556 to ACME STORE.",
        "Your payment of Rs 500 from A/c XX556 will be processed shortly.",
        "A payment of Rs 500 from A/c XX556 is scheduled on 05-01-27.",
        "Rs 500 paid monthly from A/c XX556 scheduled for 05-01-27.",
        "Mandate of Rs 500 on A/c XX556 for ACME STORE created successfully.",
        "UPI mandate registered for Rs 500 on A/c XX556.",
        "Mandate set up on card XX4321 for Rs 500 per month.",
        "Your mandate for Rs 500 on card XX4321 is approved.",
        "We have received your request for a payment of Rs 500 from A/c XX556.",
        "Request raised to transfer Rs 500 from A/c XX556.",
        "Refund of Rs 500 initiated to card XX4321.",
    )

    @Test
    fun `a payment that has not happened is never admitted and never a spend, refund or payment received`() {
        for (sms in notYet) {
            assertEquals(Verdict.NOT_YET, negative(sms), sms)
            assertFalse(gate.admits(sms), sms)
            val d = detector.detect("NWBANK", sms)
            assertFalse(d.type in setOf(EventType.SPEND, EventType.REFUND, EventType.PAYMENT_RECEIVED, EventType.FEE_CHARGED), sms)
            assertFalse(d.likelyEvent, sms)
        }
    }

    @Test
    fun `money that left and is still to arrive has moved`() {
        for (sms in listOf(
            "Rs 500 debited from A/c XX556 by NEFT, to be received by the beneficiary in 2 hours.",
            "Rs 500 debited from A/c XX556 and will be received by TEST USER in 30 minutes.",
        )) assertEquals(Verdict.NONE, negative(sms), sms)
    }

    @Test
    fun `a not-yet message with a due date may still be a due reminder or a statement`() {
        val reminder = "Rs 5,000.00 will be auto-debited from A/c XX556 for your card XX4321 bill due on 05-Jan."
        assertEquals(Verdict.NOT_YET, negative(reminder))
        assertEquals(EventType.DUE_REMINDER, detector.detect("NWBANK", reminder).type)
        assertFalse(gate.admits(reminder))

        val statement = "Statement for card XX4321 generated. Total due Rs 5,000.00 will be debited from A/c XX556 on 05-Jan."
        assertEquals(EventType.STATEMENT_GENERATED, detector.detect("NWBANK", statement).type)
        assertFalse(gate.admits(statement))
    }

    @Test
    fun `footers and warnings change nothing`() {
        mapOf(
            "Rs 500 spent on card XX4321 at ACME STORE. Not you? Call us to block your card" to EventType.SPEND,
            "Rs 500 spent on card XX4321 at ACME STORE. Never share your OTP with anyone." to EventType.SPEND,
            "INR 1,200.00 debited from A/c XX556 on 21-12-26. Do not share OTP/PIN with anyone" to EventType.SPEND,
            "Rs 500 spent on card XX4321. If this txn failed or was declined at the shop, call us." to EventType.SPEND,
            "Rs 500 debited from A/c XX556. If not done by you, your card will be blocked on request." to EventType.SPEND,
            "Rs.1,000.00 credited to A/c XX556. Unable to recognise this? Visit a branch." to EventType.PAYMENT_RECEIVED,
            "Rs 500 spent on card XX4321. Your next bill will be generated on 12-Jan." to EventType.SPEND,
            "Rs 500 spent on card XX4321. Mandate created earlier stays active." to EventType.SPEND,
        ).forEach { (sms, type) ->
            assertEquals(Verdict.NONE, negative(sms), sms)
            assertTrue(gate.admits(sms), sms)
            assertEquals(type, detector.detect("NWBANK", sms).type, sms)
        }
    }

    @Test
    fun `notice of one debit to come is no event, a bill that will be collected is one`() {
        for (sms in listOf(
            "Dear Customer, your payment of INR 500 for ACME PLUS to be debited from your Northwind Credit Card 4321, as per Standing Instructions AB12, is due by 05/11/2026.",
            "Payment of INR 500 towards Merchant ACME PLUS to be debited from Northwind Credit Card XX4321 is due by 05/11/2026.",
        )) assertEquals(false, detector.detect("NWBANK", sms).likelyEvent, sms)
        val bill = "Total due of Rs 500 on Credit Card XX4321 will be auto-debited from A/c XX556, due date 05-11-26."
        assertEquals(EventType.DUE_REMINDER, detector.detect("NWBANK", bill).type)
        // An account may be what pays a card's bill: kept.
        for (sms in listOf(
            "Your Credit Card XX4321 payment of Rs.2,400 is due on 28-11-26 and will be auto-debited from your A/c.",
            "Payment due date for Credit Card XX4321 is 28-11-26. Rs.2,400 will be debited from A/c XX556.",
        )) assertEquals(EventType.DUE_REMINDER, detector.detect("NWBANK", sms).type, sms)
        val done = "Rs.500 debited from Credit Card XX4321 for ACME PLUS. Next Rs.500 will be debited from your card on 05/12/2026."
        assertEquals(EventType.SPEND, detector.detect("NWBANK", done).type)
        assertEquals(EventType.SPEND, detector.detect("NWBANK", "Txn Rs.500 On Northwind Card 4321 At shop@oksample by UPI 600112345678 On 05-11 Not You? Call 18000000002").type)
    }

    @Test
    fun `a refund for a failed payment that was credited stays an event`() {
        mapOf(
            "Refund for your failed payment of Rs 500 has been credited to card XX4321." to EventType.REFUND,
            "Rs.300.00 reversed to your A/c XX556 for failed UPI txn." to EventType.REFUND,
            "Rs 500 refunded to card XX4321 for your cancelled order at ACME STORE." to EventType.REFUND,
            "Your payment of Rs 500 was declined. Rs 500 credited back to A/c XX556." to EventType.REFUND,
        ).forEach { (sms, type) ->
            assertEquals(Verdict.NONE, negative(sms), sms)
            assertTrue(gate.admits(sms), sms)
            assertEquals(type, detector.detect("NWBANK", sms).type, sms)
        }
        // A credit that is only promised overrides nothing.
        val promised = "Your payment of Rs 500 from A/c XX556 failed. Rs 500 will be credited back in 3 days."
        assertEquals(Verdict.FAILED, negative(promised))
        assertFalse(gate.admits(promised))
        assertFalse(detector.detect("NWBANK", promised).likelyEvent)
    }

    @Test
    fun `when another money sentence states a completed payment the message is kept`() {
        val sms = "Txn of Rs 20 on card XX4321 declined. Rs 500 spent on card XX4321 at ACME STORE."
        assertEquals(Verdict.NONE, negative(sms))
        assertEquals(EventType.SPEND, detector.detect("NWBANK", sms).type)
    }

    @Test
    fun `a marker in a sentence with no money figure does not count`() {
        assertEquals(Verdict.NONE, negative("Your card XX4321 is blocked. Call us."))
        assertEquals(Verdict.NONE, negative("Login failed."))
        assertEquals(Verdict.NONE, negative(""))
        // "Rs." and "A/c." do not end the sentence, so the marker and the figure are together.
        assertEquals(Verdict.FAILED, negative("Payment from A/c. XX556 of Rs. 500 declined."))
        assertEquals(Verdict.FAILED, negative("Txn of Rs.1,234.50 declined."))
        // A stop does: the marker is in the next sentence, with no figure of its own.
        assertEquals(Verdict.NONE, negative("Rs 500 spent on card XX4321. Declined offers are listed in the app."))
    }

    @Test
    fun `initiated with a completed verb is not held back`() {
        val sms = "Payment of Rs 500 initiated by you has been debited from A/c XX556."
        assertEquals(Verdict.NONE, negative(sms))
        assertTrue(gate.admits(sms))
    }

    // ------------------------------------------------------------------------------------------------ properties

    private val shops = listOf("ACME STORE", "Blue Kettle Cafe", "Northwind Mart", "Lakeshore Fuels")
    private val amounts = listOf("Rs.1,234.00", "Rs 500", "INR 250.00", "₹75", "Rs. 99.5", "INR1,00,000")
    private val verbs = listOf("spent", "debited", "paid", "withdrawn", "credited", "received", "refunded")
    private val tails = listOf("card XX4321", "A/c XX556", "card ending 4321", "A/c no. XXXXXXXX5566", "cc *4321", "acct ...4401")
    private val footers = listOf("", " Not you? Call us to block your card.", " Never share your OTP.", " Avl bal Rs 9,870.55.")

    private fun payment(r: Random, tail: String? = tails.random(r)): String {
        val parts = listOfNotNull(amounts.random(r), verbs.random(r), tail?.let { "on $it" }, "at ${shops.random(r)}").toMutableList()
        if (r.nextBoolean()) parts.add(0, "Dear Customer,")
        return parts.joinToString(" ") + "." + footers.random(r)
    }

    @Test
    fun `generated completed payments are admitted and are events`() {
        val r = Random(20261225)
        repeat(2000) {
            val sms = payment(r)
            assertTrue(gate.admits(sms), sms)
            assertTrue(detector.detect("ZZTEST", sms).likelyEvent, sms)
        }
    }

    @Test
    fun `a body with no masked tail is never admitted`() {
        val r = Random(20261226)
        // Generated payments without the tail, or with a bare number in its place.
        val untailed = listOf(null, "card 4321", "card", "A/c 556", "card no. 4321", "account 000015566")
        repeat(3000) {
            val sms = payment(r, untailed.random(r))
            assertTrue(bundledWording.lexicon.maskedTails(Lexicon.fold(sms)).isEmpty(), sms)
            assertFalse(gate.admits(sms), sms)
        }
        // Arbitrary text: admitted only with a tail, a rupee figure and a verb.
        val words = listOf("rs", "500", "spent", "card", "xx", "4321", "a/c", "*", ".", "inr", "paid", "ending", "x4321", "otp", "failed", " ")
        repeat(20000) {
            val sms = (0 until r.nextInt(0, 12)).joinToString(if (r.nextBoolean()) " " else "") { words.random(r) }
            val t = Lexicon.fold(sms)
            if (gate.admits(sms)) {
                assertTrue(bundledWording.lexicon.maskedTails(t).isNotEmpty() && bundledWording.lexicon.money(t).isNotEmpty() && bundledWording.lexicon.hasCompletedVerb(t), sms)
                assertEquals(Verdict.NONE, bundledWording.negativeRules.check(t), sms)
            }
        }
    }

    @Test
    fun `a generated failed or not-yet payment is never admitted and never an event`() {
        val r = Random(20261227)
        val failedTails = listOf("declined", "failed", "was unsuccessful", "could not be processed", "was rejected", "not completed")
        repeat(2000) {
            val sms = "Txn of ${amounts.random(r)} on ${tails.random(r)} at ${shops.random(r)} ${failedTails.random(r)}." + footers.random(r)
            assertFalse(gate.admits(sms), sms)
            assertFalse(detector.detect("ZZTEST", sms).likelyEvent, sms)
        }
        val future = listOf("will be debited from", "will be auto-debited from", "to be charged to", "is scheduled on")
        repeat(2000) {
            val sms = "${amounts.random(r)} ${future.random(r)} ${tails.random(r)} for ${shops.random(r)}." + footers.take(3).random(r)
            assertFalse(gate.admits(sms), sms)
            assertFalse(detector.detect("ZZTEST", sms).likelyEvent, sms)
        }
    }

    @Test
    fun `changing only the header variant of one key never changes what happens to the message`() {
        val r = Random(20261228)
        val filter = DirectorySenderFilter(listed = mapOf("NWBANK" to "northwind-bank"), learnedKeys = setOf("LKSHOR"))
        val letters = "ABCDEFHIJKLMNOQRSTUVWXYZ" // every suffix letter but P and G
        fun variant(key: String): String {
            val prefix = if (r.nextBoolean()) "" else "${letters.random(r)}${letters.random(r)}-"
            val suffix = if (r.nextBoolean()) "" else "-${letters.random(r)}"
            val h = prefix + key + suffix
            return if (r.nextBoolean()) h.lowercase() else h
        }

        /** Known, admitted, or dropped: what step 1 of the parse order decides, with the detector's answer. */
        fun outcome(header: String, sms: String): String = when (val v = filter.classify(header)) {
            is SenderVerdict.Rejected -> "rejected:${v.reason}"
            is SenderVerdict.Known -> "known:${v.key}:${v.issuerKey}:${detector.detect(v.key, sms)}"
            is SenderVerdict.Unknown -> if (gate.admits(sms)) "admitted:${v.key}:${detector.detect(v.key, sms)}" else "dropped"
        }
        val bodies = admitted + failed + notYet + listOf("Hello, are we still on for lunch? I paid Rs 500.", "123456 is your OTP.")
        for (key in listOf("NWBANK", "LKSHOR", "ZZTEST")) {
            for (sms in bodies) {
                val expected = outcome(key, sms)
                repeat(20) { variant(key).let { assertEquals(expected, outcome(it, sms), "$it: $sms") } }
            }
        }
        // An unknown sender's failed, not-yet and chatty messages are dropped; its completed payments are admitted.
        for (sms in failed + notYet) assertEquals("dropped", outcome("VM-ZZTEST-S", sms), sms)
        for (sms in admitted) assertTrue(outcome("VM-ZZTEST-S", sms).startsWith("admitted:ZZTEST:"), sms)
        assertEquals("dropped", outcome("ZZTEST", "Hello, are we still on for lunch? I paid Rs 500."))
        // A personal number never reaches the gate, whatever its message says.
        for (sms in admitted) assertEquals("rejected:UNREGISTERED_SENDER", outcome("+919000000001", sms), sms)
        for (sms in admitted) assertEquals("rejected:UNREGISTERED_SENDER", outcome("56161", sms), sms)
        for (sms in admitted) assertEquals("rejected:PROMOTIONAL_SENDER", outcome("AD-ZZTEST-P", sms), sms)
        for (sms in admitted) assertEquals("rejected:UNREGISTERED_SENDER", outcome("AD-ZZTEST-G", sms), sms)
    }
}
