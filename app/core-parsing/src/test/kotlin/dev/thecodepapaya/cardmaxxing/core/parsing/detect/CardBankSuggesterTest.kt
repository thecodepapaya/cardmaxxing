package dev.thecodepapaya.cardmaxxing.core.parsing.detect

import dev.thecodepapaya.cardmaxxing.core.model.Instrument
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentId
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentKind
import dev.thecodepapaya.cardmaxxing.core.model.IssuerKeys
import dev.thecodepapaya.cardmaxxing.core.model.RawSmsId
import dev.thecodepapaya.cardmaxxing.core.model.catalog.CatalogSnapshot
import dev.thecodepapaya.cardmaxxing.core.model.catalog.DatasetVersion
import dev.thecodepapaya.cardmaxxing.core.model.catalog.Datasets
import dev.thecodepapaya.cardmaxxing.core.model.catalog.Issuer
import dev.thecodepapaya.cardmaxxing.core.model.catalog.Network
import dev.thecodepapaya.cardmaxxing.core.model.catalog.Product
import dev.thecodepapaya.cardmaxxing.core.model.catalog.ProductKind
import dev.thecodepapaya.cardmaxxing.core.model.catalog.ProductStatus
import dev.thecodepapaya.cardmaxxing.core.model.catalog.Sender
import dev.thecodepapaya.cardmaxxing.core.model.catalog.SenderKind
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.Instant

/** "Which card is this?": the bank to suggest and its cards (phone-data-model.md 8.7, P76). Banks, cards and headers are invented. */
class CardBankSuggesterTest {
    private val t0 = Instant.parse("2026-12-01T06:00:00Z")
    private val shipped = BankSenderList.of("tidewater-bank" to ("Tidewater" to listOf("TDWTRB")), "northwind" to ("Northwind (list)" to listOf("NWBANK")))

    private fun product(id: String, issuer: String, kind: ProductKind, network: Network, status: ProductStatus = ProductStatus.ACTIVE) =
        Product(id, issuer, "$id card", id, kind, network, false, false, null, status = status, aliases = emptyList(), citations = emptyList())

    private val catalog = CatalogSnapshot(
        1, 1, null, null, t0, Datasets(DatasetVersion(1, t0), DatasetVersion(1, t0)),
        issuers = listOf(Issuer("northwind", "Northwind Bank Ltd", "Northwind", null, citations = emptyList()), Issuer("lakeshore", "Lakeshore Bank Ltd", "Lakeshore", null, citations = emptyList())),
        products = listOf(
            product("nw-old", "northwind", ProductKind.CREDIT, Network.VISA, ProductStatus.DISCONTINUED),
            product("nw-zenith", "northwind", ProductKind.CREDIT, Network.VISA),
            product("nw-aurora", "northwind", ProductKind.CREDIT, Network.RUPAY),
            product("nw-daily", "northwind", ProductKind.DEBIT, Network.RUPAY),
            product("ls-harbor", "lakeshore", ProductKind.CREDIT, Network.VISA),
        ),
        spendCategories = emptyList(), benefitRules = emptyList(), loungeProgrammes = emptyList(), lounges = emptyList(), cardProgrammes = emptyList(),
        senders = listOf(Sender("LKSHOR", "lakeshore", SenderKind.TRANSACTIONAL), Sender("LKSOFR", "lakeshore", SenderKind.PROMOTIONAL)),
        changelog = emptyList(),
    )

    private fun card(issuer: String?, kind: InstrumentKind = InstrumentKind.CREDIT_CARD) =
        Instrument(InstrumentId("c"), kind, issuer, "4321", null, null, t0, RawSmsId("m"), null, null, false)

    private fun of(card: Instrument, network: Network? = null, catalog: CatalogSnapshot = this.catalog) = CardBankSuggester.of(card, catalog, { shipped }, network)

    @Test
    fun `a known bank gives its cards of the card's kind, the ones still issued first`() {
        val s = of(card("northwind"))!!
        assertEquals("Northwind", s.bankName, "the catalog's name comes before the list's")
        assertTrue(s.fromSender)
        assertEquals(listOf("nw-aurora", "nw-zenith", "nw-old"), s.fits.map { it.id })
        assertNull(s.only)
        assertEquals("nw-daily", of(card("northwind", InstrumentKind.DEBIT_CARD))!!.only?.id)
    }

    @Test
    fun `a stated network narrows what fits and keeps the rest`() {
        val s = of(card("northwind"), Network.RUPAY)!!
        assertEquals("nw-aurora", s.only?.id)
        assertEquals(listOf("nw-zenith", "nw-old"), s.others.map { it.id })
        val none = of(card("northwind"), Network.AMEX)!!
        assertTrue(none.fits.isEmpty() && none.only == null)
        assertEquals(3, none.others.size)
    }

    @Test
    fun `a card the user said no to is not picked again`() {
        val s = of(card("lakeshore").copy(declinedProductIds = listOf("ls-harbor")))!!
        assertNull(s.only)
        assertEquals(listOf("ls-harbor"), s.fits.map { it.id })
    }

    @Test
    fun `a bank only the shipped list knows has a name and no cards, also with an empty catalog`() {
        for (c in listOf(catalog, catalog.copy(issuers = emptyList(), products = emptyList(), senders = emptyList()))) for (key in listOf("tidewater-bank", IssuerKeys.forSender("TDWTRB"))) {
            val s = of(card(key), catalog = c)!!
            assertEquals("tidewater-bank" to "Tidewater", s.issuerId to s.bankName)
            assertTrue(s.fits.isEmpty() && s.others.isEmpty() && s.only == null)
        }
    }

    @Test
    fun `a sender the catalog lists is its bank's, and its offers header names none`() {
        assertEquals("lakeshore", of(card(IssuerKeys.forSender("LKSHOR")))!!.issuerId)
        assertNull(of(card(IssuerKeys.forSender("LKSOFR"))))
    }

    @Test
    fun `an unknown sender, a typed bank, no bank and an account suggest nothing`() {
        for (c in listOf(card(IssuerKeys.forSender("ZZTEST")), card(IssuerKeys.forTypedBank("Tidewater")), card(null), card("gone-bank"), card("northwind", InstrumentKind.BANK_ACCOUNT))) assertNull(of(c), "$c")
    }

    @Test
    fun `a bank the user named is not said to come from the messages`() {
        assertFalse(of(card("lakeshore").copy(movedFrom = listOf("northwind")))!!.fromSender)
        assertFalse(of(card("lakeshore").copy(discoveredFrom = null))!!.fromSender)
        // Found from a sender nobody lists; the user said it is Lakeshore's.
        assertFalse(of(card("lakeshore").copy(countedSenders = listOf("ZZTEST")))!!.fromSender)
        assertTrue(of(card("lakeshore").copy(countedSenders = listOf("LKSHOR")))!!.fromSender)
    }
}
