package dev.thecodepapaya.cardmaxxing.core.parsing.detect

import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** The header-class file as the phone reads it (phone-data-model.md 8.5). Keys here are invented. */
class HeaderClassesTest {
    private fun list(vararg keys: String, date: Int = 2026_12_25) = PackedHeaderClasses.read(PackedHeaderClasses.write(keys.toList(), date))

    @Test
    fun `a key in the file is a non-financial header, and any other key has no class`() {
        val classes = list("ACMEST", "ACME", "A1B2C3D4E5F6", "NW")
        assertEquals(4, classes.size)
        assertEquals(2026_12_25, classes.listDate)
        for (key in listOf("ACMEST", "ACME", "A1B2C3D4E5F6", "NW")) assertEquals(HeaderClass.OTHER, classes.classOf(key), key)
        for (key in listOf("", "N", "ACMES", "ACMEST0", "0ACMEST", "acmest", "ACME ST", "A1B2C3D4E5F6G", "ZZTEST", "A", "ZZZZZZZZZZZZ")) {
            assertNull(classes.classOf(key), "'$key'")
        }
    }

    @Test
    fun `keys of different lengths never collide, also with leading zeros`() {
        val classes = list("0A", "00A", "A0", "A00")
        for (key in listOf("0A", "00A", "A0", "A00")) assertEquals(HeaderClass.OTHER, classes.classOf(key), key)
        for (key in listOf("A", "000A", "A000", "0", "00")) assertNull(classes.classOf(key), key)
    }

    @Test
    fun `every key of a long file is found and its neighbours are not, across index blocks`() {
        val keys = (0 until 1000).map { "K" + (it * 7).toString().padStart(5, '0') }
        val classes = PackedHeaderClasses.read(PackedHeaderClasses.write(keys, 2026_12_25))
        assertEquals(1000, classes.size)
        for (key in keys) assertEquals(HeaderClass.OTHER, classes.classOf(key), key)
        for (n in 0 until 1000) assertNull(classes.classOf("K" + (n * 7 + 3).toString().padStart(5, '0')))
        assertNull(classes.classOf("J99999"))
        assertNull(classes.classOf("L00000"))
    }

    @Test
    fun `the bytes are the documented format`() {
        // CMSH, format 1, 20261225, two keys: "0" packs to 1, "A" to 11 (difference 10).
        val expected = byteArrayOf(0x43, 0x4D, 0x53, 0x48, 1, 0x01, 0x35, 0x29, 0x69, 0, 0, 0, 2, 1, 10)
        assertArrayEquals(expected, PackedHeaderClasses.write(listOf("A", "0"), 2026_12_25))
        assertEquals(0, PackedHeaderClasses.read(PackedHeaderClasses.write(emptyList(), 2026_12_25)).size)
    }

    @Test
    fun `a file that is not the generator's is refused`() {
        val good = PackedHeaderClasses.write(listOf("ACMEST", "ACME"), 2026_12_25)
        fun refused(bytes: ByteArray) = assertThrows(IllegalArgumentException::class.java) { PackedHeaderClasses.read(bytes) }
        refused(ByteArray(0))
        refused("ACMEST\n".toByteArray())
        refused(good.copyOf().also { it[0] = 'X'.code.toByte() })
        refused(good.copyOf().also { it[4] = 2 }) // a later format
        refused(good.copyOf().also { it[12] = 3 }) // the count says more keys than there are
        refused(good.copyOf(good.size - 1))
        refused(good + 0) // a difference of nothing: a key twice
        refused(good.copyOf().also { it[5] = 0; it[6] = 0; it[7] = 0; it[8] = 0 }) // no date
    }

    @Test
    fun `a newer copy handed over replaces the one in use, an older or equal one does not`() {
        val packaged = list("ACMEST", date = 2026_12_25)
        var reads = 0
        val current = CurrentHeaderClasses { reads++; packaged }
        assertEquals(0, reads, "nothing is read before the first question")
        assertEquals(HeaderClass.OTHER, current.classOf("ACMEST"))
        assertNull(current.offeredDate)

        assertFalse(current.offer(list("SHOPCO", date = 2026_12_25)))
        assertFalse(current.offer(list("SHOPCO", date = 2026_12_18)))
        assertNull(current.classOf("SHOPCO"))

        assertTrue(current.offer(list("SHOPCO", date = 2027_01_01)))
        assertEquals(2027_01_01, current.offeredDate)
        assertEquals(HeaderClass.OTHER, current.classOf("SHOPCO"))
        assertNull(current.classOf("ACMEST"), "the newer copy is the whole list, not an addition")
        assertFalse(current.offer(list("ACMEST", date = 2026_12_30)))

        // With no readable packaged copy any dated copy is newer.
        val bare = CurrentHeaderClasses { HeaderClasses { null } }
        assertTrue(bare.offer(packaged))
        assertEquals(HeaderClass.OTHER, bare.classOf("ACMEST"))
    }

    @Test
    fun `the packaged file loads and stays within its budget`() {
        val bytes = checkNotNull(javaClass.classLoader.getResourceAsStream(PackedHeaderClasses.RESOURCE)) { "not packaged" }.use { it.readBytes() }
        val parsed = PackedHeaderClasses.read(bytes)
        assertTrue(parsed.size > 100_000, "${parsed.size} headers")
        assertTrue(parsed.listDate >= 2026_12_25, "list date ${parsed.listDate}")
        assertTrue(bytes.size < 1_500_000, "${bytes.size} bytes: the file must stay within 1.5 MB")
        val bundled = PackedHeaderClasses.bundled
        assertTrue(bundled is PackedHeaderClasses)
        assertEquals(parsed.size, (bundled as PackedHeaderClasses).size)
        // The app asks the shared holder, which answers from the packaged copy until a newer one is handed over.
        assertNull(CurrentHeaderClasses.shared.offeredDate)
        for (key in listOf("NWBANK", "TDWTRB", "A", "")) assertEquals(bundled.classOf(key), CurrentHeaderClasses.shared.classOf(key), key)
    }
}
