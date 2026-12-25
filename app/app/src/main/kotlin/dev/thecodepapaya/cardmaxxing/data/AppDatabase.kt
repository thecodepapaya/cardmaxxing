package dev.thecodepapaya.cardmaxxing.data

import androidx.room3.Database
import androidx.room3.RoomDatabase
import androidx.room3.migration.Migration
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.execSQL

/**
 * The phone's single SQLCipher-encrypted database (D33). Tables and lifetimes: phone-data-model.md section 10.
 * Build it with [DatabaseFactory]; never open it without the SQLCipher driver.
 */
@Database(
    entities = [
        InstrumentEntity::class,
        RawSmsEntity::class,
        ManualEntryEntity::class,
        EventEntity::class,
        TemplateEntity::class,
        TemplateSenderEntity::class,
        TemplateStateEntity::class,
        ReviewItemEntity::class,
        BalanceAnchorEntity::class,
        BillingCycleEstimateEntity::class,
        CatalogSnapshotEntity::class,
        SyncStateEntity::class,
        CategoryOverrideEntity::class,
        LearnedSenderEntity::class,
    ],
    version = 3,
    exportSchema = false,
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun instrumentDao(): InstrumentDao
    abstract fun rawSmsDao(): RawSmsDao
    abstract fun manualEntryDao(): ManualEntryDao
    abstract fun eventDao(): EventDao
    abstract fun templateDao(): TemplateDao
    abstract fun reviewQueueDao(): ReviewQueueDao
    abstract fun balanceAnchorDao(): BalanceAnchorDao
    abstract fun billingCycleEstimateDao(): BillingCycleEstimateDao
    abstract fun catalogSnapshotDao(): CatalogSnapshotDao
    abstract fun syncStateDao(): SyncStateDao
    abstract fun categoryOverrideDao(): CategoryOverrideDao
    abstract fun learnedSenderDao(): LearnedSenderDao

    companion object {
        const val FILE_NAME = "cardmaxxing.db"

        /** Version 2 adds category_overrides (user data). Nothing else changes, so existing data is kept. */
        val MIGRATION_1_2: Migration = object : Migration(1, 2) {
            override suspend fun migrate(connection: SQLiteConnection) {
                connection.execSQL(
                    "CREATE TABLE IF NOT EXISTS `category_overrides` (`merchant_key` TEXT NOT NULL, `category` TEXT, " +
                        "`updated_at` INTEGER NOT NULL, PRIMARY KEY(`merchant_key`))",
                )
            }
        }

        /**
         * Version 3 (P34, P36): the instrument columns for cards the catalog does not list, and learned_senders. Columns
         * are only added, each null or with a default, so no row is rewritten: ids, issuer ids (a null one too) and
         * every other value stay as they were.
         */
        val MIGRATION_2_3: Migration = object : Migration(2, 3) {
            override suspend fun migrate(connection: SQLiteConnection) {
                listOf(
                    "`bank_name` TEXT",
                    "`card_name` TEXT",
                    "`network` TEXT",
                    "`unlisted` INTEGER NOT NULL DEFAULT 0",
                    "`credit_limit` INTEGER",
                    "`due_day_override` INTEGER",
                    "`declined_product_ids` TEXT NOT NULL DEFAULT '[]'",
                    "`counted_senders` TEXT NOT NULL DEFAULT '[]'",
                ).forEach { column -> connection.execSQL("ALTER TABLE `instruments` ADD COLUMN $column") }
                connection.execSQL(
                    "CREATE TABLE IF NOT EXISTS `learned_senders` (`key` TEXT NOT NULL, `first_seen_at` INTEGER NOT NULL, " +
                        "`last_seen_at` INTEGER NOT NULL, `message_count` INTEGER NOT NULL, PRIMARY KEY(`key`))",
                )
            }
        }

        /** Every migration, in order; DatabaseFactory registers them. */
        val MIGRATIONS: Array<Migration> = arrayOf(MIGRATION_1_2, MIGRATION_2_3)
    }
}
