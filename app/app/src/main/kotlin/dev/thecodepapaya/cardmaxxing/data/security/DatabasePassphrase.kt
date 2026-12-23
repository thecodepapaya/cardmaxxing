package dev.thecodepapaya.cardmaxxing.data.security

import java.io.File
import java.io.IOException
import java.security.SecureRandom

/**
 * Wraps and unwraps the database passphrase with a key the app cannot export (D33).
 * The Android implementation is [AndroidKeystoreKeyWrapper]; tests use a fake.
 */
interface KeyWrapper {
    fun wrap(plain: ByteArray): ByteArray

    /** Throws if [wrapped] was not produced by this wrapper's key (for example the key was deleted). */
    fun unwrap(wrapped: ByteArray): ByteArray
}

/** Thrown when a wrapped passphrase exists but can no longer be unwrapped. The encrypted database is then unreadable. */
class PassphraseUnavailableException(message: String, cause: Throwable?) : IOException(message, cause)

/**
 * The SQLCipher passphrase: [KEY_BYTES] random bytes generated on first run, stored only in wrapped form in
 * [wrappedFile] (put it under noBackupFilesDir), unwrapped on each launch.
 *
 * The value handed to SQLCipher is the raw-key form `x'<64 hex digits>'` as ASCII bytes, so SQLCipher uses the
 * random bytes directly as the AES key and skips its PBKDF2 step (the key is already full-entropy).
 */
class DatabasePassphraseProvider(
    private val wrappedFile: File,
    private val wrapper: KeyWrapper,
    private val random: SecureRandom = SecureRandom(),
) {
    /** True once a wrapped passphrase has been written. */
    val exists: Boolean get() = wrappedFile.isFile

    /** The SQLCipher key bytes; creates and stores a new key on first call. Callers should zero the array when done. */
    @Synchronized
    fun getOrCreate(): ByteArray {
        val raw = if (wrappedFile.isFile) readExisting() else createNew()
        try {
            return sqlCipherRawKey(raw)
        } finally {
            raw.fill(0)
        }
    }

    private fun readExisting(): ByteArray {
        val wrapped = wrappedFile.readBytes()
        val raw = try {
            wrapper.unwrap(wrapped)
        } catch (e: Exception) {
            throw PassphraseUnavailableException("database key could not be unwrapped", e)
        }
        if (raw.size != KEY_BYTES) {
            raw.fill(0)
            throw PassphraseUnavailableException("database key has the wrong length", null)
        }
        return raw
    }

    private fun createNew(): ByteArray {
        val raw = ByteArray(KEY_BYTES).also(random::nextBytes)
        val wrapped = wrapper.wrap(raw)
        wrappedFile.parentFile?.mkdirs()
        val tmp = File(wrappedFile.parentFile, wrappedFile.name + ".tmp")
        tmp.writeBytes(wrapped)
        if (!tmp.renameTo(wrappedFile)) {
            tmp.delete()
            raw.fill(0)
            throw IOException("could not store the wrapped database key")
        }
        return raw
    }

    companion object {
        const val KEY_BYTES = 32

        /** SQLCipher raw key syntax: x'<hex>' (ASCII). */
        fun sqlCipherRawKey(raw: ByteArray): ByteArray {
            val hex = CharArray(raw.size * 2)
            raw.forEachIndexed { i, b ->
                val v = b.toInt() and 0xFF
                hex[i * 2] = HEX[v ushr 4]
                hex[i * 2 + 1] = HEX[v and 0x0F]
            }
            val out = ByteArray(hex.size + 3)
            out[0] = 'x'.code.toByte()
            out[1] = '\''.code.toByte()
            hex.forEachIndexed { i, c -> out[i + 2] = c.code.toByte() }
            out[out.size - 1] = '\''.code.toByte()
            hex.fill('0')
            return out
        }

        private val HEX = "0123456789abcdef".toCharArray()
    }
}
