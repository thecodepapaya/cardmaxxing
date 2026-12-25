package dev.thecodepapaya.cardmaxxing.core.parsing.detect

import dev.thecodepapaya.cardmaxxing.core.model.IssuerKeys
import dev.thecodepapaya.cardmaxxing.core.model.catalog.Sender
import dev.thecodepapaya.cardmaxxing.core.model.catalog.SenderKind
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** The bank-sender file as the phone reads it (phone-data-model.md 8.5, D104). Banks and keys here are invented. */
class BankSendersTest {
    private val banks = mapOf(
        "northwind-bank" to ("Northwind" to listOf("NWBANK", "NWCARD")),
        "tidewater-bank" to ("Tidewater & Co" to listOf("TDWTRB")),
    )

    private fun list(date: Int = 2026_12_25, from: Map<String, Pair<String, Collection<String>>> = banks) =
        BankSenderList.read(BankSenderList.write(from, date))

    @Test
    fun `every header comes back under its bank, and every bank with its name`() {
        val list = list()
        assertEquals(2026_12_25, list.listDate)
        assertEquals(mapOf("NWBANK" to "northwind-bank", "NWCARD" to "northwind-bank", "TDWTRB" to "tidewater-bank"), list.issuers)
        assertEquals(mapOf("northwind-bank" to "Northwind", "tidewater-bank" to "Tidewater & Co"), list.names)
        val odd = listOf("0A", "00A", "A0", "A00", "ZZZZZZZZZZZZ", "A1B2C3")
        assertEquals(odd.toSet(), list(from = mapOf("x" to ("X" to odd))).issuers.keys)
    }

    @Test
    fun `the bytes are the documented format`() {
        // CMBS, format 1, 20261225, 1 issuer, 2 headers; "ab", "A&B", 2 keys: "A" packs to 11, "B" to 12 (difference 1).
        val expected = byteArrayOf(0x43, 0x4D, 0x42, 0x53, 1, 0x01, 0x35, 0x29, 0x69, 0, 1, 0, 0, 0, 2, 2, 0x61, 0x62, 3, 0x41, 0x26, 0x42, 2, 11, 1)
        assertArrayEquals(expected, BankSenderList.write(mapOf("ab" to ("A&B" to listOf("B", "A"))), 2026_12_25))
    }

    @Test
    fun `a file that is not the generator's gives no list at all`() {
        val good = BankSenderList.write(banks, 2026_12_25)
        fun refused(bytes: ByteArray) {
            assertThrows(IllegalArgumentException::class.java) { BankSenderList.read(bytes) }
            assertSame(BankSenderList.EMPTY, BankSenderList.readOrEmpty(bytes))
        }
        refused("CMSH".toByteArray() + good.drop(4))
        refused(good.copyOf().also { it[4] = 2 }) // a later format
        refused(good.copyOf().also { it[5] = 0; it[6] = 0; it[7] = 0; it[8] = 0 }) // no date
        refused(good.copyOf().also { it[14] = 4 }) // the count says more headers than there are
        refused(good + 0)
        for (size in good.indices) refused(good.copyOf(size))
        refused(BankSenderList.write(mapOf("a" to ("A" to listOf("NWBANK")), "b" to ("B" to listOf("NWBANK"))), 2026_12_25)) // two banks' header
        refused(BankSenderList.write(mapOf("a" to ("A" to listOf("9000000001"))), 2026_12_25)) // a phone number
        refused(BankSenderList.write(mapOf("sender:NWBANK" to ("A" to listOf("NWBANK"))), 2026_12_25)) // a local key is no issuer id
        assertSame(BankSenderList.EMPTY, BankSenderList.readOrEmpty(null))
        // Damage anywhere either throws or still reads as a whole list; nothing else escapes.
        for (at in good.indices) for (value in listOf(0, 1, 127, -128, -1)) {
            runCatching { BankSenderList.read(good.copyOf().also { it[at] = value.toByte() }) }.exceptionOrNull()?.let { assertTrue(it is IllegalArgumentException, "$at: $it") }
        }
    }

    @Test
    fun `with no list the directory works as before`() {
        val filter = DirectorySenderFilter(bankIssuers = BankSenderList.EMPTY.under(emptyList()))
        assertTrue(filter.classify("AD-NWBANK-S") is dev.thecodepapaya.cardmaxxing.core.ports.SenderVerdict.Unknown)
        assertTrue(filter.knownKeys.isEmpty())
    }

    @Test
    fun `a bank the catalog gives senders for is the catalog's alone`() {
        val list = list()
        assertEquals(list.issuers, list.under(emptyList()))
        // Its other header is left out too: the owner may have retired it.
        assertEquals(mapOf("TDWTRB" to "tidewater-bank"), list.under(listOf(Sender("NWBANK", "northwind-bank", SenderKind.TRANSACTIONAL))))
        // Another issuer's in the catalog: the catalog wins, and the bank's other headers stay.
        assertEquals(setOf("NWCARD", "TDWTRB"), list.under(listOf(Sender("NWBANK", "meridian", SenderKind.SERVICE))).keys)
        // Promotional: that header only.
        assertEquals(setOf("NWBANK", "TDWTRB"), list.under(listOf(Sender("NWCARD", "northwind-bank", SenderKind.PROMOTIONAL))).keys)
        assertEquals(setOf("NWBANK", "NWCARD"), list.under(emptyList(), refused = setOf("TDWTRB")).keys)
    }

    @Test
    fun `a newer copy handed over replaces the one in use, an older or equal one does not`() {
        var reads = 0
        val packaged = list()
        val current = CurrentBankSenders { reads++; packaged }
        assertEquals(0, reads, "nothing is read before the first question")
        assertEquals("Northwind", current.nameOf("northwind-bank"))
        assertNull(current.nameOf("sender:NWBANK"))
        val other = mapOf("meridian" to ("Meridian" to listOf("MRDNBK")))
        assertFalse(current.offer(list(2026_12_25, other)))
        assertFalse(current.offer(list(2026_12_18, other)))
        assertSame(packaged, current.list)
        assertTrue(current.offer(list(2027_01_01, other)))
        assertEquals(mapOf("MRDNBK" to "meridian"), current.list.issuers, "the newer copy is the whole list, not an addition")
        assertFalse(current.offer(list(2026_12_30)))
        assertTrue(CurrentBankSenders { BankSenderList.EMPTY }.offer(packaged), "with no readable packaged copy any copy is newer")
    }

    @Test
    fun `the packaged file loads, is small, and shares no header with the file of other businesses`() {
        val bytes = checkNotNull(javaClass.classLoader.getResourceAsStream(BankSenderList.RESOURCE)) { "not packaged" }.use { it.readBytes() }
        assertTrue(bytes.size < 32_000, "${bytes.size} bytes")
        val list = BankSenderList.read(bytes)
        assertTrue(list.issuers.size > 1_000, "${list.issuers.size} headers")
        assertTrue(list.names.size > 50, "${list.names.size} banks")
        assertEquals(list.names.keys, list.issuers.values.toSet())
        assertTrue(list.names.keys.none(IssuerKeys::isLocal))
        val other = PackedHeaderClasses.bundled as PackedHeaderClasses
        assertEquals(other.listDate, list.listDate, "both are of one list")
        assertEquals(emptyList<String>(), list.issuers.keys.filter { other.classOf(it) != null })
        assertEquals(list.issuers, BankSenderList.bundled.issuers)
        assertSame(BankSenderList.bundled, CurrentBankSenders.shared.list)
    }
}
