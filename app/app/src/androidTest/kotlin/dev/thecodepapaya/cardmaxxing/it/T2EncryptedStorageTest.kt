package dev.thecodepapaya.cardmaxxing.it

import android.content.pm.ApplicationInfo
import android.database.sqlite.SQLiteDatabase
import android.os.Process
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.thecodepapaya.cardmaxxing.data.AppDatabase
import dev.thecodepapaya.cardmaxxing.data.DatabaseFactory
import dev.thecodepapaya.cardmaxxing.data.security.AndroidKeystoreKeyWrapper
import dev.thecodepapaya.cardmaxxing.data.security.DatabasePassphraseProvider
import dev.thecodepapaya.cardmaxxing.data.security.PassphraseUnavailableException
import dev.thecodepapaya.cardmaxxing.core.model.ParseStatus
import dev.thecodepapaya.cardmaxxing.core.model.RawSms
import dev.thecodepapaya.cardmaxxing.core.parsing.pipeline.RawSmsIds
import java.io.File
import java.security.KeyStore
import java.security.MessageDigest
import java.time.Instant
import javax.crypto.SecretKeyFactory
import android.security.keystore.KeyInfo
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.FixMethodOrder
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.MethodSorters

/**
 * Test 2: SQLCipher database, Android Keystore wrapping of its passphrase, and no backup.
 *
 * The orchestrator runs each method in its own process, in name order: [a_writeMarkerAndInspectFiles] writes a
 * marker row and records its process id; [b_afterProcessRestart_keyUnwrapsAndMarkerIsReadable] runs in a new process
 * and must unwrap the same passphrase through the Keystore and read the marker back.
 */
@RunWith(AndroidJUnit4::class)
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class T2EncryptedStorageTest {

    private val app get() = It.app
    private val stateFile get() = File(app.filesDir, "it-encrypted-storage.txt")
    private val wrappedKeyFile get() = File(app.noBackupFilesDir, "db.key.wrapped")

    @Test
    fun a_writeMarkerAndInspectFiles() = It.blocking {
        val data = It.container.data // opens the SQLCipher database
        val marker = "CCMARKER-PLAINTEXT-" + It.token(12)
        val raw = RawSms(
            id = RawSmsIds.of(It.CARD_SENDER_KEY, Instant.now(), marker),
            senderHeader = It.CARD_SENDER_HEADER,
            senderKey = It.CARD_SENDER_KEY,
            receivedAt = Instant.now(),
            body = marker,
            status = ParseStatus.PENDING,
            parsedBy = null,
            templateId = null,
            parserVersion = null,
            lastParsedAt = null,
        )
        assertTrue(data.rawSms.insertIfAbsent(raw))
        assertEquals(marker, data.rawSms.get(raw.id)?.body)

        // The passphrase exists only wrapped, under noBackupFilesDir, and the Keystore key cannot be exported.
        assertTrue("wrapped key file missing", wrappedKeyFile.isFile)
        val wrapped = wrappedKeyFile.readBytes()
        val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val key = (keyStore.getEntry(AndroidKeystoreKeyWrapper.DEFAULT_ALIAS, null) as KeyStore.SecretKeyEntry).secretKey
        assertNull("Keystore key must not be exportable", key.encoded)
        val info = SecretKeyFactory.getInstance(key.algorithm, "AndroidKeyStore").getKeySpec(key, KeyInfo::class.java) as KeyInfo
        android.util.Log.i(It.TAG, "keystore key: ${info.keySize} bits, security level ${if (android.os.Build.VERSION.SDK_INT >= 31) info.securityLevel else -1}")
        assertEquals(256, info.keySize)
        val passphrase = DatabaseFactory.passphraseProvider(app).getOrCreate()
        // The raw 32-byte key (as SQLCipher's x'hex' form) is not in the wrapped file in the clear.
        assertFalse(String(wrapped, Charsets.ISO_8859_1).contains(String(passphrase, 2, 64, Charsets.US_ASCII)))
        // A different Keystore key cannot unwrap it.
        try {
            DatabasePassphraseProvider(wrappedKeyFile, AndroidKeystoreKeyWrapper("it.other.alias." + It.token())).getOrCreate()
            fail("unwrapped with the wrong Keystore key")
        } catch (expected: PassphraseUnavailableException) {
        }

        // On disk: no SQLite header, no marker in the database, WAL or journal files, and not openable as plain SQLite.
        val dbFile = app.getDatabasePath(AppDatabase.FILE_NAME)
        assertTrue(dbFile.isFile)
        val files = dbFile.parentFile!!.listFiles()!!.filter { it.name.startsWith(AppDatabase.FILE_NAME) }
        android.util.Log.i(It.TAG, "database files: ${files.map { "${it.name}=${it.length()}" }}")
        val header = dbFile.inputStream().use { s -> ByteArray(16).also { s.read(it) } }
        assertFalse("plain SQLite header", String(header, Charsets.ISO_8859_1).startsWith("SQLite format 3"))
        val needle = marker.toByteArray(Charsets.UTF_8)
        for (f in files) assertFalse("marker found in plaintext in ${f.name}", contains(f.readBytes(), needle))
        val copy = File(app.cacheDir, "plain-open-attempt.db").also { dbFile.copyTo(it, overwrite = true) }
        try {
            SQLiteDatabase.openDatabase(copy.path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
                db.rawQuery("SELECT count(*) FROM sqlite_master", null).use { it.moveToFirst() }
            }
            fail("the database file opened as a plain SQLite database")
        } catch (expected: Exception) {
            android.util.Log.i(It.TAG, "plain open refused: ${expected.javaClass.simpleName}")
        } finally {
            copy.delete()
        }

        // allowBackup=false in the manifest Android actually installed.
        val flags = app.packageManager.getApplicationInfo(app.packageName, 0).flags
        assertEquals("FLAG_ALLOW_BACKUP set", 0, flags and ApplicationInfo.FLAG_ALLOW_BACKUP)

        stateFile.writeText(listOf(Process.myPid(), marker, raw.id.value, sha256Hex(passphrase), sha256Hex(wrapped)).joinToString("\n"))
    }

    @Test
    fun b_afterProcessRestart_keyUnwrapsAndMarkerIsReadable() = It.blocking {
        assertTrue("run a_writeMarkerAndInspectFiles first (same instrumentation run)", stateFile.isFile)
        val (pid, marker, rawId, passHash, wrappedHash) = stateFile.readLines()
        assertNotEquals("expected a new process", pid.toInt(), Process.myPid())
        // The wrapped key was not regenerated, and the Keystore unwraps the same passphrase in the new process.
        assertEquals(wrappedHash, sha256Hex(wrappedKeyFile.readBytes()))
        assertEquals(passHash, sha256Hex(DatabaseFactory.passphraseProvider(app).getOrCreate()))
        // The encrypted database opens with it and the marker row is there.
        val row = It.container.data.rawSms.getAll().firstOrNull { it.id.value == rawId }
        assertNotNull("marker row lost across the restart", row)
        assertEquals(marker, row!!.body)
        // Clean up the synthetic row's evidence file (the row itself is harmless PENDING data).
        stateFile.delete()
        Unit
    }

    private fun contains(haystack: ByteArray, needle: ByteArray): Boolean {
        outer@ for (i in 0..haystack.size - needle.size) {
            for (j in needle.indices) if (haystack[i + j] != needle[j]) continue@outer
            return true
        }
        return false
    }

    private fun sha256Hex(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }
}
