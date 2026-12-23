package dev.thecodepapaya.cardmaxxing.data

import android.content.Context
import androidx.room3.Room
import dev.thecodepapaya.cardmaxxing.data.security.AndroidKeystoreKeyWrapper
import dev.thecodepapaya.cardmaxxing.data.security.DatabasePassphraseProvider
import java.io.File
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.Dispatchers
import net.zetetic.database.sqlcipher.driver.SQLCipherDriver

/**
 * Opens [AppDatabase] on SQLCipher (D33): Room 3 with SQLCipher's SQLiteDriver, keyed by a random passphrase that is
 * generated on first run and stored only wrapped by an Android Keystore key, under noBackupFilesDir.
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
        if (!passphrases.exists) appContext.deleteDatabase(AppDatabase.FILE_NAME)
        val key = passphrases.getOrCreate()
        val driver = SQLCipherDriver(key, null, null)
        return Room.databaseBuilder(appContext, AppDatabase::class.java, AppDatabase.FILE_NAME)
            .setDriver(driver)
            .setQueryCoroutineContext(queryContext)
            .addMigrations(*AppDatabase.MIGRATIONS)
            .build()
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
