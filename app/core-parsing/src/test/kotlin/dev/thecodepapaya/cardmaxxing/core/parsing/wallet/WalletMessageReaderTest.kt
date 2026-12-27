package dev.thecodepapaya.cardmaxxing.core.parsing.wallet

import dev.thecodepapaya.cardmaxxing.core.model.EventType
import dev.thecodepapaya.cardmaxxing.core.parsing.bundledWording
import dev.thecodepapaya.cardmaxxing.core.parsing.template.Normalization
import dev.thecodepapaya.cardmaxxing.core.ports.FieldExtraction
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

/** Every wallet, shop and message here is invented. */
class WalletMessageReaderTest {
    private val at = Instant.parse("2026-08-05T09:00:00Z")

    private fun read(body: String): FieldExtraction? =
        WalletMessageReader(bundledWording).read(Normalization.canonicalText(body), at, listOf("harbour pay", "orchard money"))

    private fun check(body: String, type: EventType, paise: Long?, balance: Long? = null, merchant: String? = null, promotional: Boolean = false): FieldExtraction {
        val x = read(body)
        assertNotNull(x, body)
        assertEquals(type, x!!.eventType, body)
        assertEquals(paise, x.fields.amount?.value, body)
        assertEquals(balance, x.fields.availableBalance?.value, body)
        assertEquals(merchant, x.fields.merchant, body)
        assertEquals(promotional, x.promotional, body)
        return x
    }

    @Test
    fun `paid from or using the wallet is a spend`() {
        val spend = EventType.SPEND
        check("Payment of Rs 120.50 using Harbour Pay balance is successful at KITE CAFE. Updated balance is Rs 79.50. If not you? Call 1800 - SMS via X", spend, 12050, 7950, "KITE CAFE")
        check("Payment of Rs 40 using Harbour Pay balance successful at merchant. Updated balance is Rs 39.50.", spend, 4000, 3950)
        check("Payment of Rs. 300 from Orchard Money Balance is successful. Updated balance: Rs. 12.00. Contact us for help", spend, 30000, 1200)
        check("Rs 1,250 paid to Acme Books using Orchard Money on 04-08-2026 at 18:20. Ref no 77A1290", spend, 125000, merchant = "Acme Books").fields.run {
            assertEquals(LocalDate.of(2026, 8, 4), txnDate)
            assertEquals(LocalTime.of(18, 20), txnTime)
            assertEquals("77A1290", txnRef)
        }
        check("INR 99 debited from your Harbour Pay wallet. Bal: INR 1", spend, 9900, 100)
        check("Your Harbour Pay has been debited by Rs 75. Available balance in your Harbour Pay wallet is Rs. 25", spend, 7500, 2500)
        check("You have spent ₹60 at Fee Bazaar via Orchard Money. UPI Ref 700000000001", spend, 6000, merchant = "Fee Bazaar").fields.run { assertEquals("700000000001", upiRef) }
    }

    @Test
    fun `an order that says what the wallet paid is a spend`() {
        check("Your order of Rs 349 is confirmed, paid using Harbour Pay", EventType.SPEND, 34900)
        check("Order placed. Rs 349 paid via Harbour Pay at KITE CAFE", EventType.SPEND, 34900, merchant = "KITE CAFE")
    }

    @Test
    fun `a balance of zero is a balance`() {
        check("Rs 60 paid using Orchard Money. Updated balance is Rs 0", EventType.SPEND, 6000, 0)
    }

    @Test
    fun `added by the user is a payment received`() {
        val received = EventType.PAYMENT_RECEIVED
        check("Rs 500 added to your Orchard Money wallet from Card XX1234. Updated balance is Rs 612", received, 50000, 61200)
        check("Rs. 200 loaded to Harbour Pay successfully.", received, 20000)
        check("Gift card of Rs 1,000 added to Harbour Pay. Valid till 5 Aug 2027.", received, 100000).fields.run { assertEquals(LocalDate.of(2027, 8, 5), validUntil) }
        check("You have added Rs 500 to Orchard Money. This balance expires on 29 Aug 2026", received, 50000)
        check("Rs 500 added to Orchard Money via UPI. Get 5% cashback on your next order!", received, 50000)
        check("Your Orchard Money is credited with Rs 80. Ref 12345", received, 8000)
        check("Rs 500 from your Card XX1234 has been added to Harbour Pay", received, 50000)
    }

    @Test
    fun `what the provider gives is promotional`() {
        val received = EventType.PAYMENT_RECEIVED
        check("Rs. 75 added to Orchard Money (on mobile ending with **1234). This balance expires on 29 Aug 2026.\nView balance: https://x.example/a", received, 7500, promotional = true)
            .fields.run { assertEquals(LocalDate.of(2026, 8, 29), validUntil) }
        check("Cashback of Rs 20 has been credited to your Harbour Pay balance.", received, 2000, promotional = true)
        check("Rs 30 promotional credit added to Orchard Money, valid till 01-09-2026", received, 3000, promotional = true)
        check("Rs 30 added to Orchard Money. Expires in 7 days", received, 3000, promotional = true)
        check("Cashback received! Rs 50 added to your Harbour Pay", received, 5000, promotional = true)
    }

    @Test
    fun `the last day is only this credit's`() {
        assertNull(read("Rs 30 has been added to Orchard Money. Use code KITE, offer valid till 01-09-2026")?.fields?.validUntil)
        check("Rs 30 has been added to Orchard Money. Rs 10 expires on 01-09-2026", EventType.PAYMENT_RECEIVED, 3000).fields.run { assertNull(validUntil) }
    }

    @Test
    fun `money back is a refund`() {
        val refund = EventType.REFUND
        check("Refund of Rs 250 has been credited to your Orchard Money.", refund, 25000)
        check("Rs 250 refunded to Harbour Pay as your order was cancelled. Updated balance is Rs 300", refund, 25000, 30000)
        check("Refund for your failed payment of Rs 40 has been added to Harbour Pay", refund, 4000)
        check("Rs 90 from Kite Cafe reversed to your Harbour Pay wallet", refund, 9000, merchant = "Kite Cafe")
    }

    @Test
    fun `a balance alone is a balance update`() {
        check("Your Harbour Pay balance is Rs 412.75.", EventType.BALANCE_UPDATE, null, 41275)
        check("Available balance in your Orchard Money wallet: INR 1,000", EventType.BALANCE_UPDATE, null, 100000)
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "482910 is your OTP to pay Rs 500 using Harbour Pay",
            "Get Rs 100 added to your Harbour Pay on your next order",
            "Win Rs 500 credited to Orchard Money",
            "Rs 100 cashback will be credited to your Harbour Pay",
            "Pay using Harbour Pay and get up to Rs 100 cashback",
            "Rs 100 can be added to Orchard Money. Use code KITE",
            "Payment of Rs 100 using Harbour Pay has failed",
            "Payment of Rs 100 using Harbour Pay was not successful",
            "Payment of Rs 100 using Harbour Pay is unsuccessful at KITE CAFE",
            "Rs 100 paid using Harbour Pay was declined",
            "Payment of Rs 100 from Orchard Money is pending",
            "Refund of Rs 100 to Harbour Pay initiated",
            "Refund of Rs 100 initiated. It will be credited to Orchard Money in 3 days",
            "Rs 100 refund to Orchard Money will be added within 24 hours",
            "Rs 100 in your Orchard Money expires soon",
            "Rs 100 of your Orchard Money expires on 29 Aug 2026",
            "Your order of Rs 100 paid using Harbour Pay has been delivered",
            "Your order is out for delivery. Rs 100 paid using Harbour Pay",
            // Offers and conditions that use a completed verb.
            "You have received Rs 50 cashback offer in Harbour Pay, shop now",
            "Rs 100 will be credited to Harbour Pay within 24 hours",
            "Add Rs 500 to Harbour Pay and win",
            "Rs 100 added to Harbour Pay is waiting for you! Order now",
            "Congrats! Rs 100 cashback credited to Harbour Pay on first order. T&C apply",
            "Rs 100 credited to Harbour Pay on orders above Rs 499",
            "Your friend received Rs 100 in Harbour Pay. Invite more",
            "Users who paid using Harbour Pay saved Rs 100",
            "Flat Rs 100 off on orders paid using Harbour Pay",
            "Rs 50 back on recharge paid through Harbour Pay",
            "Orders paid using Harbour Pay above Rs 299 ship free",
            "Rs 100 cashback on payment using Harbour Pay is successful for all users",
            "Rs 100 added to Harbour Pay after delivery of your order",
            "Please confirm Rs 100 paid using Harbour Pay",
            "Rs 5000 limit added to Harbour Pay",
            "Rs 100 off coupon credited to your Harbour Pay",
            "A debit card XX1234 has been added to Harbour Pay for Rs 1",
            // Reminders of a credit told before, and its end.
            "Your Harbour Pay balance is low",
            "Rs 150 in Harbour Pay expires tomorrow",
            "Rs 150 credited to Harbour Pay expires tomorrow",
            "Rs 150 credited to your Harbour Pay on 1 Aug 2026 expires tomorrow",
            "Reminder: Rs 150 added to your Harbour Pay is expiring on 7 Aug 2026. Use it now",
            "Rs 150 received in Harbour Pay has expired",
            "Rs 150 debited from Harbour Pay as it expired",
            // A load told as a payment: it did not come out of the wallet.
            "Payment of Rs 500 to Harbour Pay is successful",
            "Rs 100 paid using Harbour Pay Later",
            "Rs 100 paid using Harbour Pay UPI",
            "Rs 100 spent on your Harbour Pay Credit Card XX1234",
            "Rs 100 paid using Harbour Pay and Rs 200 by card",
            "Rs 100 paid using Harbour Pay and card XX1234",
            "Rs 100 credited to your A/c XX1234 from Harbour Pay",
            "Rs 100 credited to your account linked to Harbour Pay",
            "Rs 100 paid to Harbour Pay",
            "Harbour Pay is here. Rs 100 paid by you at KITE CAFE",
            "USD 10 paid using Harbour Pay",
            "$10 paid using Harbour Pay",
            "Rs 1,00 paid using Harbour Pay",
            "Rs 1.000 paid using Harbour Pay",
            "Rs 2 lakh added to Harbour Pay",
            "Rs 0 paid using Harbour Pay",
            "Rs 100 added to Harbour Pay if you pay today",
            "Did you know Rs 100 is added to Harbour Pay?",
            "Rs 100 added to Harbour Pay. Rs 50 added to Harbour Pay",
            "Keep a minimum balance of Rs 100 in Harbour Pay",
            "Your Harbour Pay balance is below Rs 100",
            "Rs 100 paid using Harbourside Pay",
            "Harbour Pay: your account was opened",
            "Rs 100 was not added to Harbour Pay",
            "Harbour Pay",
            "",
        ],
    )
    fun `nothing is read of anything else`(body: String) = assertNull(read(body), body)

    @Test
    fun `money in a wallet nobody lists is told by its own words`() {
        assertTrue(bundledWording.unlistedWallet.moved("Rs.500.00 deposited in your Harbour Coin wallet *****1234@kitebank on date 05/08/2026"))
        assertTrue(bundledWording.unlistedWallet.moved("Rs.500.00 withdrawn from your Harbour Coin wallet *****1234@kitebank on 05/08/2026"))
        assertTrue(bundledWording.unlistedWallet.moved("Your Harbour wallet *****1234 has been credited with Rs 50"))
        assertFalse(bundledWording.unlistedWallet.moved("Rs 500 debited from A/c XX1234 and added to your Harbour wallet"))
        assertFalse(bundledWording.unlistedWallet.moved("Rs 500 debited from your Tidewater Bank account and added to your Harbour wallet"))
        assertFalse(bundledWording.unlistedWallet.moved("Rs 500 spent on Card XX1234 at HARBOUR WALLET"))
        assertFalse(bundledWording.unlistedWallet.moved("Your Harbour wallet is ready. Rs 500 paid at KITE CAFE"))
    }
}
