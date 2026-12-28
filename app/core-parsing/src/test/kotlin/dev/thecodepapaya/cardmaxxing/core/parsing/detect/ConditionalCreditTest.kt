package dev.thecodepapaya.cardmaxxing.core.parsing.detect

import dev.thecodepapaya.cardmaxxing.core.model.EventType
import dev.thecodepapaya.cardmaxxing.core.parsing.bundledWording
import java.time.Instant
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** Money back or in that is only told under a condition is no event, and one that has come is (phone-data-model.md 8.5). All messages are invented. */
class ConditionalCreditTest {
    private val w = bundledWording
    private val at = Instant.parse("2026-11-05T09:00:00Z")

    private fun wallet(text: String) = w.walletReader.read(text, at, listOf("harbour pay"))

    private val conditional = listOf(
        // The condition after the verb.
        "Rs 500 will be credited back to your Card XX4082 if the order is cancelled",
        "Rs 500.00 credited back to Card XX4082 if the order is cancelled",
        "Rs 500 credited to your Card XX4082 if the order was cancelled.",
        "Rs 500 is refunded to your A/c XX5566 in case the booking is not confirmed.",
        "Rs 500 is refunded to your A/c XX5566 in case of cancellation.",
        "Rs 500 refunded to Card XX4082 when the order is cancelled.",
        "Rs 500 refunded to Card XX4082 once the return is picked up.",
        "Rs 500 credited to A/c XX5566 unless the booking is confirmed.",
        "Rs 500 gets credited back to Card XX4082 on cancellation.",
        "Rs 500 credited to Card XX4082 if you cancel the order, T&C apply.",
        "Refund of Rs 500 credited to your Card XX4082 if the item is returned.",
        "Rs 500 credited back to Card XX4082 if not delivered by 05-11-26.",
        "Rs 500 refunded to Card XX4082 if the order is cancelled. Call 18000000002 for help.",
        "Rs 500 will be refunded to Card XX4082 on cancellation of your order.",
        "Rs 500 is refunded to Card XX4082 on cancellation of your order.",
        "On cancellation of your order, Rs 500 is refunded to Card XX4082.",
        "Rs.500 is refunded to Card XX4082 on cancellation of your order.",
        "Rs 500 is refunded to Card XX4082 if you cancel your order.",
        "Rs 500 is refunded to Card XX4082 when you cancel your order.",
        "Rs 500 refunded to Card XX4082 if the order is cancelled, T&C apply, call 18000000002.",
        "Rs 500 credited to Card XX4082 in 3 days, if the order is cancelled.",
        "Rs 500 credited to Card XX4082 subject to approval.",
        "Rs 500 refunded to Card XX4082 only after approval.",
        "Rs 50 credited to Card XX4082 if you spend Rs 1000 by 07-11-26.",
        "Rs 500 would have been refunded to Card XX4082 if you cancelled.",
        // The condition before it.
        "If refunded, Rs 1,200 will be credited to your card ending 4082 in 5-7 days",
        "If the order is cancelled, Rs 500 is credited to your Card XX4082.",
        "If your order is cancelled Rs 500 credited to Card XX4082.",
        "In case of cancellation, Rs 300 will be refunded to source",
        "In case of cancellation, Rs 300 refunded to Card XX4082.",
        "Once the order is cancelled, Rs 500 is refunded to Card XX4082.",
        "On cancellation, Rs 500 is refunded to Card XX4082.",
        "In the event of cancellation, Rs 500 is refunded to Card XX4082.",
        "Should the order be cancelled, Rs 500 is refunded to Card XX4082.",
        "If cancelled, Rs 500 would be refunded to Card XX4082.",
        "Rs 500 should be credited to Card XX4082 in 3 days.",
        "Dear Customer, if the item is returned, Rs 500 is refunded to Card XX4082.",
        "Rs 500 refunded to Card XX4082 if the order is cancelled by you.",
        "Rs 500 received in A/c XX5566 whenever a booking is cancelled.",
        "Refund for your transaction of Rs 500 is credited to Card XX4082 if approved.",
        "If Rs 500 was debited from A/c XX5566, it is credited back in 3 days.",
        // Beside something else.
        "Your payment of Rs 500 failed. If debited, Rs 500 is credited back to A/c XX5566 in 3 days.",
        "Txn of Rs 500 on Card XX4082 declined. If debited, the amount is credited back in 3 days.",
        "Order value is Rs 500. Amount is refunded to your A/c XX5566 if the booking is not confirmed.",
        "Order value is Rs 500. Amount will be refunded to your A/c XX5566 if the booking is not confirmed.",
        "If your refund of Rs 500 has been credited to Card XX4082 by mistake, call us.",
        "Amount will be refunded to your account if the booking is not confirmed",
    )

    @Test
    fun `a refund told under a condition is no event, from any sender`() = assertEquals(
        emptyList<String>(),
        conditional.flatMap { sms ->
            listOfNotNull(
                "detector: $sms".takeIf { w.detector.detect("NWBANK", sms).likelyEvent },
                "extractor: $sms".takeIf { w.structural.extract(sms, at, null) != null },
                "gate: $sms".takeIf { w.admissionGate.admits(sms) },
                "learned: $sms".takeIf { w.admissionGate.admitsFromLearned(sms) },
            )
        },
    )

    private val made = listOf(
        "Refund of Rs 500 credited to your Card XX4082. If not received in 3 days contact us" to EventType.REFUND,
        "Refund of Rs 500 credited to your Card XX4082, if not received in 3 days contact us" to EventType.REFUND,
        "Rs 500 credited back to Card XX4082 as the order was cancelled" to EventType.REFUND,
        "Rs 500 credited back to Card XX4082 when the order was cancelled" to EventType.REFUND,
        "Rs 500 refunded to your A/c XX5566. In case of queries call 18000000002" to EventType.REFUND,
        "Rs 500 refunded to your A/c XX5566, in case of queries call 18000000002" to EventType.REFUND,
        "Your order was cancelled and Rs 500 has been refunded to Card XX4082" to EventType.REFUND,
        "Rs 500 has been credited back to Card XX4082 on cancellation of your order." to EventType.REFUND,
        "Rs 500 refunded to Card XX4082 on 05-11-26 on cancellation of your order." to EventType.REFUND,
        "Once your return was picked up, Rs 500 has been refunded to Card XX4082." to EventType.REFUND,
        "Rs 500 refunded to Card XX4082 after adjusting dues, if any." to EventType.REFUND,
        "Rs 500 credited to A/c XX5566 only once." to EventType.PAYMENT_RECEIVED,
        "Rs 1,200 credited to A/c XX5566 by NEFT, if not received by you report it" to EventType.PAYMENT_RECEIVED,
        "Rs 500 refunded to Card XX4082, once credited it reflects in your statement; if not reflected contact us" to EventType.REFUND,
        "Rs 500 credited back to Card XX4082 (Ref 600112345678) if the shop asks." to EventType.REFUND,
        "In case you missed it, Rs 500 has been refunded to Card XX4082." to EventType.REFUND,
        "Rs 500 credited to A/c XX5566 on 05-11-26, if not done by you call 18000000002" to EventType.PAYMENT_RECEIVED,
        "Rs 500 credited to A/c XX5566 on 05-11-26 if you did not request this" to EventType.PAYMENT_RECEIVED,
        "Rs 500 credited to A/c XX5566 by NEFT. If you have any questions, please visit a branch." to EventType.PAYMENT_RECEIVED,
        "Rs 500 credited to A/c XX5566 from ONCE STORE" to EventType.PAYMENT_RECEIVED,
        "Rs 500 refunded to Card XX4082 on cancellation of your order." to EventType.REFUND,
        "Rs 500 credited back to your Card XX4082 upon cancellation of order 1234 at ACME STORE." to EventType.REFUND,
        "On cancellation of your order, Rs 500 refunded to Card XX4082." to EventType.REFUND,
        "We have refunded Rs 500 to Card XX4082 on cancellation of your order." to EventType.REFUND,
        "Refund for your transaction of Rs 500 has been credited to Card XX4082 on cancellation of your order." to EventType.REFUND,
        "Rs 500 refunded to Card XX4082 when you cancelled the order." to EventType.REFUND,
        "Rs 500 refunded to Card XX4082, if not credited in 5 days raise a ticket." to EventType.REFUND,
        "Rs 500 refunded to Card XX4082, once processed it will show in your next statement." to EventType.REFUND,
        "Rs 500 refunded to Card XX4082 and will show when you next log in." to EventType.REFUND,
        "Rs 500 refunded to Card XX4082, if you did not cancel the order call us." to EventType.REFUND,
        "Rs 500 refunded to Card XX4082. Balance Rs 200 will be refunded in 3 days." to EventType.REFUND,
        "Your A/c XX5566 is credited with Rs 500 on cancellation of ticket 1234." to EventType.PAYMENT_RECEIVED,
        "Rs 500 credited to A/c XX5566, check your balance when you next log in." to EventType.PAYMENT_RECEIVED,
        "Rs 500 credited to A/c XX5566 if this credit is not known to you, inform the bank." to EventType.PAYMENT_RECEIVED,
        "Rs 500 credited to A/c XX5566 when your FD matured." to EventType.PAYMENT_RECEIVED,
        "Interest of Rs 500 credited to A/c XX5566, update your PAN if not linked." to EventType.PAYMENT_RECEIVED,
        "Cashback of Rs 50 credited to A/c XX5566, earn more when you spend." to EventType.PAYMENT_RECEIVED,
        "Salary of Rs 50000 credited to A/c XX5566, manage it when you like in the app." to EventType.PAYMENT_RECEIVED,
        "Rs 500 credited to A/c XX5566-IF CREATIONS-Ref 600112345678" to EventType.PAYMENT_RECEIVED,
        "Payment of Rs 5000 received on Card XX4082, once the payment is confirmed your card will be unblocked." to EventType.PAYMENT_RECEIVED,
        "Rs 500 credited to A/c XX5566. Rs 200 will be credited once you spend Rs 1000." to EventType.PAYMENT_RECEIVED,
        "Rs 500 debited from A/c XX5566 at ACME STORE. If txn fails amount will be refunded in 3 days." to EventType.SPEND,
        "Rs 500 debited from A/c XX5566 at ACME STORE, if txn fails amount will be refunded in 3 days." to EventType.SPEND,
        "Rs 500 spent on Card XX4082 at ACME STORE. Rs 500 is credited back to Card XX4082 if the order is cancelled." to EventType.SPEND,
        "Rs 500 spent on Card XX4082 at ACME STORE. Amount is credited back if the order is cancelled." to EventType.SPEND,
        "Rs 500 debited from A/c XX5566 at ACME STORE, if not done by you call 18000000002" to EventType.SPEND,
    )

    @Test
    fun `a refund that has come is read, whatever the message says beside it`() = assertEquals(
        emptyList<String>(),
        made.flatMap { (sms, type) ->
            val seen = w.detector.detect("NWBANK", sms)
            listOfNotNull(
                "detector: $sms".takeIf { !seen.likelyEvent },
                "extractor: $sms".takeIf { w.structural.extract(sms, at, seen.type)?.eventType != type },
                "gate: $sms".takeIf { !w.admissionGate.admits(sms) },
            )
        },
    )

    @Test
    fun `a wallet's refund under a condition is no event`() = assertEquals(
        emptyList<String>(),
        (listOf(
            "Rs 500 refunded to Harbour Pay if the order is cancelled",
            "Rs 500 refunded to Harbour Pay in case of cancellation",
            "Rs 500 credited back to Harbour Pay if undelivered",
            "Rs 500 credited to Harbour Pay if not delivered",
            "Rs 500 added to Harbour Pay in case the order is returned",
            "Rs 500 is refunded to Harbour Pay on cancellation",
            "In case of cancellation, Rs 500 refunded to Harbour Pay",
            "If refunded, Rs 500 will be credited to Harbour Pay",
        ).map { it to null } + listOf(
            "Rs 500 refunded to Harbour Pay, if not received contact us" to EventType.REFUND,
            "Rs 500 refunded to Harbour Pay on cancellation of your order" to EventType.REFUND,
            "Rs 500 refunded to Harbour Pay as the order was cancelled" to EventType.REFUND,
            "Rs 500 refunded to Harbour Pay. In case of queries call us" to EventType.REFUND,
            "Your order was cancelled and Rs 500 has been refunded to Harbour Pay" to EventType.REFUND,
            "Rs 500 added to Harbour Pay, in case of queries call us" to EventType.PAYMENT_RECEIVED,
        )).filter { (text, type) -> wallet(text)?.eventType != type }.map { it.first },
    )
}
