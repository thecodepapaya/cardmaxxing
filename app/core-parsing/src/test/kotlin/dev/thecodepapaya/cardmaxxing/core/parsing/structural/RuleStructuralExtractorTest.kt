package dev.thecodepapaya.cardmaxxing.core.parsing.structural

import dev.thecodepapaya.cardmaxxing.core.model.EventType
import dev.thecodepapaya.cardmaxxing.core.model.FundingSource
import dev.thecodepapaya.cardmaxxing.core.model.Rail
import dev.thecodepapaya.cardmaxxing.core.parsing.bundledWording
import dev.thecodepapaya.cardmaxxing.core.parsing.detect.KeywordEventDetector
import dev.thecodepapaya.cardmaxxing.core.parsing.template.FieldConversion
import dev.thecodepapaya.cardmaxxing.core.parsing.template.FieldTypes
import dev.thecodepapaya.cardmaxxing.core.parsing.template.LiteralExtractionGuard
import dev.thecodepapaya.cardmaxxing.core.ports.GuardVerdict
import dev.thecodepapaya.cardmaxxing.core.ports.LlmExtraction
import java.time.Instant
import java.time.OffsetDateTime
import kotlin.random.Random
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * phone-data-model.md 8.6, row by row, on invented messages (Northwind, Tidewater, ACME STORE, Blue Kettle Cafe;
 * the sample digits of template-format.md 9.3). No real SMS.
 */
class RuleStructuralExtractorTest {

    private val extractor = RuleStructuralExtractor(bundledWording)
    private val guard = LiteralExtractionGuard(bundledWording.lexicon)
    private val at: Instant = OffsetDateTime.parse("2026-11-05T09:06:00+05:30").toInstant()

    private fun read(text: String, hint: EventType? = null): LlmExtraction? = extractor.extract(text, at, hint)

    private fun LlmExtraction.value(name: String): String? = fields.firstOrNull { it.name == name }?.value
    private fun LlmExtraction.raw(name: String): String? = fields.firstOrNull { it.name == name }?.raw
    private fun LlmExtraction.names(): Set<String> = fields.map { it.name }.toSet()

    private fun answered(text: String): LlmExtraction {
        val x = read(text)
        assertNotNull(x, text)
        return x!!
    }

    // ------------------------------------------------------------------------------------- the six types

    @Test
    fun `spend on a credit card`() {
        val x = answered("Rs.1,234.56 spent on credit card XX4321 at ACME STORE on 05-11-26 09:05:07. Avl limit Rs.98,765.43.")
        assertEquals(EventType.SPEND, x.eventType)
        assertEquals(Rail.CARD, x.rail)
        assertEquals(FundingSource.CREDIT_CARD, x.fundingSource)
        assertEquals("123456", x.value("amount"))
        assertEquals("4321", x.value("card_last4"))
        assertEquals("ACME STORE", x.value("merchant"))
        assertEquals("2026-11-05", x.value("txn_date"))
        assertEquals("09:05:07", x.value("txn_time"))
        assertEquals("9876543", x.value("available_limit"))
        assertEquals(setOf("amount", "card_last4", "merchant", "txn_date", "txn_time", "available_limit"), x.names())
    }

    @Test
    fun `of two endings the one called yours is read, with the verb that is about it`() {
        val payer = answered("Your a/c XX5566 is debited for Rs.500 on 05-11-26 and credited to a/c XX778. UPI Ref 600112345678")
        assertEquals(EventType.SPEND to "5566", payer.eventType to payer.value("account_suffix"))
        val from = answered("Rs.500 debited from your a/c XX5566 and credited to a/c XX778.")
        assertEquals(EventType.SPEND to "5566", from.eventType to from.value("account_suffix"))
        val payee = answered("Rs.500 debited from a/c XX5566 and credited to your a/c XX778.")
        assertEquals(EventType.PAYMENT_RECEIVED to "778", payee.eventType to payee.value("account_suffix"))
        for (text in listOf(
            "Rs.500 debited from a/c XX5566 and credited to a/c XX778.",
            "Your a/c XX5566 is debited for Rs.500 and your a/c XX778 is credited.",
            "Rs.500 debited from a/c XX5566. Your a/c XX778 is safe.",
        )) assertNull(read(text), text)
    }

    private fun LlmExtraction.filed() = Triple(eventType, value("account_suffix") ?: value("card_last4"), value("amount"))

    @Test
    fun `the other party's ending never gets the amount or the balance`() {
        val out = answered(
            "NWBK: A/c 011-223***-566 is debited with INR 40.00- on 05NOV with UTR NWBKN60011 as NEFT via Online to TDWT A/c ***9087 Test User . " +
                "Avl Bal is INR 1,250.00 . Report fraud 18000000002.",
        )
        assertEquals(Triple(EventType.SPEND, "566", "4000"), out.filed())
        assertEquals("125000" to Rail.BANK_TRANSFER, out.value("available_balance") to out.rail)
        val into = answered(
            "NWBK: A/c 011-223***-566 is credited with INR 2,400.00+ on 05NOV with UTR TDWTR60011 as NEFT from TDWT A/c ***9087 of TEST USER . " +
                "Your Avl Bal is INR 3,650.00 .",
        )
        assertEquals(Triple(EventType.PAYMENT_RECEIVED, "566", "240000"), into.filed())
        assertEquals("365000", into.value("available_balance"))
        for ((text, filed) in listOf(
            "Rs.2,400 sent from A/c XX5566 to A/c XX778." to Triple(EventType.SPEND, "5566", "240000"),
            "Rs.500 received in A/c XX5566 from Tidewater Bank A/c XX778." to Triple(EventType.PAYMENT_RECEIVED, "5566", "50000"),
            "Your a/c XX5566 is debited for Rs.500 and credited to a/c XX778 of TEST USER." to Triple(EventType.SPEND, "5566", "50000"),
            "Your A/c XX5566 of TEST USER is debited for Rs.500." to Triple(EventType.SPEND, "5566", "50000"),
            "Rs.500 debited to A/c XX5566 by transfer to A/c XX778." to Triple(EventType.SPEND, "5566", "50000"),
            "Rs.500 debited from A/c XX5566 for IMPS to TEST USER, A/c XX778." to Triple(EventType.SPEND, "5566", "50000"),
            "A/c XX5566 debited Rs.500; beneficiary A/c XX778." to Triple(EventType.SPEND, "5566", "50000"),
            "Rs.500 credited to A/c XX5566 from TEST USER, A/c XX778." to Triple(EventType.PAYMENT_RECEIVED, "5566", "50000"),
            "Rs.500 credited to A/c XX5566; remitter A/c XX778." to Triple(EventType.PAYMENT_RECEIVED, "5566", "50000"),
            "Account update: Rs.500 debited to A/c XX5566." to Triple(EventType.SPEND, "5566", "50000"),
            "Rs.500 received from TEST USER, A/c XX5566 credited." to Triple(EventType.PAYMENT_RECEIVED, "5566", "50000"),
            "Rs.500 debited from A/c XX5566 of Northwind Bank." to Triple(EventType.SPEND, "5566", "50000"),
            "Dear Account Holder, Rs.500 charged to A/c XX5566." to Triple(EventType.SPEND, "5566", "50000"),
        )) assertEquals(filed, answered(text).filed(), text)
        // The user's own ending is not there, or cannot be told: nothing.
        for (text in listOf(
            "A/c is debited with INR 40.00 on 05-11-26 as NEFT to TDWT A/c ***9087 Test User. Avl Bal is INR 1,250.00.",
            "Your a/c is credited with INR 40.00 from TDWT A/c ***9087. Avl Bal is INR 1,250.00.",
            "Rs.500 credited to A/c XX9087 of TEST USER.",
            "Rs.500 credited to beneficiary A/c XX9087. Avl Bal Rs.2,400",
            "Rs.500 credited to TEST USER A/c XX9087 by IMPS from your account. Avl Bal Rs.2,400",
            "Rs.500 credited to A/c XX9087 from your A/c XX5566. Avl Bal Rs.2,400",
            "Your payment of Rs.500 has been credited to A/c XX9087.",
            "Rs.500 debited for transfer to A/c XX9087. Avl Bal Rs.2,400",
            "NEFT txn of Rs.500 to A/c XX9087 is successful. Avl Bal Rs.2,400",
            "Rs.500 debited; IMPS beneficiary A/c XX9087. Avl Bal Rs.2,400",
            "Rs.500 debited from your savings account towards A/c XX9087. Avl Bal Rs.2,400",
            "Rs.500 debited from your account to TEST USER, A/c XX9087. Avl Bal Rs.2,400",
            "Your account is credited with Rs.500 from TEST USER, A/c XX9087. Avl Bal Rs.2,400",
            "Rs.500 credited to your account. Remitter A/c XX9087. Avl Bal Rs.2,400",
            // Told by the bank of whoever was paid: the money came in, and the ending after "from" is the sender's.
            "TEST USER sent you Rs.500 from A/c XX9087. Avl Bal Rs.2,400",
            "TEST USER sent you Rs.500 from A/c XX9087 to A/c XX5566. Avl Bal Rs.2,400",
            "Rs.500 sent by TEST USER from A/c XX9087 to your A/c XX5566. Avl Bal Rs.2,400",
            "Rs.500 paid to your A/c XX5566 from A/c XX9087. Avl Bal Rs.2,400",
            "Rs.500 debited from a/c XX5566 of TEST USER and credited to a/c XX778 of SAMPLE PERSON.",
        )) assertNull(read(text), text)
    }

    @Test
    fun `the user's own transfer that reached somebody is money out, or nothing`() {
        val reached = "has been credited to the TDWT A/c XXXXXXXXXX9087 of TEST USER on 05-11-2026 at 09:05:07 ."
        assertNull(read("Dear Customer, your NEFT transaction with reference number NWBKN60011 for INR 40.00 $reached"))
        assertNull(read("Your IMPS transfer for INR 40.00 was credited to the A/c XX9087."))
        assertNull(read("Your NEFT transaction for INR 40.00 has been credited to TEST USER. A/c XX5566."))
        assertNull(read("Your NEFT transfer of INR 40.00 from A/c XX5566 has been received."))
        assertEquals(Triple(EventType.SPEND, "5566", "4000"), answered("Your NEFT transaction from A/c XX5566 for INR 40.00 $reached").filed())
        assertEquals(Triple(EventType.SPEND, "5566", "4000"), answered("Your NEFT transfer of INR 40.00 from A/c XX5566 has been credited to TEST USER.").filed())
        // A payment to the user's own card, and a transfer into the user's own account.
        assertEquals(Triple(EventType.PAYMENT_RECEIVED, "4321", "4000"), answered("Online Payment of Rs.40 was credited to your card ending 4321.").filed())
        assertEquals(Triple(EventType.PAYMENT_RECEIVED, "5566", "4000"), answered("Your NEFT transfer for Rs.40 has been credited to your A/c XX5566.").filed())
    }

    @Test
    fun `a card payment that names the account it came from is the card's, and a credit card's`() {
        for (text in listOf(
            "Payment of Rs.500 credited to your Card XX4321 from A/c XX5566.",
            "Payment of Rs.500 received on your Credit Card XX4321 from A/c XX5566.",
        )) {
            val x = answered(text)
            assertEquals(Triple(EventType.PAYMENT_RECEIVED, "4321", "50000") to FundingSource.CREDIT_CARD, x.filed() to x.fundingSource, text)
        }
        assertNull(read("Rs.500 credited to your card from your A/c XX5566."))
    }

    @Test
    fun `four digits after a card word that are no ending`() {
        for (text in listOf(
            "Rs.50 spent on card XX4321 at ACME STORE. To block card 1800 123 4567.",
            "Rs.50 spent on card XX4321 at ACME STORE. Get card 2026 now.",
            "Rs.50 spent on card XX4321 at ACME STORE. SMS BLOCK CARD 9087 to 18000000002.",
        )) assertEquals("4321", answered(text).value("card_last4"), text)
        assertEquals("5566", answered("Rs.50 debited from A/c XX5566. SMS BLOCK CC 4321 to 18000000002.").value("account_suffix"))
        assertNull(read("Rs.50 spent on your card. Card 1800 123 4567 to report."))
        assertNull(read("Rs.50 spent on your credit card 5000 limit left."))
        assertNull(read("Rs.50 spent on your credit card 1234 5678 9012 4321 at ACME STORE."))
    }

    @Test
    fun `a card's ending with no mask or after a mask that stands apart, and none from an address`() {
        assertEquals("4321", answered("Rs.50.00 spent On Northwind Bank Card 4321 At *9087@nwb by UPI 600112345678 On 05-11 Not You? SMS BLOCK CC 4321 to 18000000002").value("card_last4"))
        val apart = answered("You've spent INR 50.00 on your card ** 54321 at ACME STORE on 05 Nov 2026.")
        assertEquals("4321" to "54321", apart.value("card_last4") to apart.raw("card_last4"))
        assertEquals("5566", answered("Rs.50 debited from A/c XX5566 to VPA xx9087.shop@nwb.").value("account_suffix"))
        assertNull(read("Rs.50 paid from your card to *9087@nwb."))
        assertNull(read("Rs.50 spent on credit card 4321.50 at ACME STORE."))
        assertNull(read("Rs.50 spent on your gift card 4321 at ACME STORE."))
    }

    @Test
    fun `an amount due is read without a label only when it is the card's`() {
        for ((text, minimum) in listOf(
            "Reminder: Rs.2,400 is due on 05-11-26 for your Credit Card XX4321. Minimum due Rs.125. Please pay to avoid charges." to "12500",
            "Payment of Rs.2,400 for Credit Card ending 4321 is due on 05-11-26." to null,
            "Your Credit Card XX4321 bill of Rs.2,400 is due by 05-11-26. Min due Rs.125. Pay now to avoid late fee." to "12500",
        )) {
            val x = answered(text)
            assertEquals(EventType.DUE_REMINDER, x.eventType, text)
            assertEquals(listOf("240000", minimum, "2026-11-05", "4321"), listOf(x.value("total_due"), x.value("minimum_due"), x.value("due_date"), x.value("card_last4")), text)
        }
        for (text in listOf(
            "Your ACME PLUS subscription of Rs.500 is due on 05-11-26 on Credit Card XX4321.",
            "Rs.500 for ACME PLUS is due on 05-11-26 on your Credit Card XX4321.",
            "Rs.500 is due on 05-11-26. Pay using Credit Card XX4321.",
            "Your policy premium of Rs.500 is due on 05-11-26 for Credit Card XX4321.",
            "Auto-debit of Rs.500 from your Credit Card XX4321 is due on 05-11-26.",
        )) assertNull(read(text), text)
    }

    @Test
    fun `refund, also when it is said as a refund that was credited`() {
        val a = answered("Credit card x9087: Rs.125 refunded at Blue Kettle Cafe. Total outstanding Rs.7,00,000.00.")
        assertEquals(EventType.REFUND, a.eventType)
        assertEquals("70000000", a.value("total_outstanding"))
        assertEquals("Blue Kettle Cafe", a.value("merchant"))
        val b = answered("Refund of INR 50.00 credited to credit card ending 4321.")
        assertEquals(EventType.REFUND, b.eventType)
        assertEquals("5000", b.value("amount"))
        assertEquals(EventType.REFUND, answered("Rs 2,400 reversed in A/c XX5566.").eventType)
    }

    @Test
    fun `payment received in an account and on a credit card`() {
        val a = answered("INR 2400 credited to A/c XX5566 via NEFT from TEST USER on 05-Nov-26. UTR 600112345678. Avl bal INR 7,00,000.00.")
        assertEquals(EventType.PAYMENT_RECEIVED, a.eventType)
        assertEquals(Rail.BANK_TRANSFER, a.rail)
        assertEquals(FundingSource.BANK_ACCOUNT, a.fundingSource)
        assertEquals("5566", a.value("account_suffix"))
        assertEquals("TEST USER", a.value("merchant"))
        assertEquals("600112345678", a.value("txn_ref"))
        assertEquals("70000000", a.value("available_balance"))
        val b = answered("Payment of Rs.2,400 received on credit card XX4321.")
        assertEquals(EventType.PAYMENT_RECEIVED, b.eventType)
        assertEquals(Rail.CARD, b.rail)
        assertEquals(FundingSource.CREDIT_CARD, b.fundingSource)
    }

    @Test
    fun `a UPI address is no reference, its number is the same in every payment`() {
        val address = answered("Rs 500.00 debited from A/c XX1234 on 21-10-2026 to UPI/919800000001@okzz")
        assertEquals("919800000001@okzz", address.value("vpa"))
        assertNull(address.value("upi_ref"))
        assertEquals("700000000001", answered("Rs 500.00 debited from A/c XX1234 on 21-10-2026 by UPI/700000000001/TEST PAYEE").value("upi_ref"))
        assertEquals("700000000001", answered("Rs 500.00 debited from A/c XX1234 on 21-10-2026 (UPI 700000000001).").value("upi_ref"))
        // The bank's own number, in every message it sends.
        for (block in listOf("BLOCK UPI 919800000001", "UPI: 919800000001"))
            assertNull(answered("Rs 500.00 debited from A/c XX1234 on 21-10-2026. Not you? SMS $block").value("upi_ref"))
    }

    @Test
    fun `statement generated needs a total due`() {
        val x = answered("Your credit card XX4321 statement dated 16-10-26 is generated. Total due Rs.2,400, minimum due Rs.125, pay by 05-11-26.")
        assertEquals(EventType.STATEMENT_GENERATED, x.eventType)
        assertNull(x.rail)
        assertEquals(FundingSource.CREDIT_CARD, x.fundingSource)
        assertEquals("240000", x.value("total_due"))
        assertEquals("12500", x.value("minimum_due"))
        assertEquals("2026-11-05", x.value("due_date"))
        assertEquals("2026-10-16", x.value("statement_date"))
        // No digits at all is allowed for a bill.
        val bare = answered("Statement generated for your credit card. Amount due INR 2,400.")
        assertEquals(emptySet<String>(), bare.names() - setOf("total_due"))
        // "statement" with no total due and no due date is nothing.
        assertNull(read("Your credit card XX4321 statement is ready."))
    }

    @Test
    fun `due reminder needs a due date, and a bare card on a bill is a credit card`() {
        val x = answered("Payment for card ending 4321 is due on 28-Nov.")
        assertEquals(EventType.DUE_REMINDER, x.eventType)
        assertNull(x.rail)
        assertEquals(FundingSource.CREDIT_CARD, x.fundingSource)
        assertEquals("2026-11-28", x.value("due_date"))
        assertEquals("4321", x.value("card_last4"))
        val y = answered("Reminder: total due Rs 2,400 on credit card XX9087 is due on 28/11/2026. Min due Rs 125.")
        assertEquals("240000", y.value("total_due"))
        assertEquals("12500", y.value("minimum_due"))
        // No date: not a reminder. No card and no credit wording: nobody's bill.
        assertNull(read("Total due Rs 2,400 on credit card XX9087."))
        assertNull(read("Your payment is due on 28-11-26."))
        // A bank account has no due date (template-format.md 4, rule 4).
        assertNull(read("Payment for A/c XX5566 is due on 28-11-26."))
    }

    @Test
    fun `balance update needs an ending and a labelled figure and no other amount`() {
        val a = answered("A/c XX5566: Avl bal Rs.98,765.43.")
        assertEquals(EventType.BALANCE_UPDATE, a.eventType)
        assertNull(a.rail)
        assertEquals(FundingSource.BANK_ACCOUNT, a.fundingSource)
        assertEquals("9876543", a.value("available_balance"))
        val b = answered("Credit card XX4321: Available limit is INR 7,00,000.00.")
        assertEquals(FundingSource.CREDIT_CARD, b.fundingSource)
        assertEquals("70000000", b.value("available_limit"))
        val c = answered("Debit card XX4321: Available balance Rs 500.")
        assertEquals("4321", c.value("card_last4"))
        assertEquals(FundingSource.BANK_ACCOUNT, c.fundingSource)
        assertNull(read("Your available balance is Rs.98,765.43."))
        // A total limit is a credit sign but not a field of its own.
        assertNull(read("Credit card XX4321: credit limit Rs 5,00,000."))
    }

    // ------------------------------------------------------------------------------------- declined types

    @Test
    fun `fee, EMI, points, voucher and terms messages are left to the model`() {
        for (text in listOf(
            "Late payment fee of Rs.125 charged on credit card XX4321.",
            "Annual fee of Rs.2,400 debited from credit card XX9087.",
            "Finance charges of Rs.125 debited from credit card XX9087.",
            "Txn of Rs.1,23,456 on credit card XX4321 converted to EMI.",
            "Your purchase of INR 2,400 on credit card XX9087 is booked as EMI.",
            "125 reward points credited on credit card XX4321.",
            "Lounge voucher issued on credit card XX4321.",
            "Terms of your credit card XX4321 change from 05-11-26.",
        )) {
            assertNull(read(text), text)
        }
    }

    @Test
    fun `a footer does not hide the payment, whatever type it makes the detector say`() {
        val plain = answered("Rs.9,000 spent on credit card XX4321 at ACME STORE.")
        for ((footer, hint) in listOf(
            "Convert to EMI now." to EventType.EMI_CONVERSION,
            "Convert into EMIs of Rs.750 a month." to EventType.EMI_CONVERSION,
            "You have earned 50 points. Rs.20 cashback will be credited." to EventType.REWARD_POINTS_CREDITED,
            "You earned 2,400 points with Rs.50 bonus." to EventType.REWARD_POINTS_CREDITED,
            "Terms and conditions are at your branch, w.e.f. today." to EventType.TERMS_CHANGE,
            "Lounge pass on spends above Rs.5,000." to EventType.LOUNGE_VOUCHER_ISSUED,
            "Win exciting rewards! Apply now." to EventType.SPEND,
        )) {
            if ("Lounge" in footer) continue // Rs.5,000 there is no offer word's figure: two readings, see below.
            val x = read("Rs.9,000 spent on credit card XX4321 at ACME STORE. $footer", hint)
            assertEquals(plain, x, footer)
        }
        // Still two readings: a second figure whose line says money moved, or says nothing this extractor knows.
        assertNull(read("Rs.9,000 spent on credit card XX4321 at ACME STORE. Rs.20 cashback credited.", EventType.SPEND))
        assertNull(read("Rs.9,000 spent on credit card XX4321 at ACME STORE. Rs.5,000 more at ACME STORE.", EventType.SPEND))
        // The words in the payment's own sentence still decide.
        assertNull(read("Interest of Rs.125 debited from A/c XX5566."))
        assertNull(read("EMI of Rs.750 debited from A/c XX5566."))
        // The type comes from the verb, never from the hint. A bill with a declined hint is left to the model.
        assertEquals(plain, read("Rs.9,000 spent on credit card XX4321 at ACME STORE.", EventType.REFUND))
        assertNull(read("Credit card XX4321 statement: total due Rs.9,000, due on 05-11-26.", EventType.TERMS_CHANGE))
    }

    @Test
    fun `a payment told from the other party's side is null`() {
        for (text in listOf(
            "Payment of Rs 599 received for your mobile via Credit Card ending 4321. Thank you.",
            "Premium of Rs 12,000 received for policy 778899 from your account ending 1234.",
            "We have received Rs 5000 from your a/c XX1234 towards SIP in Folio 998877.",
            "Rs 500 received towards your account XX1234.",
            "Rs 5,000 paid towards your Tidewater Bank Credit Card XX4321.",
            "Rs 500 sent to A/c XX5566.",
            "Rs 500 cashback credited to your wallet a/c XX1234.",
            "Rs 900 credited to loan account no. XX1234.",
            "Rs 500 paid using credit card for gift card XX4321.",
        )) assertNull(read(text), text)
        for ((text, type) in listOf(
            "Rs 500 received via NEFT from TEST USER in A/c XX5566." to EventType.PAYMENT_RECEIVED,
            "Your A/c XX5566 is credited by Rs.100 on 01-11-26 by a/c linked to a mobile." to EventType.PAYMENT_RECEIVED,
            "Payment of Rs 5,000 received for your credit card XX4321." to EventType.PAYMENT_RECEIVED,
            "Rs 500 paid using credit card XX4321 at ACME STORE." to EventType.SPEND,
            "Rs 500 paid from A/c XX5566 to ACME STORE." to EventType.SPEND,
        )) assertEquals(type, answered(text).eventType, text)
    }

    @Test
    fun `a balance beside a wallet or a policy is not the card's`() {
        val x = answered("Rs 500 paid using credit card XX4321 at ACME STORE. Wallet limit: Available limit Rs 200.")
        assertNull(x.fields.firstOrNull { it.name == "available_limit" })
        assertEquals("available_limit", answered("Rs 500 paid using credit card XX4321 at ACME STORE. Available limit Rs 200.").fields.last().name)
    }

    @Test
    fun `a bare card is a credit card, at an ATM a debit card`() {
        assertEquals(FundingSource.CREDIT_CARD, answered("Rs.50 spent on card XX4321 at ACME STORE.").fundingSource)
        assertEquals(FundingSource.BANK_ACCOUNT, answered("Rs.500 withdrawn at ATM with card XX4321.").fundingSource)
    }

    // ------------------------------------------------------------------------------------- type and direction

    @Test
    fun `every out verb is a spend, every in verb a payment received`() {
        for (verb in listOf("spent", "debited", "paid", "sent", "withdrawn", "charged")) {
            assertEquals(EventType.SPEND, answered("Rs.50 $verb from A/c XX5566.").eventType, verb)
        }
        assertEquals(EventType.SPEND, answered("Purchase of Rs.50 on debit card XX4321.").eventType)
        assertEquals(EventType.SPEND, answered("Txn of Rs.50 on credit card XX4321 at ACME STORE.").eventType)
        assertEquals(EventType.SPEND, answered("Transaction of Rs.50 on credit card XX4321.").eventType)
        for (verb in listOf("credited", "received", "deposited")) {
            assertEquals(EventType.PAYMENT_RECEIVED, answered("Rs.50 $verb in A/c XX5566.").eventType, verb)
        }
    }

    @Test
    fun `a payment named as a noun beside reversed or refunded is a refund`() {
        for (text in listOf(
            "Txn of Rs.125 on credit card XX4321 reversed.",
            "Transaction of Rs.125 on credit card XX4321 has been reversed.",
            "Purchase of Rs.125 on credit card XX4321 at ACME STORE refunded.",
            "Your txn of Rs.125 on credit card XX4321 at ACME STORE was reversed on 05-11-26.",
            "Txn of Rs.125 on credit card XX4321 reversed and credited.",
        )) {
            val x = answered(text)
            assertEquals(EventType.REFUND, x.eventType, text)
            assertEquals("12500", x.value("amount"), text)
            assertEquals(Rail.CARD, x.rail, text)
        }
        assertEquals("ACME STORE", answered("Purchase of Rs.125 on credit card XX4321 at ACME STORE refunded.").value("merchant"))
        assertEquals("2026-11-05", answered("Your txn of Rs.125 on credit card XX4321 was reversed on 05-11-26.").value("txn_date"))
        // Look-alikes: nothing came back, or not yet, or the out word is a verb, or only the noun "refund".
        for (text in listOf(
            "Txn of Rs.125 on credit card XX4321 at ACME STORE declined.",
            "Txn of Rs.125 on credit card XX4321 will be reversed.",
            "Txn of Rs.125 on credit card XX4321 will be reversed in 5 days.",
            "Transaction of Rs.125 on credit card XX4321 failed. Amount will be refunded.",
            "Txn of Rs.125 on credit card XX4321 is to be refunded.",
            "Reversal of txn of Rs.125 on credit card XX4321 initiated.",
            "Rs.125 debited from A/c XX5566 reversed.",
            "Rs.125 paid for purchase of goods refunded to A/c XX5566.",
            "Refund for txn of Rs.125 on credit card XX4321.",
            "Purchase of Rs.125 on credit card XX4321.".replace("Purchase", "Reversal of purchase"),
        )) {
            assertNull(read(text), text)
        }
        // A plain purchase is still a spend.
        assertEquals(EventType.SPEND, answered("Purchase of Rs.125 on credit card XX4321.").eventType)
    }

    @Test
    fun `two directions, no verb, or a verb in another sentence is null`() {
        assertNull(read("Rs.125 debited from A/c XX5566 and credited to TEST USER."))
        assertNull(read("Rs.125 spent on credit card XX4321 reversed."))
        assertNull(read("Rs.125 debited from A/c XX5566 and refunded."))
        assertNull(read("Rs.125 on credit card XX4321 at ACME STORE."))
        assertNull(read("Alert for credit card XX4321: Rs.125 at ACME STORE. Amount was debited."))
        // "refund" alone names a direction but does not say it happened.
        assertNull(read("Refund of Rs.125 on credit card XX4321."))
    }

    @Test
    fun `failed, not-yet, code and offer messages are null`() {
        for (text in listOf(
            "Txn of Rs.1,234.56 on credit card XX4321 at ACME STORE declined.",
            "Rs.1,234.56 will be debited from A/c XX5566 on 05-11-26.",
            "Payment of Rs.2,400 from A/c XX5566 to ACME STORE initiated.",
            "OTP for txn of Rs.1,234.56 on credit card XX4321 is 9087.",
            "Pre-approved: Rs.50 debited from credit card XX4321 for you. Apply now.",
        )) {
            assertNull(read(text), text)
        }
        // A footer decides nothing.
        assertNotNull(read("Rs.50 spent on credit card XX4321 at ACME STORE. Not you? Call 18000000002 to block your card."))
    }

    // ------------------------------------------------------------------------------------- amount

    @Test
    fun `amount is the one figure with no label`() {
        val x = answered("Avl bal Rs.98,765.43 after Rs.50 debited from A/c XX5566.")
        assertEquals("5000", x.value("amount"))
        assertEquals("9876543", x.value("available_balance"))
        assertNull(read("Rs.1,234.56 and Rs.50 spent on credit card XX4321 at ACME STORE."))
        assertNull(read("Rs.50 spent on credit card XX4321 at ACME STORE. Rs.5 saved."))
    }

    @Test
    fun `every way of writing rupees`() {
        for ((written, paise) in listOf(
            "Rs.125" to "12500", "Rs 125" to "12500", "Rs. 1,23,456" to "12345600", "INR 2400.00" to "240000",
            "INR50.5" to "5050", "₹700,000.00" to "70000000", "₹ 50" to "5000", "2400 INR" to "240000", "50INR" to "5000",
        )) {
            assertEquals(paise, answered("$written spent on credit card XX4321.").value("amount"), written)
        }
    }

    @Test
    fun `a foreign amount is claimed with its currency, and the rupee figure of the same sum wins`() {
        val x = answered("USD 50 spent on credit card XX4321 at ACME STORE. Avl limit Rs.98,765.43.")
        assertEquals("5000" to "USD", x.value("amount") to x.value("currency"))
        assertEquals("9876543", x.value("available_limit"))
        val both = answered("Rs.4,150 (USD 50) spent on credit card XX4321 at ACME STORE.")
        assertEquals("415000" to null, both.value("amount") to both.value("currency"))
        assertNull(read("Rs.4,150 and USD 50 spent on credit card XX4321 at ACME STORE."))
    }

    // ------------------------------------------------------------------------------------- instrument

    @Test
    fun `masked endings and their kinds`() {
        for (tail in listOf("XX4321", "x4321", "*4321", "**4321", "ending 4321", "ending with 4321", "ending in 4321", "..4321")) {
            assertEquals("4321", answered("Rs.50 spent on credit card $tail.").value("card_last4"), tail)
        }
        for ((tail, value) in listOf("XX778" to "778", "no. XXXXXXXX5566" to "5566", "XX600112345678" to "5678", "*556677" to "556677")) {
            assertEquals(value, answered("Rs.50 debited from A/c $tail.").value("account_suffix"), tail)
        }
    }

    @Test
    fun `a five-digit card ending gives the last four with the whole run as raw`() {
        val x = answered("Rs.50 spent on credit card ending 12345 at ACME STORE.")
        assertEquals("2345", x.value("card_last4"))
        assertEquals("12345", x.raw("card_last4"))
        val y = answered("Rs.50 debited from A/c XX600112345678.")
        assertEquals("5678", y.value("account_suffix"))
        assertEquals("600112345678", y.raw("account_suffix"))
    }

    @Test
    fun `two endings, no ending or an ending of unknown kind is null`() {
        assertNull(read("Rs.2,400 debited from A/c XX5566 and credited to A/c XX778."))
        assertNull(read("Rs.500 spent on your credit card at ACME STORE."))
        assertNull(read("Rs.500 credited to your A/c from TEST USER."))
        // A card ending has four to eight digits.
        assertNull(read("Rs.50 spent on credit card XX778."))
        // The same ending twice is one ending.
        assertNotNull(read("Credit card XX4321: Rs.50 spent on card XX4321."))
    }

    // ------------------------------------------------------------------------------------- wordings of P91

    /** The same messages again with the card's four digits unmasked, as listed banks write them (P90). */
    private fun List<String>.orBare(): List<String> = (this + map { it.replace("Card XX4321", "Card 4321") }).distinct()

    @Test
    fun `the new wordings on a card with four bare digits, and never on the digits of an address`() {
        val txn = answered("Txn Rs.500.00 On Northwind Bank Card 4321 At *9087@oksample by UPI 600112345678 On 05-11 Not You? Call 18000000002/SMS BLOCK CC 4321 to 9000000001")
        assertEquals(EventType.SPEND to Rail.UPI, txn.eventType to txn.rail)
        assertEquals(listOf("4321", "50000", "600112345678"), listOf(txn.value("card_last4"), txn.value("amount"), txn.value("upi_ref")))
        assertNull(read("Txn Rs.500.00 At *9087@oksample by UPI 600112345678 from your Northwind Bank Card On 05-11"))
        val shop = answered("INR500.00 spent @ ACME STORE on Tidewater Bank Credit Card 4321 05-11-2026 09:05:07 AM. Avl Lmt: https://example.com/l")
        assertEquals(listOf("SPEND", "4321", "ACME STORE"), listOf(shop.eventType.name, shop.value("card_last4"), shop.value("merchant")))
        val back = answered("Rs.500 for ACME STORE was credited back to your Card 4321.")
        assertEquals(EventType.REFUND to "4321", back.eventType to back.value("card_last4"))
        val line = answered("Credit Card Purchase Card 4321 USD 25.00 ACME STORE 05/11/26 09:05 Your November statement payment due date is 28/11/2026")
        assertEquals(EventType.SPEND to "4321", line.eventType to line.value("card_last4"))
    }

    @Test
    fun `an entry that names the other party's account is the user's own, or nothing`() {
        for (text in listOf(
            "Your A/c XX5566 has a debit by NACH of Rs 500.00 to beneficiary A/c XX9087. Avl Bal Rs 2,400.00.",
            "A/c XX5566 has a debit by NACH of Rs 500.00 on 05/11/26 to A/c XX9087. Avl Bal Rs 2,400.00.",
        )) answered(text).let { assertEquals(Triple(EventType.SPEND, "5566", "50000"), it.filed(), text) }
        for (text in listOf(
            "Your account has a debit by NACH of Rs 500.00 to beneficiary A/c XX9087. Avl Bal Rs 2,400.00.",
            "Your account has a debit by NEFT of Rs 500.00 to A/c XX9087. Avl Bal Rs 2,400.00.",
        )) assertNull(read(text), text)
        // The noun in "your NEFT transaction INR 50" is no payment beside its "credited".
        val sent = answered("Your NEFT transaction INR 50.00 from A/c XX5566 has been credited to the A/c XX9087 of TEST USER on 05-11-2026.")
        assertEquals(Triple(EventType.SPEND, "5566", "5000"), sent.filed())
        assertNull(read("Your NEFT transaction INR 50.00 has been credited to the A/c XX9087 of TEST USER on 05-11-2026."))
    }

    @Test
    fun `an entry of an account without an ending is never filed on the ending it names`() {
        for (text in listOf(
            "Your account has a debit for Card 4321 of Rs 500. Avl Bal Rs 2,400.",
            "Your account has a debit by NEFT for A/c XX9087 of Rs 500. Avl Bal Rs 2,400.",
            "Your account has a debit by IMPS/XX9087 of Rs 500. Avl Bal Rs 2,400.",
            "Your account has a credit for transfer to A/c XX9087 of Rs 500. Avl Bal Rs 2,400.",
            "Txn Rs 500 on Northwind account to A/c XX9087. Avl Bal Rs 2,400.",
            "Txn Rs 500 from your account towards Card 4321. Avl Bal Rs 2,400.",
        )) assertNull(read(text), text)
        assertEquals(Triple(EventType.SPEND, "5566", "50000"), answered("Your account has a debit of Rs 500 from A/c XX5566.").filed())
        assertEquals("4321", answered("Txn Rs 500 on Card 4321 to A/c XX9087 by UPI.").value("card_last4"))
    }

    @Test
    fun `a payment that came back is on the account it had left, or nowhere`() {
        for (text in listOf(
            "Rs 500 credited back to A/c XX5566 from A/c XX9087. Avl Bal Rs 2,400.",
            "Rs 500 sent from A/c XX5566 to A/c XX9087 is credited back to your account. Avl Bal Rs 2,400.",
            "Rs 500 debited from A/c XX5566 for NEFT to A/c XX9087 has been credited back. Avl Bal Rs 2,400.",
            "Your NEFT of Rs 500 to A/c XX9087 has been credited back to your A/c XX5566. Avl Bal Rs 2,400.",
            "Your A/c XX5566 has a credit for reversal of NEFT to A/c XX9087 of Rs 500. Avl Bal Rs 2,400.",
        )) answered(text).let {
            assertEquals(Triple(EventType.REFUND, "5566", "50000"), it.filed(), text)
            assertEquals("240000", it.value("available_balance"), text)
        }
        for (text in listOf(
            "Rs 500 credited back to your account from A/c XX9087. Avl Bal Rs 2,400.",
            "Your NEFT txn Rs 500 to A/c XX9087 was reversed. Avl Bal Rs 2,400.",
            "Your NEFT txn of Rs 500 to A/c XX9087 was credited back. Avl Bal Rs 2,400.",
            "Rs 500 paid to A/c XX9087 has been refunded. Avl Bal Rs 2,400.",
        )) assertNull(read(text), text)
        assertEquals("4321", answered("Rs 500 reversed for your txn from Card XX4321.").value("card_last4"))
        assertEquals("5566", answered("Rs 500 debited to A/c XX5566 has been reversed.").value("account_suffix"))
        // "Your transaction" is what the refund is for, not a transfer that arrived.
        assertEquals(EventType.REFUND, answered("Refund for your transaction Rs 500 at ACME STORE credited to Card 4321.").eventType)
        for (text in listOf("Your transaction Rs 500 on Card 4321 is credited to merchant.", "Your transaction of Rs 500 is credited to merchant.")) assertNull(read(text), text)
        assertEquals(EventType.REFUND, answered("Your txn Rs 500 on Card 4321 at ACME STORE has been credited back.").eventType)
    }

    @Test
    fun `a footer that runs on from a transaction takes nothing from it, a reminder of one is none`() {
        assertEquals(EventType.SPEND, answered("Txn Rs 500 on Card 4321 at ACME STORE on 05-11, if disputed call 18000000002.").eventType)
        assertNull(read("Reminder: Txn Rs 500 for ACME PLUS via Card 4321 on 05-12-26 as per standing instruction."))
    }

    @Test
    fun `a standing instruction that was carried out is left alone, its bank reports the spend as well`() {
        val text = "We have successfully processed the payment of INR 500.00 for ACME PLUS, as per the Standing Instruction AB12, on 05/11/2026 for your Northwind Bank Credit Card 4321."
        assertNull(read(text))
        assertEquals(false, KeywordEventDetector(bundledWording).detect("NWBANK", text).likelyEvent)
    }

    @Test
    fun `a transaction named with its figure is a payment only when it was made on a card or account`() {
        for (text in listOf(
            "Txn Rs.500 on Northwind Card XX4321 at ACME STORE.",
            "Transaction: INR 500 using your credit card XX4321.",
        )) assertEquals(EventType.SPEND to "50000", answered(text).let { it.eventType to it.value("amount") }, text)
        assertEquals(EventType.REFUND, answered("Txn Rs.500 on Card XX4321 at ACME STORE reversed.").eventType)
        for (text in listOf(
            "Txn Rs.500 on Card XX4321 at ACME STORE declined.",
            "Txn Rs.500 on Card XX4321 failed.",
            "Txn Rs.500 on Card XX4321 will be debited on 06-11-26.",
            "Txn Rs.500 on Card XX4321 is pending.",
            "Approve txn Rs.500 on Card XX4321.",
            "To authorise your txn Rs.500 on Card XX4321 open the app.",
            "Txn limit Rs.500 on Card XX4321.",
        ).orBare()) assertNull(read(text), text)
    }

    @Test
    fun `an entry in the account is a payment, not one that is to come`() {
        val debit = answered("Your A/C XXXXX5566 has a debit by NACH of Rs 500.00 on 05/11/26. Avl Bal Rs 2,400.00.")
        assertEquals(listOf("SPEND", "50000", "240000"), listOf(debit.eventType.name, debit.value("amount"), debit.value("available_balance")))
        assertEquals(EventType.PAYMENT_RECEIVED, answered("Your A/C XX5566 has credit for AB12 of Rs 50.00 on 05/11/26.").eventType)
        assertEquals(EventType.REFUND, answered("Your A/C XX5566 has credit for UPI/REVERSAL/600112345678 of Rs 50.00 on 05/11/26.").eventType)
        for (text in listOf(
            "Your A/C XX5566 has a debit by NACH of Rs 500 due on 07/11/26.",
            "Your A/C XX5566 has an upcoming debit by NACH of Rs 500 on 07/11/26.",
            "Your A/C XX5566 has a debit by NACH of Rs 500 scheduled for 07/11/26.",
            "Your A/C XX5566 has a debit by NACH of Rs 500 declined, insufficient funds.",
            "Your A/C XX5566 has a credit limit of Rs 500.",
        )) assertNull(read(text)?.takeIf { it.eventType != EventType.BALANCE_UPDATE }, text)
    }

    @Test
    fun `a statement's due line under a payment takes nothing from it, a bill with figures is still two messages`() {
        val x = answered("Credit Card Purchase Card No XXXX4321 USD 25.00 ACME STORE 05/11/26 09:05 Avl Bal AED 2400.00 Your November statement payment due date is 28/11/2026 0% instalments up to 12 months, NO fees on purchases.")
        assertEquals(listOf("SPEND", "CREDIT_CARD", "2500", "USD", "2026-11-05"), listOf(x.eventType.name, x.fundingSource.name, x.value("amount"), x.value("currency"), x.value("txn_date")))
        assertNull(x.value("due_date"))
        assertNull(read("Rs.500 spent on credit card XX4321 at ACME STORE. Your November statement due on 28/11/2026 total due Rs.2,400."))
        assertEquals(EventType.SPEND, answered("Purchase Credit Card No XXXX4321 Rs.500 ACME STORE 05/11/26 09:05 Pay travel fees in 12 instalments at 0% interest with no fee.").eventType)
        assertNull(read("Pay travel fees in 12 instalments at 0% interest with Credit Card XX4321."))
        // Only a due date: a reminder, never a payment.
        assertEquals(EventType.DUE_REMINDER, answered("Credit Card XX4321: your November statement payment due date is 28/11/2026.").eventType)
        assertNull(read("Purchase of Rs.500 on credit card XX4321 declined. Your November statement due on 28/11/2026"))
    }

    @Test
    fun `a balance as on yesterday has that day`() {
        val x = answered("Available Bal in Northwind Bank A/c XX5566 as on yesterday:04-NOV-26 is INR 2,400.00. Cheques are subject to clearing.")
        assertEquals(listOf("BALANCE_UPDATE", "240000", "2026-11-04"), listOf(x.eventType.name, x.value("available_balance"), x.value("txn_date")))
        assertNull(answered("Avl bal in A/c XX5566 is Rs.2,400.").value("txn_date"))
    }

    @Test
    fun `a dotted triple after at is a time`() {
        val x = answered("A/c XX5566 is credited with INR 500.00+ on 05-11-26 at 12.10.27 by NEFT. Avl Bal is INR 2,400.00.")
        assertEquals("2026-11-05" to "12:10:27", x.value("txn_date") to x.value("txn_time"))
        val timeOnly = answered("A/c XX5566 is credited with INR 500.00+ on 05NOV at 12.10.27 by NEFT.")
        assertNull(timeOnly.value("txn_date"))
        assertEquals("2026-11-05", answered("Rs.500 spent on card XX4321 on 05.11.26.").value("txn_date"))
    }

    @Test
    fun `a payment that is credited back is a refund`() {
        val x = answered("Alert! USD 2.00 spent on Lakeshore Credit Card XX4321 is credited back to your Card. Available credit limit is INR 2,400.00.")
        assertEquals(listOf("REFUND", "200", "USD", "240000"), listOf(x.eventType.name, x.value("amount"), x.value("currency"), x.value("available_limit")))
        assertNull(read("Rs.500 spent on Credit Card XX4321 will be credited back to your card in 3 days."))
        assertNull(read("Rs.500 spent on Credit Card XX4321, Rs.50 is credited back to your card."))
        assertEquals(EventType.REFUND, answered("INR 50 credited to Credit Card XX4321 from ACME STORE on 05-11-26. Refund adjusted against total outstanding.").eventType)
        assertEquals(EventType.PAYMENT_RECEIVED, answered("INR 50 credited to Credit Card XX4321 on 05-11-26. Refunds take 7 days.").eventType)
        val revised = answered("ACME STORE refund of Rs 500 credited to Credit Card XX4321 on 05-NOV-26. Revised total due Rs 2,400, minimum due Rs 125")
        assertEquals(EventType.REFUND to "50000", revised.eventType to revised.value("amount"))
        val paid = answered("Payment of Rs 500 received on Credit Card XX4321. Total due Rs 2,400, minimum due Rs 125")
        assertEquals(EventType.PAYMENT_RECEIVED to "50000", paid.eventType to paid.value("amount"))
    }

    @Test
    fun `a bill whose figures say Dr is read, one that says Cr is not`() {
        val x = answered("Your statement for Northwind Credit Card no. XX4321 is generated. Due on: 28-11-26 Total amt: INR Dr. 2,400.50 Min amt due: INR Dr. 125.00 Pay at example.com To view fees & charges: https://example.com/f")
        assertEquals(
            listOf("STATEMENT_GENERATED", "240050", "12500", "2026-11-28"),
            listOf(x.eventType.name, x.value("total_due"), x.value("minimum_due"), x.value("due_date")),
        )
        assertNull(read("Your statement for Credit Card no. XX4321 is generated. Due on: 28-11-26 Total amt: INR Cr. 2,400.50 Min amt due: INR 0.00")?.value("total_due"))
    }

    @Test
    fun `the shop after an at sign`() {
        assertEquals("ACME STORE", answered("INR500 spent @ ACME STORE on Tidewater Credit Card XX4321 05-11-2026.").value("merchant"))
        assertNull(read("INR500 spent @ ACME STORE on Tidewater Credit Card XX4321 was declined."))
        assertEquals("FEE BAZAAR", answered("INR500 spent @ FEE BAZAAR on Tidewater Credit Card XX4321.").value("merchant"))
    }

    @Test
    fun `a transaction or entry that was only tried, asked for, held or returned is no payment`() {
        for (text in listOf(
            "Txn Rs.500 on Card XX4321 not permitted.",
            "Txn Rs.500 on Card XX4321 timed out.",
            "Txn Rs.500 on Card XX4321 attempted. If not you call 18000000002.",
            "Txn Rs.500 on Card XX4321 at ACME STORE is on hold.",
            "Txn Rs.500 on Card XX4321 at ACME STORE requires your approval.",
            "Txn Rs.500 on Card XX4321 initiated.",
            "Suspicious txn Rs.500 on Card XX4321. Reply YES to approve.",
            "Did you attempt a txn Rs.500 on Card XX4321? Reply YES or NO.",
            "Enter PIN to complete txn Rs.500 on Card XX4321.",
            "Max txn Rs.5000 on Card XX4321 per day.",
            "Pre-auth txn Rs.500 on Credit Card XX4321 at ACME HOTEL.",
            "Your A/c XX5566 has a debit by NACH of Rs 500 returned. Avl Bal Rs 100.",
            "Your A/c XX5566 has a debit freeze of Rs 500.",
        ).orBare()) {
            assertNull(read(text), text)
            assertTrue(KeywordEventDetector(bundledWording).detect("NWBANK", text).type != EventType.SPEND, text)
        }
        assertEquals("MAX STORE", answered("Txn Rs.500 at MAX STORE on Card XX4321.").value("merchant"))
    }

    @Test
    fun `a line below a payment is set aside only when it is a line of its own and the payment was made`() {
        for (text in listOf(
            "Purchase of Rs.5000 on Credit Card XX4321 is eligible for 0% instalments.",
            "Purchase of Rs.5000 on Credit Card XX4321 converted into 0% EMI for 12 months.",
            "Rs.5000 purchase on Credit Card XX4321 at ACME STORE can be paid in 0% instalments.",
            "Rs.2,400 to be paid on Credit Card XX4321 November statement due on 28/11/2026",
            "Rs.2,400 not yet paid on Credit Card XX4321 your November statement due on 28/11/2026",
            "Paid Rs.500? Credit Card XX4321 November statement due on 28/11/2026",
        ).orBare()) assertNull(read(text), text)
    }

    @Test
    fun `a promise of money back is no refund`() {
        for (text in listOf(
            "Rs.500 shall get credited back to Credit Card XX4321 within 7 days.",
        ).orBare()) assertNull(read(text), text)
        assertEquals(EventType.SPEND, answered("Rs.500 debited from A/c XX5566 for UPI txn. If failed, amount is credited back in 3 days.").eventType)
        assertEquals(EventType.PAYMENT_RECEIVED, answered("Rs.500 credited to A/c XX5566. Refund processed in 7 days if not delivered.").eventType)
    }

    @Test
    fun `a balance beside a credit card that was paid is an account's, and unclear`() {
        for (text in listOf(
            "Rs.500 debited via NEFT towards credit card XX1234. Avl Bal Rs.2,400.",
            "Rs.500 withdrawn using card XX5678 for credit card bill. Avl Bal Rs.2,400.",
            "Rs.500 spent on card XX5678 at ACME STORE. Avl Bal Rs.2,400. Apply for a credit card with Rs.0 fee.",
        )) assertNull(read(text), text)
        assertEquals(FundingSource.CREDIT_CARD, answered("Payment of AED 500 credited to your Credit Card XX4321. Avl Bal AED 900.").fundingSource)
    }

    @Test
    fun `an overdrawn balance and one from before the payment are not read`() {
        assertNull(answered("Rs.500 debited from A/c XX5566. Avl Bal INR Dr. 2,400.").value("available_balance"))
        assertEquals("240000", answered("Rs.500 spent on Credit Card XX4321. Total outstanding INR Dr. 2,400.").value("total_outstanding"))
        assertNull(answered("Rs.500 debited from A/c XX5566 on 05-11-26. Avl Bal as on yesterday:04-NOV-26 is INR 2,400.00").value("available_balance"))
        assertEquals("240000", answered("Rs.500 debited from A/c XX5566 on 05-11-26. Avl Bal as on 05-11-26 is INR 2,400").value("available_balance"))
    }

    @Test
    fun `a dotted date after at stays a date when no date stands before it`() {
        val x = answered("Rs.500 spent on card XX4321 at 05.11.26.")
        assertEquals("2026-11-05" to null, x.value("txn_date") to x.value("txn_time"))
    }

    // ------------------------------------------------------------------------------------- funding source

    @Test
    fun `funding source needs exactly one side's sign`() {
        // "Credit card" names the card; what the bank calls a balance beside it is not read.
        val named = answered("Rs.50 spent on credit card XX4321 at ACME STORE. Avl bal Rs.98,765.43.")
        assertEquals(FundingSource.CREDIT_CARD to setOf("amount", "card_last4", "merchant"), named.fundingSource to named.names())
        assertNull(read("Rs.50 paid from A/c XX5566 towards your credit card."))
        assertEquals(FundingSource.CREDIT_CARD, answered("Rs.50 spent on card XX4321. Avl limit Rs.9,000.").fundingSource)
        assertEquals(FundingSource.CREDIT_CARD, answered("Rs.50 spent on card XX4321. Total outstanding Rs.9,000.").fundingSource)
        assertEquals(FundingSource.BANK_ACCOUNT, answered("Rs.50 spent on card XX4321. Avl bal Rs.9,000.").fundingSource)
        assertEquals(FundingSource.BANK_ACCOUNT, answered("Rs.50 spent on debit card XX4321.").fundingSource)
        assertEquals(FundingSource.BANK_ACCOUNT, answered("Rs.50 spent on savings card XX4321.").fundingSource)
        // A sign counts only where the money or the ending is.
        assertEquals(
            FundingSource.CREDIT_CARD,
            answered("Rs.50 spent on credit card XX4321. Not you? Call us to block your account.").fundingSource,
        )
    }

    @Test
    fun `an unlabelled available figure follows the funding source`() {
        assertEquals("900000", answered("Rs.50 spent on credit card XX4321. Available Rs.9,000.").value("available_limit"))
        assertEquals("900000", answered("Rs.50 debited from A/c XX5566. Avl Rs.9,000.").value("available_balance"))
    }

    // ------------------------------------------------------------------------------------- rail

    @Test
    fun `rail by wording`() {
        assertEquals(Rail.UPI, answered("Rs.50 debited from A/c XX5566 via UPI.").rail)
        assertEquals(Rail.UPI, answered("Rs.50 debited from A/c XX5566 to merchant01@ybl.").rail)
        assertEquals(Rail.UPI, answered("Rs.50 debited from A/c XX5566. UPI Ref 600112345678.").rail)
        assertEquals(Rail.UPI, answered("Rs.50 spent on credit card XX4321 via UPI.").rail)
        for (word in listOf("NEFT", "IMPS", "RTGS")) {
            assertEquals(Rail.BANK_TRANSFER, answered("Rs.50 sent from A/c XX5566 via $word.").rail, word)
        }
        assertEquals(Rail.ATM, answered("Rs.500 withdrawn from A/c XX5566 at ATM.").rail)
        assertEquals(Rail.ATM, answered("Cash withdrawal of Rs.500 debited from A/c XX5566.").rail)
        assertEquals(Rail.ATM, answered("Rs.500 withdrawn using debit card XX4321 via ATM.").rail)
        // ATM is for a spend from a bank account only; a card ending is then the rail.
        assertEquals(Rail.CARD, answered("Rs.500 withdrawn using credit card XX4321 via ATM.").rail)
        assertEquals(Rail.CARD, answered("Rs.50 spent on debit card XX4321.").rail)
        assertEquals(Rail.OTHER, answered("Rs.50 debited from A/c XX5566.").rail)
        assertNull(read("Rs.50 sent from A/c XX5566 via IMPS. UPI Ref 600112345678."))
        // A footer about a UPI PIN is not a rail.
        assertEquals(Rail.OTHER, answered("Rs.50 debited from A/c XX5566. Never share your UPI PIN.").rail)
    }

    // ------------------------------------------------------------------------------------- merchant, vpa, refs

    @Test
    fun `merchant after each cue, up to each stop`() {
        for (cue in listOf("at", "to", "towards", "for")) {
            assertEquals("ACME STORE", answered("Rs.50 debited from A/c XX5566 $cue ACME STORE.").value("merchant"), cue)
        }
        for (cue in listOf("from", "by")) {
            assertEquals("Sample Person", answered("Rs.50 credited to A/c XX5566 $cue Sample Person.").value("merchant"), cue)
        }
        for (rest in listOf(" on 05-11-26", " Ref 600112345678", " UPI Ref 600112345678", " Avl bal Rs.900", " Bal Rs.900", "", " via NEFT")) {
            val text = "Rs.50 debited from A/c XX5566 to Blue Kettle Cafe Pvt Ltd$rest."
            assertEquals("Blue Kettle Cafe Pvt Ltd", answered(text).value("merchant"), text)
        }
        assertEquals("Blue Kettle Cafe", answered("Spent at Blue Kettle Cafe on 05-11-26 on credit card XX4321: Rs 50.").value("merchant"))
        assertEquals("TEST USER", answered("Credited by TEST USER on 05-11-26 to A/c XX5566: Rs.50.").value("merchant"))
    }

    @Test
    fun `merchant is left out when no phrase or more than one could be it`() {
        fun merchantOf(text: String) = answered(text).value("merchant")
        assertNull(merchantOf("Rs.50 spent on credit card XX4321."))
        assertNull(merchantOf("Rs.50 debited from A/c XX5566 to 9000000001."))
        assertNull(merchantOf("Rs.50 paid from A/c XX5566 to ACME STORE for Blue Kettle Cafe."))
        assertNull(merchantOf("Rs.50 debited from A/c XX5566 for your payment."))
        assertNull(merchantOf("Rs.50 credited to A/c XX5566 by NEFT."))
        assertNull(merchantOf("Rs.50 debited from A/c XX5566 to merchant01@ybl."))
        assertNull(merchantOf("Rs.50 debited from A/c XX5566 to " + "A".repeat(121) + "."))
        // The cue before the instrument is not the merchant's.
        assertEquals("ACME STORE", merchantOf("Rs.50 debited to credit card XX4321 at ACME STORE."))
    }

    @Test
    fun `vpa and references`() {
        val x = answered("Rs.50 paid from A/c XX5566 via UPI (VPA Sample.Payee-2@oksbi) to ACME STORE. RRN 600112345678.")
        assertEquals("sample.payee-2@oksbi", x.value("vpa"))
        assertEquals("Sample.Payee-2@oksbi", x.raw("vpa"))
        assertEquals("600112345678", x.value("upi_ref"))
        assertEquals("ACME STORE", x.value("merchant"))
        for (label in listOf("Ref", "Ref No", "Ref no.", "RRN", "UTR", "Txn ID", "Ref:")) {
            assertEquals("700298765431", answered("Rs.50 sent from A/c XX5566 via IMPS. $label 700298765431.").value("txn_ref"), label)
        }
        // Two references, or an email address, give nothing.
        assertNull(answered("Rs.50 sent from A/c XX5566 via IMPS. Ref 700298765431. UTR 600112345678.").value("txn_ref"))
        val mail = answered("Rs.50 debited from A/c XX5566, write to care@northwind.example for help.")
        assertNull(mail.value("vpa"))
        assertEquals(Rail.OTHER, mail.rail)
    }

    // ------------------------------------------------------------------------------------- date and time

    @Test
    fun `every date format of the list`() {
        val formats = mapOf(
            "dd-MM-yy" to "05-11-26", "dd-MM-yyyy" to "05-11-2026", "dd/MM/yy" to "05/11/26", "dd/MM/yyyy" to "05/11/2026",
            "dd-MMM-yy" to "05-Nov-26", "dd-MMM-yyyy" to "05-NOV-2026", "dd MMM yyyy" to "05 Nov 2026", "dd MMM yy" to "05 Nov 26",
            "ddMMMyy" to "05Nov26", "ddMMMyyyy" to "05Nov2026", "yyyy-MM-dd" to "2026-11-05", "dd.MM.yy" to "05.11.26",
            "dd.MM.yyyy" to "05.11.2026", "dd MMM" to "05 Nov", "dd-MMM" to "05-Nov",
        )
        assertEquals(RuleStructuralExtractor.DATE_FORMATS.toSet(), formats.keys)
        for ((format, written) in formats) {
            val x = answered("Rs.50 spent on credit card XX4321 at ACME STORE on $written.")
            assertEquals("ACME STORE", x.value("merchant"), format)
            assertEquals("2026-11-05", x.value("txn_date"), format)
            assertEquals(written, x.raw("txn_date"), format)
        }
        // The guard reads every one of them, so none is dropped on the way to an event.
        assertTrue(FieldConversion.COMMON_DATE_FORMATS.containsAll(RuleStructuralExtractor.DATE_FORMATS))
    }

    @Test
    fun `a date with no year takes the year nearest to the day of receipt`() {
        val january: Instant = OffsetDateTime.parse("2027-01-02T09:00:00+05:30").toInstant()
        val x = extractor.extract("Rs.50 spent on credit card XX4321 on 30-Dec.", january, null)!!
        assertEquals("2026-12-30", x.value("txn_date"))
    }

    @Test
    fun `every time format`() {
        for ((written, value) in listOf("21:47:30" to "21:47:30", "21:47" to "21:47:00", "09:47 PM" to "21:47:00", "09:47:30 pm" to "21:47:30")) {
            val x = answered("Rs.50 spent on credit card XX4321 on 05-11-26 $written at ACME STORE.")
            assertEquals(value, x.value("txn_time"), written)
            assertEquals("2026-11-05", x.value("txn_date"), written)
        }
        // "05 Nov 21:47" is a day and a time, not the year 2021.
        val x = answered("Rs.50 spent on credit card XX4321 on 05 Nov 21:47.")
        assertEquals("2026-11-05", x.value("txn_date"))
        assertEquals("21:47:00", x.value("txn_time"))
    }

    @Test
    fun `two dates in the main sentence leave date and time out`() {
        val x = answered("Rs.50 spent on credit card XX4321 on 05-11-26 21:47, posted on 06-11-26.")
        assertNull(x.value("txn_date"))
        assertNull(x.value("txn_time"))
        // A date in another sentence is not the transaction's.
        assertNull(answered("Rs.50 spent on credit card XX4321. Offer ends 30-11-26.").value("txn_date"))
        // An impossible date is not a date.
        assertNull(answered("Rs.50 spent on credit card XX4321 on 31-04-26.").value("txn_date"))
    }

    // ------------------------------------------------------------------------------------- balances and bills

    @Test
    fun `a label twice with different figures gives no field`() {
        val x = answered("Rs.50 debited from A/c XX5566. Avl bal Rs.900. Closing bal Rs.800.")
        assertNull(x.value("available_balance"))
        val y = answered("Rs.50 debited from A/c XX5566. Avl bal Rs.900. Bal Rs.900.")
        assertEquals("90000", y.value("available_balance"))
    }

    @Test
    fun `a bill beside a payment is null`() {
        assertNull(read("Rs.50 spent on credit card XX4321. Total due Rs.2,400."))
        assertNull(read("Rs.50 received on credit card XX4321, total due Rs.2,400."))
        assertNull(read("Rs.50 received in A/c XX5566. Total due Rs.2,400."))
        assertNull(read("Total due Rs.2,400. Rs.50 received on credit card XX4321."))
        assertNull(read("Statement generated for credit card XX4321. Total due Rs.2,400. Last payment of Rs.50 received."))
        assertNull(read("Total due Rs.2,400 on credit card XX4321 paid. Due on 05-11-26."))
        // "if already paid" in a sentence with no figure is the usual footer.
        assertNotNull(read("Total due Rs.2,400 on credit card XX4321 is due on 28-11-26. Ignore if already paid."))
    }

    // ------------------------------------------------------------------------------------- the guard

    private val samples = listOf(
        "Rs.1,234.56 spent on credit card XX4321 at ACME STORE on 05-11-26 09:05:07. Avl limit Rs.98,765.43.",
        "INR 2400 credited to A/c XX5566 via NEFT from TEST USER on 05-Nov-26. UTR 600112345678. Avl bal INR 7,00,000.00.",
        "Rs.50 paid from A/c XX5566 via UPI (VPA sample.payee-2@oksbi) to ACME STORE. RRN 600112345678.",
        "Your credit card XX4321 statement dated 16-10-26 is generated. Total due Rs.2,400, minimum due Rs.125, pay by 05-11-26.",
        "Payment for card ending 12345 is due on 28-Nov.",
        "A/c XX600112345678: Avl bal Rs.98,765.43.",
        "Rs.500 withdrawn using debit card ending 65431 via ATM on 05Nov26. Bal Rs.900.",
        "Refund of INR 50.00 credited to credit card ending 4321.",
    )

    private fun assertPassesGuard(text: String, x: LlmExtraction) {
        val verdict = guard.check(text, at, x)
        assertTrue(verdict is GuardVerdict.Accepted, "$text: $verdict")
        verdict as GuardVerdict.Accepted
        assertEquals(emptyList<String>(), verdict.droppedFields, text)
        assertEquals(x.fields.size, x.fields.map { it.name }.toSet().size, "a field twice in $text")
        for (f in x.fields) {
            assertTrue(f.raw.isNotEmpty() && text.contains(f.raw), "$text: ${f.name} raw '${f.raw}' is not in the text")
            if (FieldConversion.needsIsolation(FieldTypes.typeOf(f.name)!!)) {
                val isolated = generateSequence(text.indexOf(f.raw)) { text.indexOf(f.raw, it + 1) }.takeWhile { it >= 0 }
                    .any { FieldConversion.isDigitIsolated(text, it, it + f.raw.length) }
                assertTrue(isolated, "$text: ${f.name} raw '${f.raw}' is cut from a longer number")
            }
        }
        assertTrue(FieldTypes.requirementsMet(x.eventType, x.fields.map { it.name }.toSet()), text)
        val moneyMove = x.eventType in setOf(EventType.SPEND, EventType.REFUND, EventType.PAYMENT_RECEIVED)
        assertEquals(moneyMove, x.rail != null, text)
    }

    @Test
    fun `every claim is a literal substring and passes the guard unchanged`() {
        for (text in samples) assertPassesGuard(text, answered(text))
    }

    @Test
    fun `a number cut from a longer one is never returned`() {
        // "4321" here is the end of a longer digit run with no mask before it: not an ending.
        assertNull(read("Rs.50 spent on credit card 98764321."))
        assertNull(read("Rs.50 spent on credit card XX4321.50 at ACME STORE.")?.value("card_last4"))
    }

    /**
     * Property, fixed seed: whatever the text, the extractor does not throw, and anything it returns passes the
     * guard with no field dropped, every raw a literal substring, every digit value digit-isolated.
     */
    @Test
    fun `fuzz - never throws, and the guard never rejects or trims an answer`() {
        val random = Random(20261225)
        val words = listOf(
            "Rs.", "Rs", "INR", "₹", "USD", "50", "125", "2,400", "1,23,456.78", "98,765.43", "7,00,000.00", "0", "4321",
            "spent", "debited", "paid", "sent", "withdrawn", "purchase", "txn of", "credited", "received", "refunded",
            "reversed", "refund", "charged", "declined", "failed", "will be", "initiated", "on", "at", "to", "towards",
            "for", "from", "by", "in", "via", "using", "credit card", "debit card", "card", "A/c", "account", "a/c no.",
            "XX4321", "x9087", "*5566", "**778", "ending 4321", "ending with 12345", "XXXXXXXX5566", "..4321",
            "XX600112345678", "Avl bal", "Bal", "Avl limit", "Available limit", "Total outstanding", "Total due",
            "Amount due", "Min due", "Minimum due", "Available", "statement", "generated", "dated", "due on", "due by",
            "pay by", "due date", "is", "your", "ACME STORE", "Blue Kettle Cafe Pvt Ltd", "TEST USER", "Sample Person",
            "UPI", "NEFT", "IMPS", "ATM", "Ref", "Ref No", "RRN", "UTR", "600112345678", "700298765431", "merchant01@ybl",
            "sample.payee-2@oksbi", "05-11-26", "05/11/2026", "05-Nov-26", "05 Nov 2026", "05Nov26", "2026-11-05",
            "05.11.26", "05 Nov", "05-Nov", "31-02-26", "21:47:30", "09:05", "09:05 AM", "25:99", "fee", "EMI", "points",
            "OTP", "Not you?", "Call 18000000002", "Never share your OTP", "pre-approved", ".", ". ", ":", ",", "(", ")",
            "!", "?", "-", "/", "@", "•", "…", "\u00A0", "😀", "é", "",
        )
        val skeletons = samples + listOf(
            "Rs.50 spent on credit card XX4321 at ACME STORE on 05 Nov 2026. Total outstanding Rs.900.",
            "A/c XX778: INR 125 debited via IMPS to TEST USER on 05/11/2026 21:47 Ref No 700298765431 Bal INR 900.",
            "Credited by Sample Person on 05.11.26 09:05 AM to A/c no. XXXXXXXX5566 via UPI: ₹ 2,400. UPI Ref 600112345678.",
            "Reminder: total due Rs 2,400 on card **9087 is due on 28-Nov. Min due Rs 125.",
            "Credit card x9087: Available limit Rs.7,00,000.00.",
        )
        var answers = 0
        repeat(40_000) { i ->
            val noise = buildString {
                repeat(random.nextInt(0, 22)) {
                    append(words[random.nextInt(words.size)])
                    when (random.nextInt(10)) {
                        0 -> Unit
                        1 -> append(random.nextInt(0x20, 0x250).toChar())
                        else -> append(' ')
                    }
                }
            }
            // Half the texts are pure noise; the other half are an alert's skeleton with a few words dropped in,
            // so that near-misses of a real answer are tried too.
            val text = if (i % 2 == 0) {
                noise
            } else {
                val parts = skeletons[random.nextInt(skeletons.size)].split(' ').toMutableList()
                repeat(random.nextInt(0, 4)) { parts.add(random.nextInt(parts.size + 1), words[random.nextInt(words.size)]) }
                if (random.nextInt(6) == 0) parts.removeAt(random.nextInt(parts.size))
                parts.joinToString(" ")
            }
            val hint = if (random.nextInt(8) == 0) EventType.entries[random.nextInt(EventType.entries.size)] else null
            val x = try {
                extractor.extract(text, at, hint)
            } catch (e: Throwable) {
                throw AssertionError("case $i threw on: $text", e)
            }
            if (x != null) {
                answers++
                assertPassesGuard(text, x)
            }
        }
        // The generator must actually reach the extractor's answers, or the property proves nothing.
        println("structural fuzz: $answers answers in 40,000 texts")
        assertTrue(answers > 2000, "only $answers answers in 40,000 texts")
    }

    // ------------------------------------------------------------------------------------- P96

    private fun LlmExtraction.told() = listOf(eventType.name, value("amount"), value("currency"), value("card_last4") ?: value("account_suffix"))

    private fun unread(vararg texts: String) = texts.forEach { assertNull(read(it), it) }

    @Test
    fun `cents with no digit before the point`() {
        val x = answered("USD .99 spent on Northwind Credit Card XX4321 at ACME STORE on 05-11-26. Avl limit INR 900.00")
        assertEquals(listOf("SPEND", "99", "USD", "4321"), x.told())
        assertEquals(".99" to "90000", x.raw("amount") to x.value("available_limit"))
        assertEquals("50", answered("Rs .50 debited from A/c XX5566 on 05-11-26.").value("amount"))
        assertEquals("99", answered("Txn USD .99 on Northwind Credit Card XX4321 at ACME STORE.").value("amount"))
        assertEquals("90", answered("Rs.50 debited from A/c XX5566. Avl bal Rs .90").value("available_balance"))
        assertEquals("5000", answered("Rs.50 debited from A/c XX5566.").value("amount"), "the point is the mark's")
        assertEquals("REFUND", answered("Your transaction of EUR .75 on Northwind Credit Card XX4321 at ACME STORE has been reversed.").told()[0])
        val nil = answered("Northwind Credit Card XX4321 statement is generated. Total amount due: INR .00 and Min amount due: INR .00 Payment due by 28/11/2026.")
        assertEquals(listOf("STATEMENT_GENERATED", "0", "0"), listOf(nil.eventType.name, nil.value("total_due"), nil.value("minimum_due")))
        unread(
            "Rs .500 debited from A/c XX5566.", "Rs .5 debited from A/c XX5566.", "Rs .50.25 debited from A/c XX5566.",
            // Fifty thousand rupees and more, or a date: no cents.
            "Rs .50 lakh credited to A/c XX5566.", "INR .50 crores credited to A/c XX5566.", "INR .05-11-26 debited from A/c XX5566.",
            "USD .99 spent on Northwind Credit Card XX4321 failed.", "USD .99 will be charged to your Northwind Credit Card XX4321.",
        )
    }

    @Test
    fun `a line of the account's book, by its sign`() {
        fun line(what: String, amount: String, rest: String = "") = "From NWBK: 03NOV26 $what 011-xxx***-778 $amount$rest Your available balance is USD 1,900.10"
        for ((text, told) in listOf(
            line("TT Payment to", "USD 640.25+") to listOf("PAYMENT_RECEIVED", "64025", "USD", "778"),
            line("Salary to", "USD 1,640.00+") to listOf("PAYMENT_RECEIVED", "164000", "USD", "778"),
            line("Internet Banking TT Payment from", "USD 640.25-") to listOf("SPEND", "64025", "USD", "778"),
            line("Online Money Transfer from", "USD 1.00-") to listOf("SPEND", "100", "USD", "778"),
            line("Reversal of Payment from", "USD 80.00+") to listOf("REFUND", "8000", "USD", "778"),
            // The card in the line is what paid.
            line("ATM Cash Withdrawal from", "USD 600.00-", " by Card Ending with 4321.") to listOf("SPEND", "60000", "USD", "4321"),
            line("Purchase from", "USD 80.00-", " by Card Ending with 4321.") to listOf("SPEND", "8000", "USD", "4321"),
        )) {
            val x = answered(text)
            assertEquals(told, x.told(), text)
            assertEquals("2026-11-03", x.value("txn_date"))
            assertNull(x.value("available_balance"), "dollars are no rupee balance")
            assertNull(x.value("merchant"), "who writes is not who was paid")
            assertEquals(FundingSource.BANK_ACCOUNT, x.fundingSource)
        }
        val rupees = answered("From NWBK: 03NOV26 Salary to 011-xxx***-778 INR 80.00+ Your available balance is INR 1,900.10")
        assertEquals(listOf(null, "190010"), listOf(rupees.value("currency"), rupees.value("available_balance")))
        assertEquals(Rail.ATM, answered(line("ATM Cash Withdrawal from", "USD 600.00-")).rail)
        unread(
            line("TT Payment to", "USD 5.00-"), line("TT Payment from", "USD 5.00+"), line("TT Payment from", "USD 5.00"), line("Reversal of Payment to", "USD 5.00+"),
            line("TT Payment to", "USD 5.00+", " is on hold."), line("TT Payment from", "USD 5.00-", " failed."), line("TT Payment from", "USD 5.00-", " is pending approval."),
            line("TT Payment from 011-xxx***-566 to", "USD 5.00-"), line("Request for payment from", "USD 5.00-", " received."),
        )
    }

    @Test
    fun `a card payment that was processed`() {
        val x = answered("Your Payment of USD 500.00 for card 5123XXXXXXXX4321 has been processed on 05/11/2026.")
        assertEquals(listOf("PAYMENT_RECEIVED", "50000", "USD", "4321"), x.told())
        assertEquals(FundingSource.CREDIT_CARD to "2026-11-05", x.fundingSource to x.value("txn_date"))
        assertEquals("PAYMENT_RECEIVED", answered("Your payment of Rs 500 towards your Northwind Credit Card ending with 4321 was successfully processed.").told()[0])
        unread(
            "Your payment of USD 500.00 for Card XX4321 will be processed on 05/11/2026.", "Your payment of USD 500.00 for Card XX4321 is being processed.",
            "Your payment of USD 500.00 for Card XX4321 was not processed.", "Your payment of USD 500.00 for Card XX4321 could not be processed.",
            "Your payment of USD 500.00 at ACME STORE for card XX4321 has been processed.", "Your payment of USD 500.00 for order XX4321 has been processed.",
            // A purchase, a card that has no bill, and what the bank of the account that paid writes.
            "Payment of Rs 500 to ACME CARDS on card XX4321 has been processed.", "Your payment of Rs 500 for debit card XX4321 has been processed.",
            "Payment of Rs 500 for your Tidewater credit card XX4321 has been processed from A/c XX5566.",
            "Your payment of USD 500.00 for gift card XX4321 has been processed.", "Your payment of USD 500.00 for A/c XX4321 has been processed.",
            // It names no card or account the money left.
            "Your payment instructions of USD 500.00 to ACME POWER for consumer number 12345 has been processed on 05/11/2026.",
        )
    }

    @Test
    fun `an amount a shop gave back to the card, with the dues after it`() {
        val dues = " Current Total Amount Due is INR 0 and Min Amount Due INR 0 due on 28-11-26."
        val x = answered("An amount of INR 500 received on your Northwind Credit Card ending 4321 from ACME STORE on 05-11-26.$dues")
        assertEquals(listOf("REFUND", "50000", null, "4321"), x.told())
        assertEquals("ACME STORE" to "2026-11-05", x.value("merchant") to x.value("txn_date"))
        for (text in listOf(
            "An amount of INR 500 received on your Northwind Credit Card ending 4321.$dues",
            "An amount of INR 500 received on your Northwind Credit Card ending 4321 from NEFT on 05-11-26.$dues",
            "An amount of INR 500 received on your Northwind Credit Card ending 4321 from Tidewater Bank on 05-11-26.",
            "An amount of INR 500 received on your Northwind Credit Card ending 4321 from your A/c XX5566 on 05-11-26.",
            "Payment of INR 500 received on your Northwind Credit Card ending 4321 from ACME PAY on 05-11-26.",
            // A payment app hands on what the user paid; read as a refund it would take a whole bill from the spending.
            "An amount of INR 500 received on your Northwind Credit Card ending 4321 from ACME PAY on 05-11-26.$dues",
            "An amount of INR 500 received on your Northwind Credit Card ending 4321 from ACMEPAY on 05-11-26.",
            "An amount of INR 500 received on your Northwind Credit Card ending 4321 from ACME BILLS on 05-11-26.",
        )) assertEquals(listOf("PAYMENT_RECEIVED", "50000", null, "4321"), answered(text).told(), text)
        unread(
            "An amount of INR 500 will be received on your Northwind Credit Card ending 4321 from ACME STORE in 3 days.",
            "INR 500 received from your Northwind Credit Card ending 4321 by ACME STORE.",
        )
    }

    @Test
    fun `statements that name the total in other ways`() {
        fun LlmExtraction.bill() = listOf(eventType.name, value("card_last4"), value("total_due"), value("minimum_due"), value("due_date"))
        assertEquals(
            listOf("STATEMENT_GENERATED", "4321", "240050", "10000", "2026-11-28"),
            answered("Statement for your Northwind Credit Card XX4321 of INR 2,400.50 has been generated with due date 28-11-26. View it at example.com & to view the fees & charges, visit example.com ; Minimum amount due is INR 100.").bill(),
        )
        assertEquals(
            listOf("STATEMENT_GENERATED", "4321", "240050", "12000", "2026-11-28"),
            answered("Northwind Credit Card XX4321 Statement: Total due amt: Rs.2,400.50 Min due amt: Rs.120.00 Due by:28-11-2026.").bill(),
        )
        unread(
            "Statement for your Northwind Loan A/c XX5566 of INR 500.00 has been generated with due date 28-11-26.",
            "Statement for your Northwind Credit Card XX4321 of INR 500.00 could not be generated with due date 28-11-26.",
            "Northwind Credit Card XX4321 Statement: Total due: Rs.500.00 Min due: Rs.25.00 Due by:28-11-2026. Pay Rs.500.00.",
        )
        assertEquals(EventType.DUE_REMINDER, answered("Payment of Rs 500.00 for your Credit Card XX4321 is due by 28-11-2026.").eventType)
    }

    @Test
    fun `a card the bank owes has nothing due, and the total is never read without its sign`() {
        for (total in listOf("Rs.-2,345.60", "-Rs.2,345.60", "INR Cr. 2,345.60", "Rs.2,345.60 Cr", "Rs. -2,345.60")) {
            val x = answered("Northwind Credit Card XX4321 Statement: Total due amt: $total Min due amt: Rs.0.00 Due by:Nil.")
            assertEquals(listOf("STATEMENT_GENERATED", "0", "0", null), listOf(x.eventType.name, x.value("total_due"), x.value("minimum_due"), x.value("due_date")), total)
            unread("Northwind Credit Card XX4321 Statement: Total due amt: $total Min due amt: Rs.10.00 Due by:Nil.", "Northwind Credit Card XX4321 Statement: Total due amt: $total.")
        }
    }

    @Test
    fun `a dash between total due and its figure is no sign, and a credit limit after it no credit`() {
        for (total in listOf(" - Rs 500.00", ":-Rs 500.00", ":- Rs 500.00", " Rs 500.00 Cr Limit Rs 9,000,")) for (min in listOf("0.00" to "0", "25.00" to "2500")) {
            val x = answered("Northwind Credit Card XX4321 Statement: Total Amount Due$total Min Amount Due Rs ${min.first} Due date 28-11-2026.")
            assertEquals(listOf("STATEMENT_GENERATED", "50000", min.second), listOf(x.eventType.name, x.value("total_due"), x.value("minimum_due")), total)
        }
    }

    @Test
    fun `a statement in another currency is a statement`() {
        val x = answered("Your statement of the card ending with 4321 dated 01Nov26 has been sent to you. The total amount due is USD 240.50. Minimum due is USD 100.00. Due date is 28Nov26")
        assertEquals(listOf("STATEMENT_GENERATED", "4321", "24050", null, "2026-11-28"), listOf(x.eventType.name, x.value("card_last4"), x.value("total_due"), x.value("minimum_due"), x.value("due_date")))
        val reminder = answered("Reminder: Credit Card XX4321 total amount due is USD 240.50. Due date is 28Nov26")
        assertEquals(EventType.DUE_REMINDER to null, reminder.eventType to reminder.value("total_due"))
    }

    @Test
    fun `four bare digits of the account the money left`() {
        val x = answered("UPI Mandate: Sent Rs.199.00 from Northwind Bank A/c 5566 To ACME STREAM 05/11/26 Ref 612345678901 Not You? Call 18000000002")
        assertEquals(listOf("SPEND", "19900", null, "5566"), x.told())
        assertEquals(Rail.UPI to "612345678901", x.rail to x.value("upi_ref"))
        unread(
            "UPI Mandate: Rs.199.00 will be sent from Northwind Bank A/c 5566 To ACME STREAM 05/11/26", "Rs.199 to be sent from Northwind Bank A/c XX5566 to ACME STREAM.",
            "Sent Rs.199.00 to TEST USER A/c 5566 on 05/11/26", "Sent Rs.199.00 from Northwind Bank A/c 5566 123 4567.", "Sent Rs.199.00 from Northwind Bank A/c 5566 to ACME STREAM failed.",
            "Sent Rs.199.00 from Northwind Bank A/c 55667 to ACME STREAM.",
        )
    }

    @Test
    fun `acc before a masked ending is an account, elsewhere a name`() {
        val x = answered("Your Northwind Acc XXXXXX5566 is credited for INR 500.00 on 05-11-26 from TEST USER. UPI Ref No 612345678901")
        assertEquals(listOf("PAYMENT_RECEIVED", "50000", null, "5566"), x.told())
        assertEquals("5566", answered("Rs.500 debited from Acc No. XX5566 on 05-11-26.").value("account_suffix"))
        val shop = answered("Rs.500 spent at ACC LTD on Northwind Credit Card XX4321.")
        assertEquals(FundingSource.CREDIT_CARD to "ACC LTD", shop.fundingSource to shop.value("merchant"))
    }

    @Test
    fun `a refund that names the transaction it is for`() {
        for (text in listOf(
            "Refund for your transaction of Rs 500 at ACME STORE has been credited to your Card XX4321 on 05-11-26.",
            "Refund for your failed transaction of Rs 500 at ACME STORE was credited to your Card XX4321.",
        )) assertEquals(listOf("REFUND", "50000", null, "4321"), answered(text).told(), text)
        unread(
            "Refund for your transaction of Rs 500 at ACME STORE will be credited to your Card XX4321.", "Refund for your transaction of Rs 500 credited to your Card XX4321 within 7 days.",
            "Refund for your transaction of Rs 500 at ACME STORE has been initiated to your Card XX4321.", "Refund request for your transaction of Rs 500 on Card XX4321 received.",
            "Refund for your transaction of Rs 500 on Card XX4321 is not credited.", "Refund for your transaction of Rs 500 on Card XX4321 has been credited to your ACME wallet.",
            "If eligible, refund for your transaction of Rs 500 is credited to your Card XX4321.",
        )
    }

    @Test
    fun `odd input gives null and no exception`() {
        for (text in listOf("", " ", ".", "Rs.", "₹", "XX", "ending", "a".repeat(5000), "Rs.50 spent on credit card XX4321. ".repeat(100), "\uD83D", "9".repeat(400))) {
            assertNull(read(text), text.take(30))
        }
    }

    @Test
    fun `the same text gives the same answer, with no state between calls`() {
        for (text in samples) {
            val first = read(text)
            read("Rs.999 debited from A/c XX778 to Sample Person.")
            assertEquals(first, read(text), text)
        }
    }
}
