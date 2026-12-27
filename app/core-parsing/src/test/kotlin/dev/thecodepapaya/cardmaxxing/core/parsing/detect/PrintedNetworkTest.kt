package dev.thecodepapaya.cardmaxxing.core.parsing.detect

import dev.thecodepapaya.cardmaxxing.core.model.catalog.Network
import dev.thecodepapaya.cardmaxxing.core.parsing.bundledWording
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/** Messages are invented. */
class PrintedNetworkTest {
    private fun of(body: String) = PrintedNetwork.of(body, "4321", bundledWording.lexicon)

    @Test
    fun `a network that runs into the card's digits is stated`() {
        val cases = mapOf(
            "Rs 640.50 spent on Tidewater RuPay Credit Card XX4321 at ACME STORE." to Network.RUPAY,
            "Rs 640.50 spent on your VISA card ending 4321 at ACME STORE." to Network.VISA,
            "Tidewater Mastercard Platinum Debit Card XX4321 used for Rs 10.00." to Network.MASTERCARD,
            "Tidewater Master Card XX4321 used for Rs 10.00." to Network.MASTERCARD,
            "Rs 10.00 spent on American Express card XX4321." to Network.AMEX,
            "Rs 10.00 spent on Diners Club Credit Card XX4321." to Network.DINERS,
            "Rs 10.00 spent at ACME, using Visa Card No. XX4321." to Network.VISA,
            "Rs 10.00 spent on RuPay card ending with 4321 at ACME STORE." to Network.RUPAY,
        )
        for ((body, network) in cases) assertEquals(network, of(body), body)
    }

    @Test
    fun `a shop's name, another card or two networks state nothing`() {
        for (body in listOf(
            "Rs 640.50 spent on Tidewater Credit Card XX4321 at VISA CAFE.",
            "Rs 640.50 spent at VISA CAFE on Tidewater Credit Card XX4321.",
            "Visa card XX9999 was replaced by Tidewater Credit Card XX4321.",
            "RuPay Credit Card XX4321 and Visa Credit Card XX4321 are linked.",
            "Rs 640.50 spent on Express Credit Card XX4321.",
            "Pay with Visa. Your card XX4321 is ready.",
            "Your parcel is on its way.",
            "Rs 500.00 paid to VISA with card XX4321.",
            "Rs 500.00 paid at VISA Card XX4321.",
            "Rs 500.00 spent at RUPAY, Credit Card XX4321.",
            "Get rewards on RuPay: Credit Card XX4321 is eligible.",
            "Your Visa/Mastercard credit card XX4321 is ready.",
            "Your Visa or RuPay credit card XX4321 is ready.",
            "Rs 500.00 sent to RAVI MASTER on Credit Card XX4321.",
            "Rs 500.00 paid to MASTER, Card XX4321.",
        )) assertNull(of(body), body)
    }
}
