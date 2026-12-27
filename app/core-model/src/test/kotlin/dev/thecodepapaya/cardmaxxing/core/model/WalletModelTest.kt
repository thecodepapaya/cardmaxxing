package dev.thecodepapaya.cardmaxxing.core.model

import dev.thecodepapaya.cardmaxxing.core.model.serialization.CoreJson
import java.time.Instant
import java.time.LocalDate
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** A wallet is its provider's, has no digits and nothing a card has (phone-data-model.md section 3, P95). Invented names. */
class WalletModelTest {
    private val at = Instant.parse("2026-12-20T09:15:00Z")
    private val wallet = Instrument(
        InstrumentId("wallet:harbour-pay"), InstrumentKind.WALLET, "harbour-pay", "", null, null, at, null, null, null, false, providerName = "Harbour Pay",
    )

    private fun refused(make: () -> Instrument) {
        assertThrows(IllegalArgumentException::class.java) { make() }
    }

    @Test
    fun `a wallet is neither a card nor an account`() {
        assertTrue(wallet.isWallet)
        assertFalse(wallet.isCard)
        assertFalse(wallet.isAccount)
        assertEquals(wallet, CoreJson.decodeFromString(Instrument.serializer(), CoreJson.encodeToString(Instrument.serializer(), wallet)))
    }

    @Test
    fun `it has a provider and a name, and no digits, product or card details`() {
        refused { wallet.copy(last4 = "1234") }
        refused { wallet.copy(issuerId = null) }
        refused { wallet.copy(providerName = null) }
        refused { wallet.copy(providerName = " ") }
        refused { wallet.copy(productId = "some-card") }
        refused { wallet.copy(unlisted = true) }
        refused { wallet.copy(cardName = "Summit") }
        refused { wallet.copy(creditLimit = Paise(100)) }
    }

    @Test
    fun `only a wallet has no digits and a provider`() {
        for (kind in InstrumentKind.entries - InstrumentKind.WALLET) {
            refused { wallet.copy(kind = kind, providerName = null) }
            refused { wallet.copy(kind = kind, last4 = "1234") }
        }
    }

    @Test
    fun `where a card's money went is worked out each time and never written`() {
        val spend = Spend(EventId("e"), InstrumentId("c"), at, EventSource.Manual, Paise(100), Rail.CARD, null, null, null, null, null)
        val marked: Event = spend.copy(loadedTo = wallet.id)
        val json = CoreJson.encodeToString(Event.serializer(), marked)
        assertFalse("loaded" in json || wallet.id.value in json, json)
        assertEquals(spend, CoreJson.decodeFromString(Event.serializer(), json))
    }

    @Test
    fun `a credit's last day and origin are written`() {
        val credit: Event = PaymentReceived(EventId("e"), wallet.id, at, EventSource.Manual, Paise(100), Rail.OTHER, null, expiresOn = LocalDate.of(2027, 1, 3), promotional = true)
        assertEquals(credit, CoreJson.decodeFromString(Event.serializer(), CoreJson.encodeToString(Event.serializer(), credit)))
    }
}
