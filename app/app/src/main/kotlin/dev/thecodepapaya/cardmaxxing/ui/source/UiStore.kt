package dev.thecodepapaya.cardmaxxing.ui.source

import androidx.room3.withWriteTransaction
import dev.thecodepapaya.cardmaxxing.data.DataModule
import dev.thecodepapaya.cardmaxxing.core.model.Event
import dev.thecodepapaya.cardmaxxing.core.model.Instrument
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentId
import dev.thecodepapaya.cardmaxxing.core.model.ManualEntry
import dev.thecodepapaya.cardmaxxing.core.model.ParseStatus
import dev.thecodepapaya.cardmaxxing.core.model.RawSms
import dev.thecodepapaya.cardmaxxing.core.model.RawSmsId
import dev.thecodepapaya.cardmaxxing.core.model.ReviewItem
import dev.thecodepapaya.cardmaxxing.core.model.ReviewReason
import dev.thecodepapaya.cardmaxxing.core.model.ReviewResolution
import java.time.Instant
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow

/**
 * The storage [RepositoryUiSource] reads and writes, kept narrow so the source's own logic (review join,
 * deduplication, cycles, balances, entitlements) is unit-tested over an in-memory fake. [RepositoryUiStore] is the
 * implementation over the data package.
 */
interface UiStore {
    fun observeInstruments(): Flow<List<Instrument>>
    suspend fun instrument(id: InstrumentId): Instrument?
    suspend fun saveInstrument(instrument: Instrument)
    suspend fun setProduct(id: InstrumentId, productId: String?)
    suspend fun setArchived(id: InstrumentId, archived: Boolean)

    /** Every event, SMS-derived and manual, duplicates included. */
    fun observeEvents(): Flow<List<Event>>
    suspend fun saveManual(entry: ManualEntry)

    fun observeOpenReview(): Flow<List<ReviewItem>>
    suspend fun reviewItem(id: RawSmsId): ReviewItem?
    suspend fun rawSms(id: RawSmsId): RawSms?
    suspend fun rawSms(ids: List<RawSmsId>): List<RawSms>

    /** Changes an open item's reason only. Unlike a pipeline re-queue, it does not count as a parse attempt. */
    suspend fun setReviewReason(id: RawSmsId, reason: ReviewReason)

    /**
     * Resolves the review item, marks its message DISMISSED and deletes the events derived from it (a parse may have
     * landed just before the tap), in one transaction. The message itself stays stored.
     */
    suspend fun dismiss(id: RawSmsId, at: Instant)

    fun observeLastDailySyncAt(): Flow<Instant?>
    suspend fun templateSetVersion(): Long
    suspend fun templateCount(): Int
    suspend fun catalogVersion(): Long?
}

/**
 * [UiStore] over the data package's repositories. The [DataModule] comes from [data], a suspending provider, so the
 * screens can be built on the main thread while the encrypted database is opened (SQLCipher load, Keystore unwrap)
 * on a background thread: nothing here touches the database until a flow is collected or a function is called.
 */
class RepositoryUiStore(private val data: suspend () -> DataModule) : UiStore {
    /** Over an already opened [DataModule]. */
    constructor(data: DataModule) : this({ data })

    private fun <T> observe(query: (DataModule) -> Flow<T>): Flow<T> = flow { emitAll(query(data())) }

    override fun observeInstruments(): Flow<List<Instrument>> = observe { it.instruments.observeAll() }
    override suspend fun instrument(id: InstrumentId): Instrument? = data().instruments.get(id)
    override suspend fun saveInstrument(instrument: Instrument) = data().instruments.save(instrument)
    override suspend fun setProduct(id: InstrumentId, productId: String?) { data().instruments.setProduct(id, productId) }
    override suspend fun setArchived(id: InstrumentId, archived: Boolean) { data().instruments.setArchived(id, archived) }

    override fun observeEvents(): Flow<List<Event>> = observe { it.events.observeAll() }
    override suspend fun saveManual(entry: ManualEntry) = data().events.saveManual(entry)

    override fun observeOpenReview(): Flow<List<ReviewItem>> = observe { it.reviewQueue.observeOpen() }
    override suspend fun reviewItem(id: RawSmsId): ReviewItem? = data().reviewQueue.get(id)
    override suspend fun rawSms(id: RawSmsId): RawSms? = data().rawSms.get(id)
    override suspend fun rawSms(ids: List<RawSmsId>): List<RawSms> = data().rawSms.getMany(ids)

    override suspend fun setReviewReason(id: RawSmsId, reason: ReviewReason) {
        val data = data()
        data.database.withWriteTransaction<Unit> {
            val item = data.reviewQueue.get(id)
            if (item != null && item.resolvedAt == null && item.reason != reason) {
                // ReviewQueueRepository.enqueue counts an attempt when the item exists; removing it first stores the
                // item exactly as given (attempts and createdAt kept). Both writes are in this one transaction.
                data.reviewQueue.remove(id)
                data.reviewQueue.enqueue(item.copy(reason = reason))
            }
        }
    }

    override suspend fun dismiss(id: RawSmsId, at: Instant) {
        val data = data()
        data.database.withWriteTransaction<Unit> {
            data.reviewQueue.resolve(id, ReviewResolution.DISMISSED, at)
            data.rawSms.get(id)?.let { data.rawSms.update(it.copy(status = ParseStatus.DISMISSED)) }
            data.events.replaceForRawSms(id, emptyList())
        }
    }

    override fun observeLastDailySyncAt(): Flow<Instant?> = observe { it.syncState.observeLastDailySyncAt() }
    override suspend fun templateSetVersion(): Long = data().syncState.templateSetVersion()
    override suspend fun templateCount(): Int = data().templates.all().size
    override suspend fun catalogVersion(): Long? = data().syncState.catalogVersion()
}
