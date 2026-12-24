package dev.thecodepapaya.cardmaxxing.data

import androidx.room3.Dao
import androidx.room3.Insert
import androidx.room3.OnConflictStrategy
import androidx.room3.Query
import androidx.room3.Upsert
import kotlinx.coroutines.flow.Flow

@Dao
interface InstrumentDao {
    @Query("SELECT * FROM instruments ORDER BY archived, discovered_at, id")
    fun observeAll(): Flow<List<InstrumentEntity>>

    @Query("SELECT * FROM instruments ORDER BY archived, discovered_at, id")
    suspend fun getAll(): List<InstrumentEntity>

    @Query("SELECT * FROM instruments WHERE id = :id")
    suspend fun get(id: String): InstrumentEntity?

    @Query("SELECT * FROM instruments WHERE issuer_id IS :issuerId AND kind = :kind AND last4 = :last4")
    suspend fun findByIdentity(issuerId: String?, kind: String, last4: String): InstrumentEntity?

    /** ABORT on the (issuer_id, kind, last4) unique index: identity clashes are a caller bug. */
    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(entity: InstrumentEntity)

    @Upsert
    suspend fun upsert(entity: InstrumentEntity)

    @Query("UPDATE instruments SET product_id = :productId WHERE id = :id")
    suspend fun setProduct(id: String, productId: String?): Int

    @Query("UPDATE instruments SET archived = :archived WHERE id = :id")
    suspend fun setArchived(id: String, archived: Boolean): Int

    @Query(
        "DELETE FROM instruments WHERE id = :id AND product_id IS NULL AND nickname IS NULL AND card_since IS NULL " +
            "AND statement_day_override IS NULL AND archived = 0 " +
            "AND NOT EXISTS (SELECT 1 FROM events WHERE instrument_id = :id)",
    )
    suspend fun deleteIfUnused(id: String): Int
}

@Dao
interface RawSmsDao {
    @Query("SELECT * FROM raw_sms WHERE id = :id")
    suspend fun get(id: String): RawSmsEntity?

    @Query("SELECT * FROM raw_sms WHERE id IN (:ids) ORDER BY received_at, id")
    suspend fun getMany(ids: List<String>): List<RawSmsEntity>

    @Query("SELECT EXISTS(SELECT 1 FROM raw_sms WHERE id = :id)")
    suspend fun exists(id: String): Boolean

    /** Returns -1 when a row with that id already exists (the message was stored before). */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIfAbsent(entity: RawSmsEntity): Long

    @Upsert
    suspend fun upsert(entity: RawSmsEntity)

    @Query("SELECT * FROM raw_sms WHERE status IN (:statuses) ORDER BY received_at, id")
    suspend fun withStatus(statuses: List<String>): List<RawSmsEntity>

    @Query("SELECT * FROM raw_sms WHERE template_id IN (:templateIds) ORDER BY received_at, id")
    suspend fun parsedByTemplates(templateIds: List<String>): List<RawSmsEntity>

    @Query("SELECT * FROM raw_sms ORDER BY received_at, id")
    suspend fun getAll(): List<RawSmsEntity>

    @Query("SELECT COUNT(*) FROM raw_sms")
    fun observeCount(): Flow<Int>
}

@Dao
interface ManualEntryDao {
    @Query("SELECT * FROM manual_entries ORDER BY created_at, id")
    suspend fun getAll(): List<ManualEntryEntity>

    @Query("SELECT * FROM manual_entries WHERE id = :id")
    suspend fun get(id: String): ManualEntryEntity?

    @Upsert
    suspend fun upsert(entity: ManualEntryEntity)

    @Query("DELETE FROM manual_entries WHERE id = :id")
    suspend fun delete(id: String): Int
}

@Dao
interface EventDao {
    @Query("SELECT * FROM events ORDER BY occurred_at, id")
    fun observeAll(): Flow<List<EventEntity>>

    @Query("SELECT * FROM events ORDER BY occurred_at, id")
    suspend fun getAll(): List<EventEntity>

    @Query("SELECT * FROM events WHERE duplicate_of IS NULL ORDER BY occurred_at, id")
    suspend fun getAllNotDuplicate(): List<EventEntity>

    @Query(
        "SELECT * FROM events WHERE instrument_id = :instrumentId AND local_date BETWEEN :startDate AND :endDate " +
            "ORDER BY occurred_at, id",
    )
    suspend fun forInstrumentBetween(instrumentId: String, startDate: String, endDate: String): List<EventEntity>

    @Query("SELECT * FROM events WHERE raw_sms_id = :rawSmsId ORDER BY id")
    suspend fun forRawSms(rawSmsId: String): List<EventEntity>

    @Query("SELECT * FROM events WHERE source = :source AND type IN (:types) ORDER BY occurred_at, id")
    suspend fun withSourceAndTypes(source: String, types: List<String>): List<EventEntity>

    @Upsert
    suspend fun upsertAll(entities: List<EventEntity>)

    @Query("DELETE FROM events WHERE raw_sms_id = :rawSmsId")
    suspend fun deleteForRawSms(rawSmsId: String): Int

    @Query("DELETE FROM events WHERE id = :id")
    suspend fun delete(id: String): Int

    @Query("DELETE FROM events WHERE source = :source")
    suspend fun deleteBySource(source: String): Int

    @Query("UPDATE events SET duplicate_of = NULL")
    suspend fun clearDuplicates()

    @Query("UPDATE events SET duplicate_of = :keptId WHERE id = :id")
    suspend fun markDuplicate(id: String, keptId: String): Int
}

@Dao
interface TemplateDao {
    @Query("SELECT * FROM templates ORDER BY priority DESC, id")
    suspend fun getAll(): List<TemplateEntity>

    @Query("SELECT * FROM templates WHERE id = :id")
    suspend fun get(id: String): TemplateEntity?

    @Query(
        "SELECT t.* FROM templates t JOIN template_senders s ON s.template_id = t.id " +
            "WHERE s.sender_key = :senderKey ORDER BY t.priority DESC, t.id",
    )
    suspend fun forSender(senderKey: String): List<TemplateEntity>

    @Query("SELECT id FROM templates WHERE status = :status")
    suspend fun idsWithStatus(status: String): List<String>

    @Upsert
    suspend fun upsert(entity: TemplateEntity)

    @Query("DELETE FROM template_senders WHERE template_id = :templateId")
    suspend fun deleteSenders(templateId: String): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertSenders(entities: List<TemplateSenderEntity>)

    @Query("SELECT * FROM template_state WHERE template_id = :templateId")
    suspend fun getState(templateId: String): TemplateStateEntity?

    @Query("SELECT * FROM template_state WHERE template_id IN (:templateIds)")
    suspend fun getStates(templateIds: List<String>): List<TemplateStateEntity>

    /** Keeps an existing row: first_seen_at is set once. */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertStateIfAbsent(entity: TemplateStateEntity): Long

    @Upsert
    suspend fun upsertState(entity: TemplateStateEntity)
}

@Dao
interface ReviewQueueDao {
    @Query("SELECT * FROM review_queue WHERE resolved_at IS NULL ORDER BY created_at, raw_sms_id")
    fun observeOpen(): Flow<List<ReviewItemEntity>>

    @Query("SELECT * FROM review_queue WHERE resolved_at IS NULL ORDER BY created_at, raw_sms_id")
    suspend fun getOpen(): List<ReviewItemEntity>

    @Query("SELECT * FROM review_queue WHERE resolved_at IS NULL AND reason IN (:reasons) ORDER BY created_at, raw_sms_id")
    suspend fun getOpenWithReasons(reasons: List<String>): List<ReviewItemEntity>

    @Query("SELECT * FROM review_queue WHERE raw_sms_id = :rawSmsId")
    suspend fun get(rawSmsId: String): ReviewItemEntity?

    @Upsert
    suspend fun upsert(entity: ReviewItemEntity)

    @Query("UPDATE review_queue SET resolved_at = :resolvedAt, resolution = :resolution WHERE raw_sms_id = :rawSmsId")
    suspend fun resolve(rawSmsId: String, resolvedAt: Long, resolution: String): Int

    @Query("DELETE FROM review_queue WHERE raw_sms_id = :rawSmsId")
    suspend fun delete(rawSmsId: String): Int
}

@Dao
interface BalanceAnchorDao {
    @Query("SELECT * FROM balance_anchors ORDER BY instrument_id, kind")
    fun observeAll(): Flow<List<BalanceAnchorEntity>>

    @Query("SELECT * FROM balance_anchors ORDER BY instrument_id, kind")
    suspend fun getAll(): List<BalanceAnchorEntity>

    @Query("DELETE FROM balance_anchors")
    suspend fun deleteAll()

    @Upsert
    suspend fun upsertAll(entities: List<BalanceAnchorEntity>)
}

@Dao
interface BillingCycleEstimateDao {
    @Query("SELECT * FROM billing_cycle_estimates ORDER BY instrument_id")
    fun observeAll(): Flow<List<BillingCycleEstimateEntity>>

    @Query("SELECT * FROM billing_cycle_estimates WHERE instrument_id = :instrumentId")
    suspend fun get(instrumentId: String): BillingCycleEstimateEntity?

    @Query("SELECT * FROM billing_cycle_estimates ORDER BY instrument_id")
    suspend fun getAll(): List<BillingCycleEstimateEntity>

    @Upsert
    suspend fun upsertAll(entities: List<BillingCycleEstimateEntity>)

    @Query("DELETE FROM billing_cycle_estimates")
    suspend fun deleteAll()
}

@Dao
interface CatalogSnapshotDao {
    @Query("SELECT * FROM catalog_snapshots WHERE active = 1 LIMIT 1")
    suspend fun active(): CatalogSnapshotEntity?

    @Query("SELECT * FROM catalog_snapshots ORDER BY version DESC")
    suspend fun getAll(): List<CatalogSnapshotEntity>

    @Upsert
    suspend fun upsert(entity: CatalogSnapshotEntity)

    @Query("UPDATE catalog_snapshots SET active = 0 WHERE version != :version")
    suspend fun deactivateAllExcept(version: Long)

    @Query("UPDATE catalog_snapshots SET active = 1 WHERE version = :version")
    suspend fun activate(version: Long): Int

    @Query("DELETE FROM catalog_snapshots WHERE version NOT IN (:keep)")
    suspend fun deleteAllExcept(keep: List<Long>): Int
}

@Dao
interface SyncStateDao {
    @Query("SELECT value FROM sync_state WHERE `key` = :key")
    suspend fun get(key: String): String?

    @Query("SELECT value FROM sync_state WHERE `key` = :key")
    fun observe(key: String): Flow<String?>

    @Upsert
    suspend fun put(entity: SyncStateEntity)

    @Query("DELETE FROM sync_state WHERE `key` = :key")
    suspend fun delete(key: String): Int
}

@Dao
interface CategoryOverrideDao {
    @Query("SELECT * FROM category_overrides ORDER BY merchant_key")
    suspend fun getAll(): List<CategoryOverrideEntity>

    @Query("SELECT * FROM category_overrides WHERE merchant_key = :merchantKey")
    suspend fun get(merchantKey: String): CategoryOverrideEntity?

    @Upsert
    suspend fun upsert(entity: CategoryOverrideEntity)

    @Query("DELETE FROM category_overrides WHERE merchant_key = :merchantKey")
    suspend fun delete(merchantKey: String): Int
}
