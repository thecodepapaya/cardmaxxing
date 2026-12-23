package app.cccompare.android.ui.source

import androidx.room3.withWriteTransaction
import app.cccompare.android.data.DataModule
import app.cccompare.core.model.Event
import app.cccompare.core.model.Instrument
import app.cccompare.core.model.InstrumentId
import app.cccompare.core.model.ManualEntry
import app.cccompare.core.model.ParseStatus
import app.cccompare.core.model.RawSms
import app.cccompare.core.model.RawSmsId
import app.cccompare.core.model.ReviewItem
import app.cccompare.core.model.ReviewReason
import app.cccompare.core.model.ReviewResolution
import java.time.Instant
import kotlinx.coroutines.flow.Flow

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

    /** Resolves the review item and marks its message DISMISSED, in one transaction. */
    suspend fun dismiss(id: RawSmsId, at: Instant)

    fun observeLastDailySyncAt(): Flow<Instant?>
    suspend fun templateSetVersion(): Long
    suspend fun templateCount(): Int
    suspend fun catalogVersion(): Long?
}

/** [UiStore] over the data package's repositories. */
class RepositoryUiStore(private val data: DataModule) : UiStore {
    override fun observeInstruments(): Flow<List<Instrument>> = data.instruments.observeAll()
    override suspend fun instrument(id: InstrumentId): Instrument? = data.instruments.get(id)
    override suspend fun saveInstrument(instrument: Instrument) = data.instruments.save(instrument)
    override suspend fun setProduct(id: InstrumentId, productId: String?) { data.instruments.setProduct(id, productId) }
    override suspend fun setArchived(id: InstrumentId, archived: Boolean) { data.instruments.setArchived(id, archived) }

    override fun observeEvents(): Flow<List<Event>> = data.events.observeAll()
    override suspend fun saveManual(entry: ManualEntry) = data.events.saveManual(entry)

    override fun observeOpenReview(): Flow<List<ReviewItem>> = data.reviewQueue.observeOpen()
    override suspend fun reviewItem(id: RawSmsId): ReviewItem? = data.reviewQueue.get(id)
    override suspend fun rawSms(id: RawSmsId): RawSms? = data.rawSms.get(id)
    override suspend fun rawSms(ids: List<RawSmsId>): List<RawSms> = data.rawSms.getMany(ids)

    override suspend fun setReviewReason(id: RawSmsId, reason: ReviewReason) {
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
        data.database.withWriteTransaction<Unit> {
            data.reviewQueue.resolve(id, ReviewResolution.DISMISSED, at)
            data.rawSms.get(id)?.let { data.rawSms.update(it.copy(status = ParseStatus.DISMISSED)) }
        }
    }

    override fun observeLastDailySyncAt(): Flow<Instant?> = data.syncState.observeLastDailySyncAt()
    override suspend fun templateSetVersion(): Long = data.syncState.templateSetVersion()
    override suspend fun templateCount(): Int = data.templates.all().size
    override suspend fun catalogVersion(): Long? = data.syncState.catalogVersion()
}
