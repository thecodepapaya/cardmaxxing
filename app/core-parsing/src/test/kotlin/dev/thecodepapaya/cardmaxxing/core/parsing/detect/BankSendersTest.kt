package dev.thecodepapaya.cardmaxxing.core.parsing.detect

import dev.thecodepapaya.cardmaxxing.core.model.pack.BundledPack
import dev.thecodepapaya.cardmaxxing.core.model.IssuerKeys
import dev.thecodepapaya.cardmaxxing.core.model.catalog.Sender
import dev.thecodepapaya.cardmaxxing.core.model.catalog.SenderKind
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** The bank-sender part as the phone reads it (phone-data-model.md 8.5, D104). Banks and keys here are invented. */
class BankSendersTest {
    private val list = BankSenderList.of(
        "northwind-bank" to ("Northwind" to listOf("NWBANK", "NWCARD")),
        "tidewater-bank" to ("Tidewater & Co" to listOf("TDWTRB")),
    )

    private fun bank(id: String, name: String, vararg headers: String) =
        """{"headers":[${headers.joinToString(",") { "\"$it\"" }}],"id":"$id","name":"$name"}"""

    private fun file(vararg banks: String, asOn: String = "2026-12-25", format: Int = 1) =
        """{"as_on":"$asOn","format":$format,"issuers":[${banks.joinToString(",")}]}""".toByteArray()

    @Test
    fun `every header comes back under its bank, and every bank with its name`() {
        val read = BankSenderList.parse(file(bank("northwind-bank", "Northwind", "NWBANK", "NWCARD"), bank("tidewater-bank", "Tidewater & Co", "TDWTRB")))
        assertEquals(mapOf("NWBANK" to "northwind-bank", "NWCARD" to "northwind-bank", "TDWTRB" to "tidewater-bank"), read.issuers)
        assertEquals(mapOf("northwind-bank" to "Northwind", "tidewater-bank" to "Tidewater & Co"), read.names)
        assertEquals(list.issuers, read.issuers)
        assertEquals(list.names, read.names)
    }

    @Test
    fun `a file that breaks a rule is refused`() {
        fun refused(bytes: ByteArray) = assertThrows(IllegalArgumentException::class.java, { BankSenderList.parse(bytes) }, bytes.toString(Charsets.UTF_8))
        val good = bank("a", "A", "NWBANK")
        BankSenderList.parse(file(good))
        refused(file(good, format = 2))
        refused(file(good, asOn = "2026-02-30"))
        refused(file(good, bank("b", "B", "NWBANK"))) // two banks' header
        refused(file(bank("b", "B", "NWCARD"), good)) // not in order
        refused(file(bank("a", "A", "NWCARD", "NWBANK")))
        refused(file(bank("a", "A", "9000000001"))) // a phone number
        refused(file(bank("sender:NWBANK", "A", "NWBANK"))) // a local key is no issuer id
        refused(file(bank("a", "", "NWBANK")))
        refused(file(bank("a", "A")))
        refused(file(good).dropLast(1).toByteArray())
    }

    @Test
    fun `with no list the directory works as before`() {
        val filter = DirectorySenderFilter(bankIssuers = BankSenderList.EMPTY.under(emptyList()))
        assertTrue(filter.classify("AD-NWBANK-S") is dev.thecodepapaya.cardmaxxing.core.ports.SenderVerdict.Unknown)
        assertTrue(filter.knownKeys.isEmpty())
    }

    @Test
    fun `a bank the catalog gives senders for is the catalog's alone`() {
        assertEquals(list.issuers, list.under(emptyList()))
        // Its other header is left out too: the owner may have retired it.
        assertEquals(mapOf("TDWTRB" to "tidewater-bank"), list.under(listOf(Sender("NWBANK", "northwind-bank", SenderKind.TRANSACTIONAL))))
        // Another issuer's in the catalog: the catalog wins, and the bank's other headers stay.
        assertEquals(setOf("NWCARD", "TDWTRB"), list.under(listOf(Sender("NWBANK", "meridian", SenderKind.SERVICE))).keys)
        // Promotional in the catalog: tested like the list's, under the catalog's issuer, and the bank's other headers stay.
        val offers = listOf(Sender("NWCARD", "meridian", SenderKind.PROMOTIONAL), Sender("MROFFR", "meridian", SenderKind.PROMOTIONAL))
        assertEquals(list.issuers + mapOf("NWCARD" to "meridian", "MROFFR" to "meridian"), list.under(offers))
        assertEquals(setOf("NWBANK", "NWCARD"), list.under(emptyList(), refused = setOf("TDWTRB")).keys)
    }

    @Test
    fun `the bundled part loads and shares no header with the one of other businesses`() {
        val bundled = BankSenderList.parse(BundledPack.read("bank_senders.json"))
        assertTrue(bundled.issuers.size > 1_000, "${bundled.issuers.size} headers")
        assertTrue(bundled.names.keys.none(IssuerKeys::isLocal))
        val others = PackedHeaderClasses.read(BundledPack.read("sender_headers.bin"))
        assertEquals(emptyList<String>(), bundled.issuers.keys.filter { others.classOf(it) != null })
    }
}
