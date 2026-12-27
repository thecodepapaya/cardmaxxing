package dev.thecodepapaya.cardmaxxing.core.parsing.pipeline

import dev.thecodepapaya.cardmaxxing.core.model.EventId
import dev.thecodepapaya.cardmaxxing.core.model.EventSource
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentId
import dev.thecodepapaya.cardmaxxing.core.model.Paise
import dev.thecodepapaya.cardmaxxing.core.model.PaymentReceived
import dev.thecodepapaya.cardmaxxing.core.model.PaymentStep
import dev.thecodepapaya.cardmaxxing.core.model.Rail
import java.time.Instant
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** Invented bank, endings and amounts only. */
class PaymentStepsTest {
    private val payment = PaymentReceived(
        EventId("p"), InstrumentId("card-1"), Instant.parse("2026-12-15T06:30:00Z"), EventSource.Manual, Paise(250_000), Rail.OTHER, null,
    )

    private fun step(body: String) = (PaymentSteps.marked(payment, body) as PaymentReceived).step

    @Test
    fun `the wording says which message of the two it is`() {
        assertEquals(PaymentStep.RECEIVED, step("PAYMENT OF Rs. 2500.00 RECEIVED TOWARDS YOUR CREDIT CARD ENDING WITH 4321"))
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
}
