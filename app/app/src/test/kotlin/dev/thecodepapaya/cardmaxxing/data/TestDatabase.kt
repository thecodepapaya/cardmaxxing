package dev.thecodepapaya.cardmaxxing.data

import android.content.Context
import android.content.ContextWrapper
import androidx.room3.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import kotlinx.coroutines.Dispatchers

/**
 * The real [AppDatabase] schema and DAOs on an in-memory database, for JVM unit tests. The driver is SQLite bundled
 * for the JVM, not SQLCipher (which needs a device); Room's own transaction handling is the same code either way,
 * except where noted in [RoomTransactionTest].
 */
object TestDatabase {
    fun open(context: Context = ContextWrapper(null)): AppDatabase =
        Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .setDriver(BundledSQLiteDriver())
            .setQueryCoroutineContext(Dispatchers.IO)
            .build()
}
