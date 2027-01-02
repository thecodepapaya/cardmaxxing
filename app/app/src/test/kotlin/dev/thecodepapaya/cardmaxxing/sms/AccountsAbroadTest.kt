package dev.thecodepapaya.cardmaxxing.sms

import dev.thecodepapaya.cardmaxxing.core.model.Abroad
import dev.thecodepapaya.cardmaxxing.core.model.AbroadBalance
import dev.thecodepapaya.cardmaxxing.core.model.BalanceKind
import dev.thecodepapaya.cardmaxxing.core.model.Event
import dev.thecodepapaya.cardmaxxing.core.model.EventId
import dev.thecodepapaya.cardmaxxing.core.model.EventSource
import dev.thecodepapaya.cardmaxxing.core.model.ForeignAmount
import dev.thecodepapaya.cardmaxxing.core.model.Instrument
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentId
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentKind
import dev.thecodepapaya.cardmaxxing.core.model.Paise
import dev.thecodepapaya.cardmaxxing.core.model.ParserVersion
import dev.thecodepapaya.cardmaxxing.core.model.Rail
import dev.thecodepapaya.cardmaxxing.core.model.RawSmsId
import dev.thecodepapaya.cardmaxxing.core.model.RupeeSource
import dev.thecodepapaya.cardmaxxing.core.model.Spend
import dev.thecodepapaya.cardmaxxing.core.ports.EventOrigin
import dev.thecodepapaya.cardmaxxing.pack.TestPacks
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Which cards and accounts are of another country (phone-data-model.md 8.7, P104). Banks, senders and endings are invented. */
class AccountsAbroadTest {
    private val t0 = Instant.parse("2026-05-01T06:00:00Z")
    private val messages = ArrayList<SenderText>()
    private val events = ArrayList<Event>()

    private fun on(kind: InstrumentKind, last4: String, issuer: String = "sender:CORALISAE") =
        Instrument(InstrumentId("$issuer/$kind/$last4"), kind, issuer, last4, null, null, t0, null, null, null, false)

    private val card = on(InstrumentKind.CREDIT_CARD, "4410")
    private val account = on(InstrumentKind.BANK_ACCOUNT, "204")

    /** A message of [sender] with a payment of [hundredths] [currency] on [i]. */
    private fun told(i: Instrument, body: String, currency: String = "AED", hundredths: Long = 1_000, sender: String = "CORALISAE", rupees: RupeeSource? = null) {
        val n = messages.size
        val at = t0.plusSeconds(n * 3600L)
        messages += SenderText(RawSmsId("m$n"), sender, at, body)
        val foreign = if (currency == "INR") null else ForeignAmount(hundredths, currency, rupees)
        events += Spend(EventId("sms:m$n:0"), i.id, at, EventSource.Sms(RawSmsId("m$n"), ParserVersion(1, 1)), Paise(hundredths), Rail.CARD, null, null, null, null, null, foreign = foreign)
    }

    private fun abroad(vararg instruments: Instrument): Map<InstrumentId, Abroad> {
        val origins = messages.associate { EventId("sms:${it.id.value}:0") to EventOrigin(it.senderKey, false, it.receivedAt) }
        return AccountsAbroad(instruments.toList(), events, origins::get).of(messages.shuffled(), TestPacks.wording.lexicon)
    }

    @Test
    fun `balances in another currency make it another country's, with the newest one`() {
        told(account, "Coralis: AED 10.00 debited from A/c XX204. Avl Bal AED 1,240.50")
        told(account, "Coralis: AED 10.00 debited from A/c XX204. Avl Bal: AED 1,230.50")
        assertEquals(Abroad("AED", "Coralis AE", AbroadBalance(BalanceKind.AVAILABLE_BALANCE, 123_050, t0.plusSeconds(3600))), abroad(account)[account.id])
    }

    @Test
    fun `a payment in rupees or a third currency does not change what the money is kept in`() {
        told(card, "AED 10.00 spent on Credit Card XX4410. Avl Limit AED 900.00")
        told(card, "USD 10.00 spent on Credit Card XX4410. Avl Limit AED 860.00", currency = "USD")
        told(card, "INR 500.00 spent on Credit Card XX4410. Avl Limit AED 840.00", currency = "INR")
        assertEquals(AbroadBalance(BalanceKind.AVAILABLE_CREDIT_LIMIT, 84_000, t0.plusSeconds(7200)), abroad(card)[card.id]?.balance)
    }

    @Test
    fun `an Indian card with spends abroad stays`() {
        repeat(5) { told(card, "USD 10.00 spent on Credit Card XX4410 at PIXEL", currency = "USD") }
        assertEquals("no balance says what it is kept in", emptyMap<InstrumentId, Abroad>(), abroad(card))
        told(card, "USD 10.00 spent on Credit Card XX4410. Avl Limit INR 84,000.00", currency = "USD")
        assertEquals(emptyMap<InstrumentId, Abroad>(), abroad(card))
    }

    @Test
    fun `an unknown bank that writes in rupees stays, marked or not`() {
        told(account, "Rs 10.00 debited from A/c XX204. Avl Bal Rs 500.00", currency = "INR")
        told(card, "Rs 10.00 spent on Card XX4410.", currency = "INR")
        assertEquals(emptyMap<InstrumentId, Abroad>(), abroad(account, card))
    }

    @Test
    fun `one balance in rupees outweighs the others`() {
        told(account, "AED 10.00 debited from A/c XX204. Avl Bal AED 1,240.50")
        told(account, "INR 10.00 debited from A/c XX204. Avl Bal INR 5,000.00", currency = "INR")
        assertEquals(emptyMap<InstrumentId, Abroad>(), abroad(account))
    }

    @Test
    fun `a balance with no currency mark is one in rupees`() {
        told(account, "AED 10.00 debited from A/c XX204. Avl Bal AED 1,240.50")
        told(account, "Rs 10.00 debited from A/c XX204. Avl Bal 5,000.00", currency = "INR")
        assertEquals(emptyMap<InstrumentId, Abroad>(), abroad(account))
    }

    @Test
    fun `an account whose messages say the rupees too is kept in rupees`() {
        told(account, "Rs 2,100.00 (USD 25.00) debited from A/c XX204.", currency = "USD", rupees = RupeeSource.STATED)
        assertEquals(emptyMap<InstrumentId, Abroad>(), abroad(account))
        // The phone's own estimate says nothing about the bank.
        events.clear()
        messages.clear()
        told(account, "AED 10.00 debited from A/c XX204.", rupees = RupeeSource.ESTIMATED)
        assertEquals(setOf(account.id), abroad(account).keys)
    }

    @Test
    fun `once rupees are seen nothing that comes later moves it again`() {
        told(account, "AED 10.00 debited from A/c XX204.")
        assertEquals(setOf(account.id), abroad(account).keys)
        told(account, "Rs 10.00 debited from A/c XX204. Avl Bal Rs 500.00", currency = "INR")
        repeat(3) {
            told(account, "AED 10.00 debited from A/c XX204. Avl Bal AED 1,240.50")
            assertEquals(emptyMap<InstrumentId, Abroad>(), abroad(account))
        }
    }

    @Test
    fun `a bank the phone knows is never asked about`() {
        val listed = account.copy(issuerId = "tidewater")
        told(listed, "AED 10.00 debited from A/c XX204. Avl Bal AED 1,240.50")
        assertEquals(emptyMap<InstrumentId, Abroad>(), abroad(listed))
        // And naming the bank ends it at once, before anything is worked out again.
        val away = account.copy(abroad = Abroad("AED", "Coralis AE"))
        assertEquals(true, away.isAbroad && away.leftOut)
        assertEquals(false, away.copy(issuerId = "tidewater").let { it.isAbroad || it.leftOut })
        assertEquals(false, away.copy(countsInSpend = true).leftOut)
        assertEquals(true, away.copy(countsInSpend = true, archived = true).leftOut)
    }

    @Test
    fun `with no balance an account goes by its amounts, and a card by its bank's balances`() {
        told(account, "AED 10.00 debited from A/c XX204.")
        told(card, "AED 10.00 spent on Card XX4410.")
        assertEquals("the card alone says nothing", setOf(account.id), abroad(account, card).keys)
        told(account, "AED 10.00 debited from A/c XX204. Avl Bal AED 1,240.50")
        assertEquals(setOf(account.id, card.id), abroad(account, card).keys)
        assertNull(abroad(account, card).getValue(card.id).balance)
        told(card, "INR 10.00 spent on Card XX4410.", currency = "INR")
        assertEquals("rupees on it, and nothing says what it is kept in", setOf(account.id), abroad(account, card).keys)
    }

    @Test
    fun `an account in two currencies and no balance stays`() {
        told(account, "AED 10.00 debited from A/c XX204.")
        told(account, "USD 10.00 debited from A/c XX204.", currency = "USD")
        assertEquals(emptyMap<InstrumentId, Abroad>(), abroad(account))
    }

    @Test
    fun `another sender's message says nothing about it`() {
        told(account, "AED 10.00 debited from A/c XX204. Avl Bal AED 1,240.50", sender = "SOMESHOP")
        assertEquals(emptyMap<InstrumentId, Abroad>(), abroad(account))
    }

    @Test
    fun `a balance is not taken from a message about two endings, nor the whole limit as what is left`() {
        told(account, "AED 10.00 transferred from A/c XX204 to A/c XX778. Avl Bal AED 1,240.50")
        told(card, "AED 10.00 spent on Credit Card XX4410. Credit Limit AED 9,000.00")
        val found = abroad(account, card)
        assertEquals(setOf(account.id, card.id), found.keys)
        assertEquals(listOf(null, null), found.values.map { it.balance })
    }

    @Test
    fun `the name is words its messages print that spell the sender`() {
        fun name(sender: String, vararg bodies: String) = AccountsAbroad.name(sender, "AED", bodies.toList())
        assertEquals("Coralis AE", name("CORALISAE", "Dear customer, Coralis Card XX1"))
        assertEquals("CORALIS AE", name("CORALISAE", "CORALIS: paid", "CORALIS: paid", "Coralis app"))
        assertEquals("Harbour Bank", name("HARBOURBANK", "Thank you, Harbour Bank"))
        assertEquals("Coralis", name("CORALISALERT", "Call Coralis now"))
        assertEquals("no such word", "CORALISAE", name("CORALISAE", "Your Card XX1 was used", "coralis.example"))
        assertEquals("one letter over is no word", "CORALISE", name("CORALISE", "Coralis"))
        assertEquals("Coralis UAE", name("CORALISUAE", "Coralis Card XX1"))
        // Where the name ends would be a guess.
        assertEquals("CORALISBNK", name("CORALISBNK", "Coralis Card XX1"))
        assertEquals("CORANKAE", name("CORANKAE", "Cor is here"))
        assertEquals("another country than the money's", listOf("CORALISSG", "CORALISUK"), listOf(name("CORALISSG", "Coralis"), name("CORALISUK", "Coralis")))
        assertEquals("CORALISAE", name("CORALISAE"))
    }
}
