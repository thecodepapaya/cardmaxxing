package dev.thecodepapaya.cardmaxxing.data

import androidx.room3.ColumnInfo
import androidx.room3.Dao
import androidx.room3.Insert
import androidx.room3.OnConflictStrategy
import androidx.room3.Query
import androidx.room3.Update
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

    @Query("SELECT * FROM instruments WHERE issuer_id = :issuerId ORDER BY discovered_at, id")
    suspend fun withIssuer(issuerId: String): List<InstrumentEntity>

    /** How many different messages gave the instrument an event. */
    @Query("SELECT COUNT(DISTINCT raw_sms_id) FROM events WHERE instrument_id = :id AND source = 'sms'")
    suspend fun smsMessageCount(id: String): Int

    /** A product ends "a different card of this bank": unlisted is false whenever product_id is set (Instrument KDoc). */
    @Query(
        "UPDATE instruments SET product_id = :productId, " +
            "unlisted = CASE WHEN :productId IS NULL THEN unlisted ELSE 0 END WHERE id = :id",
    )
    suspend fun setProduct(id: String, productId: String?): Int

    @Query("UPDATE instruments SET archived = :archived WHERE id = :id")
    suspend fun setArchived(id: String, archived: Boolean): Int

    /**
     * Plain UPDATE by id, never DELETE-and-INSERT: events reference the row. Fails on the unique index when another row
     * has the new identity; InstrumentMerger checks first.
     */
    @Update
    suspend fun update(entity: InstrumentEntity): Int

    /** Only for the row a merge leaves behind, once nothing references it. */
    @Query("DELETE FROM instruments WHERE id = :id")
    suspend fun delete(id: String): Int

    /** Nothing the user set (any field of section 3) and no event. */
    @Query(
        "DELETE FROM instruments WHERE id = :id AND product_id IS NULL AND nickname IS NULL AND card_since IS NULL " +
            "AND statement_day_override IS NULL AND archived = 0 " +
            "AND card_name IS NULL AND network IS NULL AND unlisted = 0 AND credit_limit IS NULL " +
            "AND due_day_override IS NULL AND declined_product_ids = '[]' " +
            "AND NOT EXISTS (SELECT 1 FROM events WHERE instrument_id = :id)",
    )
    suspend fun deleteIfUnused(id: String): Int
}

/** One row of [RawSmsDao.texts]. */
data class RawSmsText(
    val id: String,
    @ColumnInfo(name = "sender_key") val senderKey: String,
    @ColumnInfo(name = "received_at") val receivedAt: Long,
    val body: String,
)

/** One row of [RawSmsDao.arrivals]. */
data class RawSmsArrival(
    val id: String,
    @ColumnInfo(name = "sender_key") val senderKey: String,
    @ColumnInfo(name = "received_at") val receivedAt: Long,
)

/** One card and one sender whose messages gave it an event ([EventDao.localCardSenders]). */
data class CardSender(
    @ColumnInfo(name = "instrument_id") val instrumentId: String,
    @ColumnInfo(name = "sender_key") val senderKey: String,
)

@Dao
interface RawSmsDao {
    @Query("SELECT * FROM raw_sms WHERE id = :id")
    suspend fun get(id: String): RawSmsEntity?

    @Query("SELECT * FROM raw_sms WHERE id IN (:ids) ORDER BY received_at, id")
    suspend fun getMany(ids: List<String>): List<RawSmsEntity>

    @Query("SELECT EXISTS(SELECT 1 FROM raw_sms WHERE id = :id)")
    suspend fun exists(id: String): Boolean

    @Query("SELECT EXISTS(SELECT 1 FROM raw_sms WHERE sender_key = :senderKey AND received_at BETWEEN :from AND :to AND body = :body)")
    suspend fun hasText(senderKey: String, body: String, from: Long, to: Long): Boolean

    /** Returns -1 when a row with that id already exists (the message was stored before). */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIfAbsent(entity: RawSmsEntity): Long

    @Upsert
    suspend fun upsert(entity: RawSmsEntity)

    @Query("SELECT * FROM raw_sms WHERE status IN (:statuses) ORDER BY received_at, id")
    suspend fun withStatus(statuses: List<String>): List<RawSmsEntity>

    @Query("SELECT * FROM raw_sms WHERE template_id IN (:templateIds) ORDER BY received_at, id")
    suspend fun parsedByTemplates(templateIds: List<String>): List<RawSmsEntity>

    @Query("SELECT * FROM raw_sms WHERE status = :status AND parsed_by = :parsedBy ORDER BY received_at, id")
    suspend fun parsedBy(status: String, parsedBy: String): List<RawSmsEntity>

    @Query("SELECT * FROM raw_sms WHERE status = :status AND parsed_by = :parsedBy AND sender_key IN (:senderKeys) ORDER BY received_at, id")
    suspend fun parsedByFrom(status: String, parsedBy: String, senderKeys: List<String>): List<RawSmsEntity>

    @Query("SELECT * FROM raw_sms WHERE sender_key = :senderKey ORDER BY received_at, id")
    suspend fun fromSender(senderKey: String): List<RawSmsEntity>

    /** Who sent the messages and when they came, without their text. */
    @Query("SELECT id, sender_key, received_at FROM raw_sms WHERE id IN (:ids)")
    suspend fun arrivals(ids: List<String>): List<RawSmsArrival>

    /** The text of every message of these senders but those in [except]. */
    @Query("SELECT id, sender_key, received_at, body FROM raw_sms WHERE sender_key IN (:senderKeys) AND status != :except")
    suspend fun texts(senderKeys: List<String>, except: String): List<RawSmsText>

    /** Only a message nothing was read from: one that is parsed or dismissed stays. */
    @Query("DELETE FROM raw_sms WHERE id = :id AND status IN (:statuses)")
    suspend fun delete(id: String, statuses: List<String>): Int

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

    @Query("UPDATE manual_entries SET payload_json = :payloadJson WHERE id = :id")
    suspend fun setPayload(id: String, payloadJson: String): Int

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

    @Query("SELECT * FROM events WHERE instrument_id = :instrumentId ORDER BY occurred_at, id")
    suspend fun forInstrument(instrumentId: String): List<EventEntity>

    /** Moves one event to another instrument; [payloadJson] is the event with the same change. Marks are kept. */
    @Query("UPDATE events SET instrument_id = :instrumentId, payload_json = :payloadJson WHERE id = :id")
    suspend fun setInstrument(id: String, instrumentId: String, payloadJson: String): Int

    @Query("SELECT * FROM events WHERE raw_sms_id = :rawSmsId ORDER BY id")
    suspend fun forRawSms(rawSmsId: String): List<EventEntity>

    @Query("SELECT * FROM events WHERE source = :source AND type IN (:types) ORDER BY occurred_at, id")
    suspend fun withSourceAndTypes(source: String, types: List<String>): List<EventEntity>

    /** The senders whose messages gave each card with a local issuer key (`sender:`) an event. */
    @Query(
        "SELECT DISTINCT e.instrument_id AS instrument_id, r.sender_key AS sender_key FROM events e " +
            "JOIN raw_sms r ON r.id = e.raw_sms_id JOIN instruments i ON i.id = e.instrument_id " +
            "WHERE i.issuer_id LIKE 'sender:%' ORDER BY e.instrument_id, r.sender_key",
    )
    suspend fun localCardSenders(): List<CardSender>

    /** The senders whose messages gave one card an event. */
    @Query("SELECT DISTINCT r.sender_key FROM events e JOIN raw_sms r ON r.id = e.raw_sms_id WHERE e.instrument_id = :instrumentId")
    suspend fun sendersOf(instrumentId: String): List<String>

    @Upsert
    suspend fun upsertAll(entities: List<EventEntity>)

    @Query("DELETE FROM events WHERE raw_sms_id = :rawSmsId")
    suspend fun deleteForRawSms(rawSmsId: String): Int

    @Query("SELECT * FROM events WHERE id = :id")
    suspend fun get(id: String): EventEntity?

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

    @Query("SELECT * FROM balance_anchors WHERE instrument_id = :instrumentId ORDER BY kind")
    suspend fun forInstrument(instrumentId: String): List<BalanceAnchorEntity>

    @Query("DELETE FROM balance_anchors WHERE instrument_id = :instrumentId")
    suspend fun deleteForInstrument(instrumentId: String): Int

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

    @Query("DELETE FROM billing_cycle_estimates WHERE instrument_id = :instrumentId")
    suspend fun deleteForInstrument(instrumentId: String): Int

    @Query("DELETE FROM billing_cycle_estimates")
    suspend fun deleteAll()
}

@Dao
interface PackDao {
    /** Newest first. */
    @Query("SELECT version FROM packs ORDER BY version DESC")
    suspend fun versions(): List<Long>

    @Query("SELECT * FROM packs WHERE version = :version")
    suspend fun get(version: Long): PackEntity?

    @Upsert
    suspend fun put(entity: PackEntity)

    @Query("DELETE FROM packs WHERE version = :version")
    suspend fun delete(version: Long): Int

    @Query("DELETE FROM packs WHERE version NOT IN (:keep)")
    suspend fun deleteAllExcept(keep: List<Long>): Int

    @Upsert
    suspend fun putPart(entity: PackPartEntity)

    @Query("SELECT length(content) FROM pack_parts WHERE sha256 = :sha256")
    suspend fun partSize(sha256: String): Int?

    /** [length] bytes from [from], counted from 1. */
    @Query("SELECT substr(content, :from, :length) FROM pack_parts WHERE sha256 = :sha256")
    suspend fun partPiece(sha256: String, from: Int, length: Int): ByteArray?

    @Query("DELETE FROM pack_parts WHERE sha256 NOT IN (:keep)")
    suspend fun deletePartsExcept(keep: Set<String>): Int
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

@Dao
interface RupeeAmountDao {
    @Query("SELECT * FROM rupee_amounts ORDER BY event_id")
    fun observeAll(): Flow<List<RupeeAmountEntity>>

    @Query("SELECT * FROM rupee_amounts ORDER BY event_id")
    suspend fun getAll(): List<RupeeAmountEntity>

    @Upsert
    suspend fun upsert(entity: RupeeAmountEntity)

    @Query("DELETE FROM rupee_amounts WHERE event_id = :eventId")
    suspend fun delete(eventId: String): Int
}

@Dao
interface RupeeEstimateDao {
    @Query("SELECT * FROM rupee_estimates ORDER BY event_id")
    fun observeAll(): Flow<List<RupeeEstimateEntity>>

    @Query("SELECT * FROM rupee_estimates ORDER BY event_id")
    suspend fun getAll(): List<RupeeEstimateEntity>

    @Upsert
    suspend fun upsertAll(entities: List<RupeeEstimateEntity>)

    @Query("DELETE FROM rupee_estimates WHERE event_id = :eventId")
    suspend fun delete(eventId: String): Int
}

@Dao
interface SaidSpendDao {
    @Query("SELECT event_id FROM said_spends ORDER BY event_id")
    fun observeIds(): Flow<List<String>>

    @Upsert
    suspend fun upsert(entity: SaidSpendEntity)

    /** With the answers given on events that have since been marked as duplicates of [eventId]: they hold for it (8.2). */
    @Query("DELETE FROM said_spends WHERE event_id = :eventId OR event_id IN (SELECT id FROM events WHERE duplicate_of = :eventId)")
    suspend fun delete(eventId: String): Int
}

@Dao
interface AccountAnswerDao {
    @Query("SELECT * FROM account_answers ORDER BY updated_at DESC, issuer_id, ending")
    fun observeAll(): Flow<List<AccountAnswerEntity>>

    @Query("SELECT * FROM account_answers WHERE issuer_id = :issuerId AND ending = :ending")
    suspend fun get(issuerId: String, ending: String): AccountAnswerEntity?

    @Upsert
    suspend fun upsert(entity: AccountAnswerEntity)

    @Query("DELETE FROM account_answers WHERE issuer_id = :issuerId AND ending = :ending")
    suspend fun delete(issuerId: String, ending: String): Int

    /** Of answers and of open or settled questions. */
    @Query("SELECT issuer_id FROM account_answers UNION SELECT account_issuer_id FROM review_queue WHERE account_issuer_id IS NOT NULL")
    suspend fun issuerKeys(): List<String>

    @Query("INSERT OR IGNORE INTO account_answers (issuer_id, ending, mine, updated_at) SELECT :to, ending, mine, updated_at FROM account_answers WHERE issuer_id = :from")
    suspend fun moveAnswers(from: String, to: String)

    @Query("DELETE FROM account_answers WHERE issuer_id = :issuerId")
    suspend fun deleteOf(issuerId: String): Int

    @Query("UPDATE review_queue SET account_issuer_id = :to WHERE account_issuer_id = :from")
    suspend fun moveQuestions(from: String, to: String): Int
}

@Dao
interface LearnedSenderDao {
    @Query("SELECT `key` FROM learned_senders ORDER BY `key`")
    suspend fun keys(): List<String>

    @Query("SELECT * FROM learned_senders ORDER BY `key`")
    suspend fun getAll(): List<LearnedSenderEntity>

    /** Returns -1 when the key is already there. */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIfAbsent(entity: LearnedSenderEntity): Long

    /** One more message; the first and last times only ever widen, whatever order messages are read in. */
    @Query(
        "UPDATE learned_senders SET message_count = message_count + 1, " +
            "first_seen_at = MIN(first_seen_at, :seenAt), last_seen_at = MAX(last_seen_at, :seenAt) WHERE `key` = :key",
    )
    suspend fun countMessage(key: String, seenAt: Long): Int
}
