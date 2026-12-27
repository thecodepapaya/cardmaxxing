package dev.thecodepapaya.cardmaxxing.core.parsing.detect

import dev.thecodepapaya.cardmaxxing.core.model.EventType
import dev.thecodepapaya.cardmaxxing.core.parsing.bundledWording
import dev.thecodepapaya.cardmaxxing.core.parsing.structural.RuleStructuralExtractor
import dev.thecodepapaya.cardmaxxing.core.parsing.template.LiteralExtractionGuard
import dev.thecodepapaya.cardmaxxing.core.ports.GuardVerdict
import dev.thecodepapaya.cardmaxxing.core.ports.LlmExtraction
import dev.thecodepapaya.cardmaxxing.core.ports.LlmField
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource
import java.time.Instant

/** Figures with no currency mark (D118, phone-data-model.md 8.8). Every message is invented. */
class UnmarkedRupeesTest {
    private val at = Instant.parse("2026-11-05T09:06:00Z")

    private fun found(text: String): List<String> = Lexicon.fold(text).let { t -> bundledWording.lexicon.unmarked.of(t).map { t.substring(it.number) } }

    @ParameterizedTest
    @CsvSource(
        delimiter = '|',
        value = [
            "A/C X5566 debited by 500.0 on date 05Nov26 trf to TEST USER | 500.0",
            "A/c XX5566 is debited for 1,234.56 on 05-11-26 | 1,234.56",
            "A/c XX5566 has been debited with 2,400. | 2,400",
            "A/c XX5566 credited by 500 from TEST USER | 500",
            "A/c XX5566 credited with 7,00,000.00 | 7,00,000.00",
            "500 debited from A/c XX5566 | 500",
            "Alert: 500.00 has been credited to A/c XX5566 | 500.00",
            "Dear Customer, 2,400 withdrawn from A/c XX5566 | 2,400",
            "You have spent 125 at ACME STORE | 125",
            "You paid 125 to ACME STORE | 125",
            "You sent 125 to TEST USER | 125",
            "You received 125 from TEST USER | 125",
            "Cash withdrawn 2,400 at ATM | 2,400",
            "A/c XX5566: Bal 2,400.00 | 2,400.00",
            "Avl Bal: 2,400 | 2,400",
            "Your available balance is 98,765.43 . | 98,765.43",
            "Avl Lmt 7,00,000.00. Not you? | 7,00,000.00",
            "Available limit is 2,400/- | 2,400",
            "A/c XX5566 debited by 2 on 05-11-26 | 2",
            "A/c XX5566 debited by 500/- on 05-11-26 | 500",
            "A/c XX5566 debited for 2026.50 on 05-11-26 | 2026.50",
            "A/c XX5566: you have successfully paid 125 to ACME STORE | 125",
            "Sent 125 from A/c XX5566 to 9000000001@upi | 125",
            "A/c XX5566 debited by 500 on 05-11-26. Not you? Try 18000000002 | 500",
        ],
    )
    fun `rupees where the place is certain`(text: String, number: String) {
        assertEquals(listOf(number), found(text), text)
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "5566 is your OTP for a payment at ACME STORE",
            "Your OTP sent 5566 for login",
            "A/c XX5566 debited by 3 EMIs",
            "A/c XX5566 credited by 12-12-26",
            "A/c XX5566 credited by 12/12/26",
            "A/c XX5566 debited by 09:05 today",
            "A/c XX5566 debited by NEFT 1234567890",
            "A/c XX5566 debited by 1234567890 on 05-11-26",
            "A/c XX5566 credited by 12 Dec",
            "Your request will be paid for 5 days",
            "Bal 5 days",
            "Data balance is 9.99 GB",
            "Your points balance is 500",
            "Reward points: Bal 500",
            "Card XX4321 credited with 500 points",
            "Card XX4321 credited with 500 miles",
            "A/c XX5566 credited with 7% interest",
            "A/c XX5566 credited with 7.5 % interest",
            "Paid from A/c 5566 to card 4321",
            "debited from A/c 5566",
            "Statement of 2026 is ready",
            "SMS BLOCK 4321 to 9000000001",
            "Ref 600112345678",
            "A/c XX5566: complaint received 1234 on 05-11-26",
            "A/c XX5566: cheque paid 1234 on 05-11-26",
            "Library card XX4321: books received 2 on 05-11-26",
            "Gym card XX4321: visits added 5 on 05-11-26",
            "Your card XX4321 sent 560001 on 05-11-26",
            "We have sent 3 on 05-11-26",
            "Card XX4321 withdrawn 2 times",
            "You paid 2 instalments",
            "You received 5 stars",
            "You spent 20 minutes",
            "You received 2 in 24 hours",
            "txn of 1 in 5 is free",
            "txn of 9876543210 failed",
            "A/c XX5566 debited for 2026",
            "A/c XX5566 debited at 1430",
            "A/c 12345 credited",
            "Card XX4321 limit is 3 txns",
            "Avl Bal 2,400.00 (Dr)",
            "A/c XX5566 debited by 1,000,00 on 05-11-26",
            // The decimal mark or the grouping is unclear.
            "A/c XX5566 debited by 1.234 on 05-11-26",
            "A/c XX5566 debited by 1,23 on 05-11-26",
            "A/c XX5566 debited by 12.3456 on 05-11-26",
            "Avl Bal 1.234",
            "Avl Bal 1,23",
            "Avl Bal -500",
        ],
    )
    fun `no rupees elsewhere`(text: String) {
        assertEquals(emptyList<String>(), found(text), text)
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "A/c XX5566 debited by 500.00 on 05-11-26. Limit USD 2,400",
            "A/c XX5566 debited by 500.00 on 05-11-26. AED account",
            "A/c XX5566 debited by 500.00 for a card in dollars. Bal 2,400",
            "USD 25 spent on card XX4321. Avl Bal 2,400.00",
            "A/c XX5566 debited by 500.00. € rates have changed",
            "A/c XX5566 debited by RM 500. Bal 2,400",
            "A/c XX5566 debited by ₩ 500. Bal 2,400",
            "A/c XX5566 debited by 500 for TRY 250",
            "A/c XX5566 debited by 500 in Swiss francs. Bal 2,400",
        ],
    )
    fun `none in a message that names another currency`(text: String) {
        assertEquals(emptyList<String>(), found(text), text)
    }

    @Test
    fun `an amount with a mark is the amount, and nothing else beside it is`() {
        assertEquals(emptyList<String>(), found("Rs.500 spent on card XX4321. Bill paid 125 on 05-11-26"))
        assertEquals(listOf("2,400"), found("Rs.500 spent on card XX4321. Avl Lmt 2,400"))
        assertEquals(listOf("500"), found("A/c XX5566 debited by 500 on 05-11-26. Avl Bal Rs.2,400"))
        val marked = "Rs.500 debited from A/c XX5566 on 05-11-26. Avl Bal Rs.2,400"
        assertEquals(bundledWording.lexicon.figures(Lexicon.fold(marked)), bundledWording.lexicon.unmarked.figures(Lexicon.fold(marked)))
    }

    @Test
    fun `a code inside a word is no currency`() {
        assertEquals(listOf("500"), found("A/c XX5566 debited by 500 on 05-11-26, used at ACME STORE"))
    }

    @Test
    fun `an unknown sender needs a mark, a learned one does not`() {
        val gate = StructuralAdmissionGate(bundledWording)
        val alert = "A/c XX5566 debited by 500.0 on 05-11-26."
        assertFalse(gate.admits(alert))
        assertTrue(gate.admitsFromLearned(alert))
        assertTrue(gate.admits("A/c XX5566 debited by Rs.500 on 05-11-26. Avl Bal 2,400"))
        assertFalse(gate.admits("Gym card XX4321: you received 5 on 05-11-26."), "a count reads like an amount")
    }

    @Test
    fun `a balance in another currency is told apart from a payment in one`() {
        assertTrue(bundledWording.lexicon.unmarked.statesForeignBalance(Lexicon.fold("AED 25.00 spent on card XX4321. Avl limit AED 2,400.00")))
        assertTrue(bundledWording.lexicon.unmarked.statesForeignBalance(Lexicon.fold("Your available balance is AED 2,400.00")))
        assertFalse(bundledWording.lexicon.unmarked.statesForeignBalance(Lexicon.fold("AED 25.00 spent on card XX4321. Avl limit Rs.2,400.00")))
        assertFalse(bundledWording.lexicon.unmarked.statesForeignBalance(Lexicon.fold("Avl Bal 2,400.00")))
    }

    @Test
    fun `the extractor reads both roles in one message`() {
        val x = RuleStructuralExtractor(bundledWording).extract("Your A/c XX5566 is credited with 2,400.00 on 05-11-26. Your available Bal is 98,765.43 .", at, null)!!
        assertEquals(EventType.PAYMENT_RECEIVED, x.eventType)
        assertEquals("240000", x.fields.single { it.name == "amount" }.value)
        assertEquals("9876543", x.fields.single { it.name == "available_balance" }.value)
        assertNull(RuleStructuralExtractor(bundledWording).extract("A/c XX5566 debited by 3 EMIs on 05-11-26.", at, null))
    }

    private fun claim(text: String, vararg fields: Pair<String, String>): GuardVerdict {
        val model = RuleStructuralExtractor(bundledWording).extract("Rs.1 debited from A/c XX5566", at, null)!!
        val suffix = model.fields.single { it.name == "account_suffix" }
        val claimed = fields.map { (name, raw) -> LlmField(name, raw, raw.filter { it in '0'..'9' } + if ('.' in raw) "" else "00") }
        return LiteralExtractionGuard(bundledWording.lexicon).check(text, at, LlmExtraction(EventType.SPEND, model.rail, model.fundingSource, claimed + suffix))
    }

    @Test
    fun `the guard holds the model to the same places`() {
        val text = "A/c XX5566 debited by 500 on 05-11-26 at counter 125. Bal 2,400"
        val read = claim(text, "amount" to "500", "available_balance" to "2,400") as GuardVerdict.Accepted
        assertEquals(50000L, read.extraction.fields.amount?.value)
        assertEquals(240000L, read.extraction.fields.availableBalance?.value)
        assertEquals("amount", (claim(text, "amount" to "125") as GuardVerdict.Rejected).field)
        val dropped = claim(text, "amount" to "500", "available_balance" to "125") as GuardVerdict.Accepted
        assertNull(dropped.extraction.fields.availableBalance)
        assertTrue(claim("A/c XX5566: purchase, Rupees 500, on 05-11-26", "amount" to "500") is GuardVerdict.Accepted, "a mark the rules do not know")
    }
}
