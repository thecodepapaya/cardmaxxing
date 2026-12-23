package dev.thecodepapaya.cardmaxxing.data.security

import java.io.File
import java.nio.file.Files
import java.security.SecureRandom
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class DatabasePassphraseProviderTest {
    /** XOR with a fixed pad plus a marker byte: enough to prove the stored bytes are not the raw key. */
    private class FakeWrapper(private val pad: Byte = 0x5A) : KeyWrapper {
        var unwrapCalls = 0
        override fun wrap(plain: ByteArray) = byteArrayOf(7) + plain.map { (it.toInt() xor pad.toInt()).toByte() }
        override fun unwrap(wrapped: ByteArray): ByteArray {
            unwrapCalls++
            require(wrapped[0] == 7.toByte()) { "not ours" }
            return wrapped.drop(1).map { (it.toInt() xor pad.toInt()).toByte() }.toByteArray()
        }
    }

    private val dir: File = Files.createTempDirectory("pp").toFile()

    @After
    fun cleanup() {
        dir.deleteRecursively()
    }

    @Test
    fun firstRunCreatesWrappedKeyAndLaterRunsReuseIt() {
        val file = File(dir, "nested/db.key.wrapped")
        val wrapper = FakeWrapper()
        val provider = DatabasePassphraseProvider(file, wrapper, SecureRandom())
        assertFalse(provider.exists)
        val first = provider.getOrCreate()
        assertTrue(provider.exists)
        assertEquals(0, wrapper.unwrapCalls)

        val second = DatabasePassphraseProvider(file, wrapper).getOrCreate()
        assertEquals(1, wrapper.unwrapCalls)
        assertArrayEquals(first, second)

        // x'<64 hex>'
        val text = String(first, Charsets.US_ASCII)
        assertTrue(text, Regex("^x'[0-9a-f]{64}'$").matches(text))
        // The stored file holds the wrapped form, never the raw hex.
        val stored = file.readBytes()
        assertEquals(1 + DatabasePassphraseProvider.KEY_BYTES, stored.size)
        assertFalse(String(stored, Charsets.ISO_8859_1).contains(text.substring(2, 66)))
    }

    @Test
    fun distinctInstallsGetDistinctKeys() {
        val a = DatabasePassphraseProvider(File(dir, "a"), FakeWrapper()).getOrCreate()
        val b = DatabasePassphraseProvider(File(dir, "b"), FakeWrapper()).getOrCreate()
        assertNotEquals(String(a), String(b))
    }

    @Test
    fun unreadableWrappedKeyIsReported() {
        val file = File(dir, "k")
        DatabasePassphraseProvider(file, FakeWrapper()).getOrCreate()
        file.writeBytes(byteArrayOf(9, 9, 9))
        try {
            DatabasePassphraseProvider(file, FakeWrapper()).getOrCreate()
            fail("expected PassphraseUnavailableException")
        } catch (e: PassphraseUnavailableException) {
            assertTrue(e.message.orEmpty().contains("unwrapped"))
        }
    }

    @Test
    fun rawKeyEncoding() {
        val raw = ByteArray(32) { it.toByte() }
        raw[31] = 0xFF.toByte()
        val key = String(DatabasePassphraseProvider.sqlCipherRawKey(raw), Charsets.US_ASCII)
        assertEquals("x'000102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1eff'", key)
    }
}
