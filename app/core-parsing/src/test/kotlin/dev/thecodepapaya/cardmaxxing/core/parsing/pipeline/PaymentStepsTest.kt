package dev.thecodepapaya.cardmaxxing.core.parsing.pipeline

import dev.thecodepapaya.cardmaxxing.core.model.EventId
import dev.thecodepapaya.cardmaxxing.core.model.EventSource
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentId
import dev.thecodepapaya.cardmaxxing.core.model.Paise
import dev.thecodepapaya.cardmaxxing.core.model.PaymentReceived
import dev.thecodepapaya.cardmaxxing.core.model.PaymentStep
import dev.thecodepapaya.cardmaxxing.core.model.Rail
import dev.thecodepapaya.cardmaxxing.core.model.Spend
import dev.thecodepapaya.cardmaxxing.core.parsing.bundledWording
import java.time.Instant
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** Invented bank, endings and amounts only. */
class PaymentStepsTest {
    private val payment = PaymentReceived(
        EventId("p"), InstrumentId("card-1"), Instant.parse("2026-12-15T06:30:00Z"), EventSource.Manual, Paise(250_000), Rail.OTHER, null,
    )

    private fun step(body: String) = (bundledWording.paymentSteps.marked(payment, body) as PaymentReceived).step

    @Test
    fun `the wording says which message of the two it is`() {
        assertEquals(PaymentStep.RECEIVED, step("PAYMENT OF Rs. 2500.00 RECEIVED TOWARDS YOUR CREDIT CARD ENDING WITH 4321"))
        assertEquals(PaymentStep.RECEIVED, step("Your payment of Rs 2500 for Card XX4321 has been processed"))
        assertEquals(PaymentStep.CREDITED, step("Payment of Rs 2500 was credited to your card ending 4321. Processed by TEST BILLS"))
        assertEquals(PaymentStep.CREDITED, step("Northwind Bank: online payment of Rs.2500 was credited to your card ending 4321"))
    }

    @Test
    fun `unclear wording and money back say nothing`() {
        assertEquals(null, step("Payment of Rs 2500 received; it will be credited to card 4321 in 2 days"))
        assertEquals(null, step("Rs 2500 credited to your card 4321 from ACME STORE"))
        assertEquals(null, step("Refund of your payment of Rs 2500 was credited to card 4321"))
        for (word in listOf("Cashback", "Cash back", "Cash-back")) assertEquals(null, step("$word on your payment: Rs 50 credited to card 4321"))
        assertEquals(null, step("Reversal: payment of Rs 2500 credited to card 4321"))
        assertEquals(null, step("Your payment of Rs 2500 was successful on card 4321"))
    }

    @Test
    fun `a debit that says the user's transfer reached somebody is marked, any other is not`() {
        val debit = Spend(
            EventId("s"), InstrumentId("acct-1"), Instant.parse("2026-12-15T06:30:00Z"), EventSource.Manual, Paise(50_000), Rail.BANK_TRANSFER, null, null, null, null, null,
        )
        fun confirms(body: String) = (bundledWording.paymentSteps.marked(debit, body) as Spend).confirmsDebit
        assertEquals(true, confirms("Your NEFT of Rs 500.00 from A/c XX5566 with UTR ZZTB00000012 has been credited to TEST USER on 05-11-26."))
        assertEquals(true, confirms("Dear Customer, your IMPS transaction of Rs 500.00 from A/c XX5566 has been credited to the A/c XX778 of TEST USER."))
        assertEquals(false, confirms("A/c XX5566 is debited with INR 500.00 on 05-11-26 with UTR ZZTB00000012 as NEFT to TDWT A/c XX778 TEST USER."))
        assertEquals(false, confirms("Your A/c XX5566 is debited for Rs 500.00 and A/c XX778 credited by IMPS."))
        assertEquals(false, confirms("Your transfer of Rs 500.00 from A/c XX5566 has been received."))
        fun onWallet(body: String, wallet: Boolean = true) = (bundledWording.paymentSteps.marked(debit, body, wallet) as Spend).confirmsDebit
        assertEquals(true, onWallet("Your order of Rs 349 is confirmed, paid using Harbour Pay"))
        assertEquals(false, onWallet("Payment of Rs 349 using Harbour Pay is successful at KITE CAFE"))
        assertEquals(false, onWallet("Your order of Rs 349 is confirmed, paid from A/c XX5566", wallet = false))
    }
}
