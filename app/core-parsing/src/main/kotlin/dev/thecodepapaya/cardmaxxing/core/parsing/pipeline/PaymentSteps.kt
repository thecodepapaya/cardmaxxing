package dev.thecodepapaya.cardmaxxing.core.parsing.pipeline

import dev.thecodepapaya.cardmaxxing.core.model.Event
import dev.thecodepapaya.cardmaxxing.core.model.PaymentReceived
import dev.thecodepapaya.cardmaxxing.core.model.PaymentStep

/** Reads from the wording which of the two messages about one card payment this is (P92, phone-data-model.md 8.2). */
internal object PaymentSteps {
    private val PAYMENT = Regex("""\bpayment\b""", RegexOption.IGNORE_CASE)
    private val RECEIVED = Regex("""\breceived\b""", RegexOption.IGNORE_CASE)
    private val CREDITED = Regex("""\bcredited\b""", RegexOption.IGNORE_CASE)

    /** Money back is told as "credited" too, and is a payment of its own. */
    private val MONEY_BACK = Regex("""\b(?:refund|cash[\s-]?back|revers)""", RegexOption.IGNORE_CASE)

    /** [event] with its step, when it is a payment received and [body] leaves no doubt; else [event] itself. */
    fun marked(event: Event, body: String): Event = if (event is PaymentReceived) event.copy(step = of(body)) else event

    private fun of(body: String): PaymentStep? {
        if (PAYMENT !in body || MONEY_BACK in body) return null
        val received = RECEIVED in body
        return if (received == CREDITED in body) null else if (received) PaymentStep.RECEIVED else PaymentStep.CREDITED
    }
}
