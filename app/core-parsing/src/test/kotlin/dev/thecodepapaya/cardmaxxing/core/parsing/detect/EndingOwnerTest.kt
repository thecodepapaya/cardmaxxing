package dev.thecodepapaya.cardmaxxing.core.parsing.detect

import dev.thecodepapaya.cardmaxxing.core.model.EventType
import dev.thecodepapaya.cardmaxxing.core.model.FundingSource
import dev.thecodepapaya.cardmaxxing.core.model.Paise
import dev.thecodepapaya.cardmaxxing.core.parsing.bundledWording
import dev.thecodepapaya.cardmaxxing.core.ports.EndingProof
import dev.thecodepapaya.cardmaxxing.core.ports.EndingProof.OTHERS
import dev.thecodepapaya.cardmaxxing.core.ports.EndingProof.OWN
import dev.thecodepapaya.cardmaxxing.core.ports.EndingProof.UNPROVEN
import dev.thecodepapaya.cardmaxxing.core.ports.FieldExtraction
import dev.thecodepapaya.cardmaxxing.core.ports.ParsedFields
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** What a message proves about the account it prints (phone-data-model.md 8.7, "Founding an account", P103). Every bank and message is invented. */
class EndingOwnerTest {
    private val banks = BankNames(
        listOf(
            KnownBank("tidewater", "Tidewater", "Tidewater Bank Limited", emptyList()),
            KnownBank("northwind", "Northwind Bank", "Northwind Bank Limited", emptyList()),
            KnownBank("corner", "CNB", "Corner Bank of India", emptyList()),
            KnownBank("tidewater-card", "Tidewater Card", "Tidewater Card", emptyList()),
            KnownBank("harbour", "Harbour Bank", "Harbour Bank", emptyList()),
            KnownBank("harbour-overseas", "HOB", "Harbour Overseas Bank", emptyList()),
            // The bank-sender list has short names only.
            KnownBank("maple", "MNB", "MNB", emptyList()),
            KnownBank("unity", "Foxtail Bank", "Foxtail Bank", emptyList()),
        ),
    )

    private fun proof(text: String, type: EventType, ending: String = "7314", issuer: String = "tidewater", card: Boolean = false): EndingProof =
        bundledWording.endingOwner.of(text, read(type, ending, card), issuer, banks)

    private fun read(type: EventType, ending: String, card: Boolean) = FieldExtraction(
        null, null, type, null, if (card) FundingSource.CREDIT_CARD else FundingSource.BANK_ACCOUNT,
        ParsedFields(amount = Paise(50_000), cardLast4 = ending.takeIf { card }, accountSuffix = ending.takeUnless { card }),
    )

    private fun check(expected: EndingProof, type: EventType, vararg texts: String) =
        assertEquals(texts.associateWith { expected }, texts.associateWith { proof(it, type) })

    private val out = EventType.SPEND
    private val into = EventType.PAYMENT_RECEIVED

    @Test
    fun `the shapes that made a stranger's account the user's prove nothing, or the opposite`() {
        check(
            UNPROVEN, into,
            "INR 500.00 credited to A/c No XX7314 on 20-12-26 through NEFT with UTR NWBKN52026122012345678 by TEST USER",
            "NEFT of Rs 500.00 has been credited to account XX7314 on 20-12-26.",
            "Rs 500.00 has been credited to A/c XX7314 by RTGS on 20-12-26.",
        )
        check(OTHERS, into, "Rs 500.00 credited to Northwind Bank A/c XX7314 on 20-12-26 through IMPS.")
        check(
            OTHERS, out,
            "Your transaction of Rs 500.00 to A/c XX7314 is successful.",
            "transaction of Rs 500.00 to A/c XX7314 is successful",
            "Rs 500.00 debited for credit to A/c XX7314 on 20-12-26.",
            "The mandate txn of Rs 500.00 from Northwind Bank A/c XX7314 is successful.",
        )
    }

    @Test
    fun `each way a bank tells of the user's own account proves it`() {
        check(
            OWN, into,
            "Your A/c XX7314 is credited with Rs 500.00 on 20-12-26.",
            "Rs 500.00 credited to your account XX7314 on 20-12-26.",
            "Rs 500.00 credited to your Tidewater Bank A/c XX7314 on 20-12-26.",
            "A/c XX7314 is credited with Rs 500.00 on 20-12-26 by TEST USER.",
            "A/c XX7314 has been credited with Rs 500.00 on 20-12-26.",
            "Dear Customer, A/c XX7314 credited by Rs 500.00 on 20-12-26.",
            "Rs 500.00 credited to A/c XX7314 on 20-12-26 by NEFT. Avl Bal Rs 2,400.00.",
            "Rs 500.00 credited to A/c XX7314. Avl Bal in A/c XX7314 as on 20-Dec-26 is Rs 2,400.00.",
            "Salary to A/c XX7314 AED 500.00 credited. Your available balance is AED 2,400.00",
        )
        check(
            OWN, out,
            "Rs 500.00 debited from A/c XX7314 on 20-12-26 to VPA shop@bank.",
            "Sent Rs 500.00 from Tidewater Bank A/c XX7314 to TEST USER.",
            "A/c XX7314 debited by 500.00 on 20-12-26 trf to TEST USER.",
            "Rs 500.00 is debited from A/c XX7314 for NEFT to TEST USER.",
            "INR 500.00 is paid from Tidewater account XXXXXX7314 to ACME STORE on 20-12-26.",
            "A/c XX7314 has a debit by NACH of Rs 500.00 on 20-12-26.",
        )
        check(OWN, EventType.BALANCE_UPDATE, "Avl Bal in A/c XX7314 as on 20-Dec-26 is Rs 2,400.00.", "A/c XX7314: Avl Bal Rs 2,400.00.")
    }

    @Test
    fun `a balance printed beside a payment is not the payee's`() {
        check(OTHERS, out, "Rs 500.00 sent to A/c XX7314 on 20-12-26. Avl Bal Rs 2,400.00.")
        assertEquals(UNPROVEN, proof("Rs 500.00 debited. Rs 500.00 credited to A/c XX7314. Avl Bal Rs 2,400.00.", into))
        assertEquals(UNPROVEN, proof("Rs 500.00 debited on 20-12-26. A/c XX7314 credited.", into), "a credit after a debit is where the money went")
    }

    @Test
    fun `another bank named beside the ending beats the header, whichever way the money went`() {
        check(
            OTHERS, out,
            "Rs 500.00 debited from Northwind Bank A/c XX7314 on 20-12-26.",
            "Rs 500.00 debited from your Northwind Bank Savings A/c XX7314 on 20-12-26.",
            "Rs 500.00 debited from Northwind A/c XX7314 on 20-12-26.",
            "Rs 500.00 debited from CNB A/c XX7314 on 20-12-26.",
            "Rs 500.00 debited from Corner Bank of India A/c XX7314 on 20-12-26.",
        )
        check(
            OTHERS, into,
            "Rs 500.00 credited to your Northwind Bank A/c XX7314 on 20-12-26.",
            "A/c XX7314 of Northwind Bank is credited with Rs 500.00.",
            "A/c XX7314 (Northwind Bank) is credited with Rs 500.00.",
        )
        // At the bank itself the same words are its own.
        assertEquals(OWN, proof("Rs 500.00 debited from Northwind Bank A/c XX7314 on 20-12-26.", out, issuer = "northwind"))
        // Where the money was taken out, and whose message it is, are no bank of the account's.
        check(OWN, out, "Rs 500.00 debited from A/c XX7314 at Northwind Bank ATM.", "Tidewater Bank: Rs 500.00 debited from A/c XX7314.")
    }

    @Test
    fun `a bank the phone does not know takes the proof away, and ordinary words are no bank`() {
        check(UNPROVEN, out, "Rs 500.00 debited from Foxglove Bank A/c XX7314 on 20-12-26.")
        check(OWN, out, "Rs 500.00 debited from your savings bank A/c XX7314.", "Rs 500.00 debited from your linked bank account XX7314.")
        // Nobody knows which bank an unlisted sender is.
        assertEquals(OWN, proof("Rs 500.00 debited from Northwind Bank A/c XX7314.", out, issuer = "sender:NWBKZZ"))
    }

    @Test
    fun `a card is proved by all its bank tells of it, but not by a credit to it alone`() {
        fun card(text: String, type: EventType, issuer: String = "tidewater") = proof(text, type, "4321", issuer, card = true)
        assertEquals(OWN, card("Rs 500.00 spent on Card XX4321 at ACME STORE.", out))
        assertEquals(OWN, card("Rs 500.00 charged to Card XX4321 at ACME STORE.", out))
        assertEquals(OWN, card("Payment of Rs 500.00 received towards Credit Card XX4321.", into))
        assertEquals(OWN, card("Refund of Rs 500.00 credited to Card XX4321.", EventType.REFUND))
        assertEquals(OWN, card("Rs 500.00 credited to your Credit Card XX4321.", into))
        assertEquals(UNPROVEN, card("Rs 500.00 credited to Credit Card XX4321 through IMPS.", into))
        assertEquals(OWN, card("Payment of Rs 500.00 has been credited to Tidewater Bank Credit Card XX4321.", into))
        assertEquals(UNPROVEN, card("Rs 500.00 credited to your Northwind Bank Credit Card XX4321.", into))
        assertEquals(OTHERS, card("transaction of Rs 500.00 to Credit Card XX4321 is successful", out))
        assertEquals(OWN, card("Rs 500.00 credited to your Tidewater Credit Card XX4321.", into, "tidewater-card"), "a name within the sender's own is no other bank")
    }

    @Test
    fun `a credit that names the sender's own bank, or the payer's UPI address, is the user's`() {
        check(
            OWN, into,
            "Rs.500.00 credited to Tidewater Bank A/c XX7314 on 20-12-26 from VPA test@upi (UPI 612345678901)",
            "RS 500.00 CREDITED TO TIDEWATER A/C XX7314 ON 20-12-26 BY NEFT FROM TEST USER.",
            "Rs.500.00 credited to a/c *7314 on 20/12/2026 by a/c linked to VPA test.user-2@upi (UPI Ref no 612345678901).",
            "Rs 500.00 credited to A/c XX7314 via UPI from test@upi on 20-12-26.",
            "INR 500.00 credited A/c no. XX7314 20-12-26, 10:00:00 IST UPI/P2A/612345678901/TEST USER",
            "A/c XX7314 has received Rs 500.00 on 20-12-26.",
            "Transaction alert! A/c XX7314 is credited with Rs 500.00.",
        )
        // Unless the message tells of a payment the user made.
        check(
            UNPROVEN, into,
            "Rs 500.00 debited. Rs 500.00 credited to Tidewater Bank A/c XX7314.",
            "Transfer of Rs 500.00 is successful. Rs 500.00 credited to Tidewater Bank A/c XX7314.",
            "Rs 500.00 credited to Tidewater Bank A/c XX7314 and debited from A/c XX5521.",
            "Txn of Rs 500.00 credited to A/c XX7314 from VPA test@upi.",
            "Rs 500.00 credited to A/c XX7314 from your VPA test@upi.",
            "Rs 500.00 debited, credited A/c XX7314.",
            "Fund transfer of Rs 500.00 to TEST USER is successful. A/c XX7314 is credited.",
        )
    }

    @Test
    fun `what paid is the user's, whatever else the message says`() {
        check(
            OWN, out,
            "Rs.500.00 debited A/cXX7314 and credited to TEST USER via UPI Ref No 612345678901 on 20Dec26.",
            "ACME STORE has received Rs 500.00 from your A/c 7314 via NEFT on 20-Dec-2026.",
            "Rs 500.00 debited to A/c XX7314 on 20-12-26 towards ACME POWER bill.",
            "Rs 500.00 charged to A/c XX7314 for cheque return.",
        )
        assertEquals(OWN, proof("Charges of Rs 59.00 debited to A/c XX7314 on 20-12-26.", EventType.FEE_CHARGED))
        check(
            OTHERS, out,
            "NEFT txn of Rs 500.00 successful. TEST USER A/c XX7314 credited on 20-12-26.",
            "Rs 500.00 debited from your account. A/c XX7314 is credited on 20-12-26.",
        )
    }

    @Test
    fun `a balance beside the sender's account is still the user's`() {
        check(
            OWN, into,
            "An amount of INR 500.00 has been credited to XXXX7314 on 20/12/2026 towards RTGS by Sender TEST USER, Sender A/c XXXX0001, UTR NWBKR52026122012345678, Total Avail. Bal INR 2,400.00",
            "TT Payment to 011-xxx***-7314 USD 500.00+ on 20-12-26. Your available balance is USD 2,400.00",
            "INR 500.00 credited via UPI to A/c 7314 -Ref:612345678901 on 20-12-26 from TEST USER. Avl Bal is INR 2,400.00.",
        )
        check(UNPROVEN, into, "Rs 500.00 credited to A/c XX7314 from A/c XX5521. Avl Bal Rs 2,400.00.")
    }

    @Test
    fun `no reading of a payee's alert, whoever made it, proves the account`() {
        val texts = listOf(
            "Rs 500.00 credited to A/c XX7314 NWBK0000123 on 20-12-26 through NEFT.",
            "Your transfer of Rs 500.00 is successful. Rs 500.00 credited to Tidewater Bank A/c XX7314 on 20-12-26.",
            "Fund transfer of Rs 500.00 to TEST USER is successful. A/c XX7314 is credited on 20-12-26.",
            "Your request to transfer Rs 500.00 to A/c XX7314 is processed and amount credited.",
            "IMPS of Rs 500.00 to A/c XX7314, IFSC NWBK0000123 is successful. Avl Bal Rs 2,400.00",
            "Beneficiary TEST USER A/c XX7314 credited with Rs 500.00 on 20-12-26.",
            "Rs 500.00 credited to Tidewater Bank A/c XX7314 of TEST USER on 20-12-26.",
            "Rs 500.00 credited to Foxglove Bank A/c XX7314 on 20-12-26 through IMPS. Avl Bal Rs 2,400.00",
            "Rs 500.00 sent to TEST USER (A/c XX7314) on 20-12-26.",
            "You have sent Rs 500.00 to account XX7314 on 20-12-26.",
        ).flatMap { listOf(it, it.uppercase(), it.lowercase()) }
        for (type in listOf(out, into)) assertEquals(emptyList<String>(), texts.filter { proof(it, type) == OWN }, "$type")
    }

    @Test
    fun `a bank is told from one whose name is like it, and from a shop or a person`() {
        fun at(issuer: String, name: String) = proof("Rs 500.00 debited from $name A/c XX7314 on 20-12-26.", out, issuer = issuer)
        assertEquals(OTHERS, at("harbour-overseas", "Harbour Bank"), "another bank, though each word is in the sender's name")
        assertEquals(OWN, at("harbour-overseas", "Harbour Overseas Bank"))
        assertEquals(OWN, at("harbour-overseas", "HOB"))
        assertEquals(OWN, at("maple", "Maple National Bank"), "listed by its initials only")
        assertEquals(OTHERS, at("tidewater", "Northwind Bank of India"))
        assertEquals(OWN, proof("Rs 500.00 debited from A/c XX7314 (Foxtail Motors).", out))
        assertEquals(OTHERS, proof("Rs 500.00 debited from A/c XX7314 (Foxtail).", out))
        assertEquals(OWN, proof("Rs 500.00 paid to Northwind Stores from A/c XX7314.", out))
    }

    @Test
    fun `the user can be asked about a printed account only, and not about one at a bank the phone does not know`() {
        fun asked(text: String, card: Boolean = false) = bundledWording.endingOwner.toAskAbout(text, read(into, "7314", card), "tidewater", banks)
        assertEquals("7314", asked("Rs 500.00 credited to A/c XX7314 by NEFT on 20-12-26."))
        assertEquals("7314", asked("Rs 500.00 credited to Tidewater Bank A/c XX7314 by NEFT on 20-12-26."))
        assertEquals(null, asked("Rs 500.00 credited to Harbourmist Bank A/c XX7314 by NEFT on 20-12-26."))
        assertEquals(null, asked("Rs 500.00 credited to A/c XX9999 by NEFT on 20-12-26."))
        assertEquals(null, asked("Rs 500.00 credited to Card XX7314 on 20-12-26.", card = true))
    }

    @Test
    fun `an ending the message does not print proves nothing`() = check(UNPROVEN, out, "Rs 500.00 debited from your A/c XX9999.")
}
