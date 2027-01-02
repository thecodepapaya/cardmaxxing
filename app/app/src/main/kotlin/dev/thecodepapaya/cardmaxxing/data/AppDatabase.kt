package dev.thecodepapaya.cardmaxxing.data

import androidx.room3.Database
import androidx.room3.RoomDatabase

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
        PackEntity::class,
        PackPartEntity::class,
        SyncStateEntity::class,
        CategoryOverrideEntity::class,
        LearnedSenderEntity::class,
        RupeeAmountEntity::class,
        RupeeEstimateEntity::class,
        SaidSpendEntity::class,
        AccountAnswerEntity::class,
    ],
    version = AppDatabase.VERSION,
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
    abstract fun packDao(): PackDao
    abstract fun syncStateDao(): SyncStateDao
    abstract fun categoryOverrideDao(): CategoryOverrideDao
    abstract fun learnedSenderDao(): LearnedSenderDao
    abstract fun rupeeAmountDao(): RupeeAmountDao
    abstract fun rupeeEstimateDao(): RupeeEstimateDao
    abstract fun saidSpendDao(): SaidSpendDao
    abstract fun accountAnswerDao(): AccountAnswerDao

    companion object {
        const val FILE_NAME = "cardmaxxing.db"

        /** Raise it with any change to a table. A phone with another version starts clean ([DatabaseFactory]); there are no migrations. */
        const val VERSION = 10
    }
}
