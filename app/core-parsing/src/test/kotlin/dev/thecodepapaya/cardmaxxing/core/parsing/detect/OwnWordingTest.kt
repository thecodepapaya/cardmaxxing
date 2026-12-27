package dev.thecodepapaya.cardmaxxing.core.parsing.detect

import dev.thecodepapaya.cardmaxxing.core.parsing.bundledWording
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** A party's name decides nothing (phone-data-model.md 8.5, "Names"). Invented names only. */
class OwnWordingTest {
    private fun own(text: String) = bundledWording.ownWording.of(text)

    @Test
    fun `a deciding word inside a name is hidden, and nothing else moves`() {
        for (word in listOf("POINTS", "FEE", "EMI", "INTEREST", "VOUCHER", "WIN", "Points", "Fee")) {
            for (cue in listOf("at", "to", "towards")) {
                val sms = "Rs.500 debited from A/c XX5566 $cue $word BAZAAR on 05-Nov-26"
                val folded = Lexicon.fold(sms)
                val got = own(sms)
                assertEquals(folded.length, got.length, sms)
                assertFalse(Regex("\\b${word.lowercase()}\\b").containsMatchIn(got), got)
                assertEquals(folded.replace(word.lowercase(), "z".repeat(word.length)), got, sms)
            }
        }
    }

    @Test
    fun `an outcome is hidden only as the first word of a longer name`() {
        assertFalse("declined" in own("Rs.500 spent on Credit Card XX4321 at DECLINED CAFE on 05-Nov-26"))
        for (sms in listOf(
            "Txn of Rs.500 on credit card XX4321 at ACME STORE declined.",
            "Txn of Rs.500 on credit card XX4321 at ACME STORE DECLINED",
            "Txn of Rs.500 on credit card XX4321 at ACME STORE Declined due to Insufficient Funds",
            "TXN OF RS 500 ON CREDIT CARD XX4321 AT ACME STORE DECLINED INVALID PIN",
            "Txn of Rs.500 on credit card XX4321 at DECLINED CAFE declined.",
        )) assertTrue("declined" in own(sms), sms)
    }

    @Test
    fun `what the message says of itself stays`() {
        for (sms in listOf(
            "Late payment fee of Rs.125 charged on credit card XX4321.",
            "Txn of Rs.2,400 on credit card XX4321 converted to EMI.",
            "Rs.500 debited from A/c XX5566 towards ANNUAL FEE on 05-Nov-26",
            "Rs.2,400 debited from A/c XX5566 for HOME LOAN EMI",
            "You earned 50 points on credit card XX4321. Apply now for more.",
            "Txn of Rs.500 from A/c XX5566 not done DUE TO INSUFFICIENT FUNDS.",
        )) assertEquals(Lexicon.fold(sms), own(sms), sms)
    }

    @Test
    fun `any text gives one of the same length`() {
        for (sms in listOf("", " ", "at", "at ", "to FEE", "at DECLINED", "09:05:07 ", "₹500 at ÉMI ŞTORE", "at at at to to")) {
            assertEquals(Lexicon.fold(sms).length, own(sms).length, sms)
        }
    }
}
