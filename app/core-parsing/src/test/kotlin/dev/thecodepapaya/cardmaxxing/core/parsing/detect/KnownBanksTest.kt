package dev.thecodepapaya.cardmaxxing.core.parsing.detect

import dev.thecodepapaya.cardmaxxing.core.model.catalog.CatalogSnapshot
import dev.thecodepapaya.cardmaxxing.core.model.catalog.DatasetVersion
import dev.thecodepapaya.cardmaxxing.core.model.catalog.Datasets
import dev.thecodepapaya.cardmaxxing.core.model.catalog.Issuer
import dev.thecodepapaya.cardmaxxing.core.model.catalog.Network
import dev.thecodepapaya.cardmaxxing.core.model.catalog.Product
import dev.thecodepapaya.cardmaxxing.core.model.catalog.ProductKind
import dev.thecodepapaya.cardmaxxing.core.model.catalog.ProductStatus
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.Instant

/** Every bank "Show all banks" lists (ui-design.md, D114). Banks, cards and headers are invented. */
class KnownBanksTest {
    private val t0 = Instant.parse("2026-12-01T06:00:00Z")
    private val shipped = BankSenderList.of(
        "tidewater-bank" to ("Tidewater" to listOf("TDWTRB")),
        // The catalog's issuer by id, and one by name under another id.
        "northwind" to ("Northwind (list)" to listOf("NWBANK")),
        "lakeshore-bank" to ("LAKESHORE" to listOf("LKSHOR")),
        "corner-bank" to ("corner" to listOf("CORNRB")),
    )

    private fun product(id: String, kind: ProductKind, status: ProductStatus = ProductStatus.ACTIVE) =
        Product(id, "northwind", "$id card", id, kind, Network.VISA, false, false, null, status = status, aliases = emptyList(), citations = emptyList())

    private val catalog = CatalogSnapshot(
        1, 1, null, null, t0, Datasets(DatasetVersion(1, t0), DatasetVersion(1, t0)),
        issuers = listOf(
            Issuer("northwind", "Northwind Bank Ltd", "Northwind", null, citations = emptyList()),
            Issuer("lakeshore", "Lakeshore Bank Ltd", "Lakeshore", null, citations = emptyList()),
        ),
        products = listOf(
            product("nw-daily", ProductKind.DEBIT), product("nw-old", ProductKind.CREDIT, ProductStatus.DISCONTINUED),
            product("nw-zenith", ProductKind.CREDIT), product("nw-aurora", ProductKind.CREDIT),
        ),
        spendCategories = emptyList(), benefitRules = emptyList(), loungeProgrammes = emptyList(), lounges = emptyList(),
        cardProgrammes = emptyList(), senders = emptyList(), changelog = emptyList(),
    )

    @Test
    fun `each bank is there once, A to Z, whatever its case`() {
        assertEquals(listOf("corner", "Lakeshore", "Northwind", "Tidewater"), KnownBanks.of(catalog, shipped).map { it.name })
        assertEquals(listOf("corner-bank", "lakeshore", "northwind", "tidewater-bank"), KnownBanks.of(catalog, shipped).map { it.issuerId })
    }

    @Test
    fun `a bank's cards come credit first, then the ones still issued, and a shipped bank has none`() {
        val banks = KnownBanks.of(catalog, shipped).associateBy { it.issuerId }
        assertEquals(listOf("nw-aurora", "nw-zenith", "nw-old", "nw-daily"), banks.getValue("northwind").cards.map { it.id })
        assertTrue(banks.getValue("lakeshore").cards.isEmpty())
        assertTrue(banks.getValue("tidewater-bank").cards.isEmpty())
    }

    @Test
    fun `with an empty catalog the shipped banks are there, and with neither there is none`() {
        val empty = catalog.copy(issuers = emptyList(), products = emptyList())
        assertEquals(4, KnownBanks.of(empty, shipped).size)
        assertTrue(KnownBanks.of(empty, BankSenderList.EMPTY).isEmpty())
    }

    @Test
    fun `a bank is known by its id alone`() {
        for (id in listOf("northwind", "lakeshore", "tidewater-bank")) assertTrue(KnownBanks.knows(id, catalog, shipped), id)
        assertFalse(KnownBanks.knows("tidewater-bank", catalog, BankSenderList.EMPTY))
        for (id in listOf("sender:TDWTRB", "Tidewater", "")) assertFalse(KnownBanks.knows(id, catalog, shipped), id)
    }
}
