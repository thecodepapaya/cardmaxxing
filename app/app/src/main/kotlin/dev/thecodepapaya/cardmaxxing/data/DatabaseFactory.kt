package dev.thecodepapaya.cardmaxxing.data

import android.content.Context
import androidx.room3.Room
import androidx.sqlite.SQLiteDriver
import dev.thecodepapaya.cardmaxxing.data.security.AndroidKeystoreKeyWrapper
import dev.thecodepapaya.cardmaxxing.data.security.DatabasePassphraseProvider
import dev.thecodepapaya.cardmaxxing.sms.PrefsBackfillCursorStore
import java.io.File
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.Dispatchers
import net.zetetic.database.sqlcipher.SQLiteNotADatabaseException
import net.zetetic.database.sqlcipher.driver.SQLCipherDriver

/**
 * Opens [AppDatabase] on SQLCipher (D33): Room 3 with SQLCipher's SQLiteDriver, keyed by a random passphrase that is
 * generated on first run and stored only wrapped by an Android Keystore key, under noBackupFilesDir.
 *
 * There are no migrations (P102): a database of another version, older or newer, is deleted before it is opened, and
 * with it the inbox cursor, the one store outside that says what is in it. The app then reads the whole inbox again.
 */
object DatabaseFactory {
    private const val WRAPPED_KEY_FILE = "db.key.wrapped"

    @Volatile
    private var libraryLoaded = false

    fun passphraseProvider(context: Context): DatabasePassphraseProvider =
        DatabasePassphraseProvider(
            wrappedFile = File(context.noBackupFilesDir, WRAPPED_KEY_FILE),
            wrapper = AndroidKeystoreKeyWrapper(),
        )

    fun open(
        context: Context,
        passphrases: DatabasePassphraseProvider = passphraseProvider(context),
        queryContext: CoroutineContext = Dispatchers.IO,
    ): AppDatabase {
        loadSqlCipher()
        val appContext = context.applicationContext
        // A database file without a stored key can never be opened again: start clean rather than fail forever.
        if (!passphrases.exists) startClean(appContext)
        return open(appContext, SQLCipherDriver(passphrases.getOrCreate(), null, null), queryContext)
    }

    /** Apart from the key and the library, so JVM tests can open a file with a driver that loads there. */
    internal fun open(appContext: Context, driver: SQLiteDriver, queryContext: CoroutineContext = Dispatchers.IO): AppDatabase {
        val file = appContext.getDatabasePath(AppDatabase.FILE_NAME)
        if (file.exists() && versionOf(file, driver) != AppDatabase.VERSION) startClean(appContext)
        return Room.databaseBuilder(appContext, AppDatabase::class.java, AppDatabase.FILE_NAME)
            .setDriver(driver)
            .setQueryCoroutineContext(queryContext)
            .build()
    }

    /**
     * The version Room wrote in the file, in one transaction with the tables; 0 when the process died before that. Null
     * when the file's first page cannot be decrypted with the phone's key: like a file without a key, it never can be.
     * Any other failure (a full disk, a locked file) is thrown, deletes nothing and is tried again at the next use.
     */
    private fun versionOf(file: File, driver: SQLiteDriver): Int? {
        val connection = try {
            driver.open(file.path)
        } catch (_: SQLiteNotADatabaseException) {
            return null
        }
        try {
            val statement = connection.prepare("PRAGMA user_version")
            try {
                statement.step()
                return statement.getLong(0).toInt()
            } finally {
                statement.close()
            }
        } finally {
            connection.close()
        }
    }

    /** The cursor goes first: a process killed in between finds the old file again and does both. */
    private fun startClean(appContext: Context) {
        PrefsBackfillCursorStore(appContext).forget()
        appContext.deleteDatabase(AppDatabase.FILE_NAME)
    }

    private fun loadSqlCipher() {
        if (libraryLoaded) return
        synchronized(this) {
            if (!libraryLoaded) {
                System.loadLibrary("sqlcipher")
                libraryLoaded = true
            }
        }
    }
}
