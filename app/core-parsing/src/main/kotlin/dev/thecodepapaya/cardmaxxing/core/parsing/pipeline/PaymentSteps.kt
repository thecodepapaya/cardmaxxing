package dev.thecodepapaya.cardmaxxing.core.parsing.pipeline

import dev.thecodepapaya.cardmaxxing.core.model.Event
import dev.thecodepapaya.cardmaxxing.core.model.PaymentReceived
import dev.thecodepapaya.cardmaxxing.core.model.PaymentStep
import dev.thecodepapaya.cardmaxxing.core.model.Spend
import dev.thecodepapaya.cardmaxxing.core.parsing.detect.Lexicon
import dev.thecodepapaya.cardmaxxing.core.parsing.rules.WordList
import dev.thecodepapaya.cardmaxxing.core.parsing.rules.Wording

/**
 * Reads from the wording which of a bank's two messages about one payment this is: of a card payment, received or credited (P92);
 * of a transfer, the one that says it reached somebody (P96); of a wallet's payment, the one that confirms the order. phone-data-model.md 8.2.
 */
class PaymentSteps(wording: Wording) {
    private val rules = wording.rules
    private val lexicon = wording.lexicon
    private val ownWording = wording.ownWording
    private val paymentSide = wording.paymentSide

    private val PAYMENT = Regex("""\bpayment\b""", RegexOption.IGNORE_CASE)
    private val RECEIVED = Regex("""\b${rules.any(WordList.STEP_RECEIVED)}\b""", RegexOption.IGNORE_CASE)
    private val PROCESSED = Regex("""\b${rules.any(WordList.STEP_TAKEN_IN)}\b""", RegexOption.IGNORE_CASE)
    private val CREDITED = Regex("""\b${rules.any(WordList.STEP_CREDITED)}\b""", RegexOption.IGNORE_CASE)

    /** Money back is told as "credited" too, and is a payment of its own. */
    private val MONEY_BACK = Regex("""\b(?:refund|cash[\s-]?back|revers)""", RegexOption.IGNORE_CASE)

    private val ORDER_CONFIRMED = Regex("""\border\b[^.!?]{0,40}\b${rules.any(WordList.ORDER_CONFIRMED)}\b""")

    /** [event] with what its message, [body] in canonical form, says of itself when that leaves no doubt; else [event] itself. */
    fun marked(event: Event, body: String, onWallet: Boolean = false): Event = when (event) {
        is PaymentReceived -> event.copy(step = of(body))
        is Spend -> {
            val again = if (onWallet) ORDER_CONFIRMED.containsMatchIn(Lexicon.fold(body)) else confirmsTransfer(body)
            if (again) event.copy(confirmsDebit = true) else event
        }
        else -> event
    }

    private fun confirmsTransfer(body: String): Boolean {
        val t = ownWording.of(body)
        return lexicon.sentences(t).any { paymentSide.isOwnTransfer(t, it) }
    }

    private fun of(body: String): PaymentStep? {
        if (PAYMENT !in body || MONEY_BACK in body) return null
        // "Your payment of Rs 500 for Card XX4321 has been processed": what a bank says when it took it in.
        val received = RECEIVED in body || (PROCESSED in body && CREDITED !in body)
        return if (received == CREDITED in body) null else if (received) PaymentStep.RECEIVED else PaymentStep.CREDITED
    }
}
