package dev.thecodepapaya.cardmaxxing.ui.source

import androidx.room3.withWriteTransaction
import dev.thecodepapaya.cardmaxxing.data.DataModule
import dev.thecodepapaya.cardmaxxing.data.repository.RekeyResult
import dev.thecodepapaya.cardmaxxing.core.model.Event
import dev.thecodepapaya.cardmaxxing.core.model.EventId
import dev.thecodepapaya.cardmaxxing.core.model.Instrument
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentId
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentKind
import dev.thecodepapaya.cardmaxxing.core.model.ManualEntry
import dev.thecodepapaya.cardmaxxing.core.model.Paise
import dev.thecodepapaya.cardmaxxing.core.model.ParseStatus
import dev.thecodepapaya.cardmaxxing.core.model.RawSms
import dev.thecodepapaya.cardmaxxing.core.model.RawSmsId
import dev.thecodepapaya.cardmaxxing.core.model.ReviewItem
import dev.thecodepapaya.cardmaxxing.core.model.ReviewReason
import dev.thecodepapaya.cardmaxxing.core.model.ReviewResolution
import dev.thecodepapaya.cardmaxxing.core.model.UnprovenAccount
import dev.thecodepapaya.cardmaxxing.pack.CurrentPack
import java.time.Instant
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf

/**
 * The storage [RepositoryUiSource] reads and writes, kept narrow so the source's own logic (review join,
 * deduplication, cycles, balances, entitlements) is unit-tested over an in-memory fake. [RepositoryUiStore] is the
 * implementation over the data package.
 */
interface UiStore {
    fun observeInstruments(): Flow<List<Instrument>>
    suspend fun instrument(id: InstrumentId): Instrument?

    /** Every instrument as stored now, hidden ones included. */
    suspend fun instruments(): List<Instrument>
    suspend fun saveInstrument(instrument: Instrument)

    /**
     * Reads, changes and writes one instrument in one step, so two edits never lose each other's values. [change]
     * keeps the id and the identity (issuer key, kind, digits). Returns what is stored now, or null when there is no
     * such instrument.
     */
    suspend fun updateInstrument(id: InstrumentId, change: (Instrument) -> Instrument): Instrument?

    /** Sets or clears the product. Setting one also clears "not listed". */
    suspend fun setProduct(id: InstrumentId, productId: String?)

    /**
     * Gives instrument [id] the issuer key [issuerKey]; when another instrument already has that identity the two
     * become one (8.7, "Merge"). The result's id is the instrument that has the identity afterwards. [remember]: the user
     * named another bank and the card's messages are from the one it leaves, so that bank's next ones are to find it too.
     * [cardKind]: the user says it is the other kind of card.
     */
    suspend fun rekey(id: InstrumentId, issuerKey: String, remember: Boolean = false, cardKind: InstrumentKind? = null): RekeyResult

    /** The merges since the app started: the id that is gone to the id that was kept (InstrumentMerger.merged). */
    fun observeMerges(): Flow<Map<InstrumentId, InstrumentId>> = flowOf(emptyMap())

    /** Runs [block] as one write: all of it is stored or none of it, and no other writer comes in between. */
    suspend fun <T> transaction(block: suspend () -> T): T
    suspend fun setArchived(id: InstrumentId, archived: Boolean)

    /** Every event, SMS-derived and manual, duplicates included. */
    fun observeEvents(): Flow<List<Event>>

    /** The same events as stored now, for a decision made inside a [transaction]. */
    suspend fun events(): List<Event> = observeEvents().first()
    suspend fun saveManual(entry: ManualEntry)
    suspend fun deleteManual(id: EventId)

    /** Keeps or, with null, forgets the user's rupee value for an event in another currency. False when it has none to give (8.8). */
    suspend fun setRupees(id: EventId, amount: Paise?, at: Instant): Boolean = false

    /** The payments the user said are spends and no transfers of their own (8.2, P98). */
    fun observeSaidSpends(): Flow<Set<EventId>> = flowOf(emptySet())

    /** Keeps or forgets that payment [id] was a spend. False when there is no such payment. */
    suspend fun setSaidSpend(id: EventId, said: Boolean, at: Instant): Boolean = false

    fun observeOpenReview(): Flow<List<ReviewItem>>

    /** What the user answered to "Is this your account?" (8.7, P105), newest first: true for their own. */
    fun observeAccountAnswers(): Flow<Map<UnprovenAccount, Boolean>> = flowOf(emptyMap())
    suspend fun reviewItem(id: RawSmsId): ReviewItem?
    suspend fun rawSms(id: RawSmsId): RawSms?
    suspend fun rawSms(ids: List<RawSmsId>): List<RawSms>

    /** Sender key and arrival time of the stored messages [ids]; unknown ids are left out. The text is not needed. */
    suspend fun arrivals(ids: List<RawSmsId>): Map<RawSmsId, Pair<String, Instant>> =
        rawSms(ids).associate { it.id to (it.senderKey to it.receivedAt) }

    /** Changes an open item's reason only. Unlike a pipeline re-queue, it does not count as a parse attempt. */
    suspend fun setReviewReason(id: RawSmsId, reason: ReviewReason)

    /**
     * Resolves the review item, marks its message DISMISSED and deletes the events derived from it (a parse may have
     * landed just before the tap), in one transaction. The message itself stays stored.
     */
    suspend fun dismiss(id: RawSmsId, at: Instant)

    /** Sender keys a list installed here names or once named (8.7, "Own reports"). */
    fun observeListedSenders(): Flow<Set<String>> = flowOf(emptySet())

    /** The same keys as stored now, for a decision made inside a [transaction]. */
    suspend fun listedSenders(): Set<String> = observeListedSenders().first()

    fun observeLastDailySyncAt(): Flow<Instant?>

    /** The data pack in use now, its version and time, not what the database recorded: they differ until the store is loaded. */
    fun packVersion(): Long
    fun packCreatedAt(): Instant
    suspend fun templateCount(): Int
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
    override suspend fun instruments(): List<Instrument> = data().instruments.getAll()
    override suspend fun saveInstrument(instrument: Instrument) = data().instruments.save(instrument)
    override suspend fun updateInstrument(id: InstrumentId, change: (Instrument) -> Instrument): Instrument? =
        data().instruments.update(id, change)
    override suspend fun rekey(id: InstrumentId, issuerKey: String, remember: Boolean, cardKind: InstrumentKind?): RekeyResult =
        data().instrumentMerger.rekey(id, issuerKey, remember, cardKind)
    override fun observeListedSenders(): Flow<Set<String>> = observe { it.syncState.observeListedSenders() }
    override suspend fun listedSenders(): Set<String> = data().syncState.listedSenders()
    override fun observeMerges(): Flow<Map<InstrumentId, InstrumentId>> = observe { it.instrumentMerger.merged }
    override suspend fun <T> transaction(block: suspend () -> T): T {
        val data = data()
        return data.database.withWriteTransaction { block() }
    }
    override suspend fun setProduct(id: InstrumentId, productId: String?) { data().instruments.setProduct(id, productId) }
    override suspend fun setArchived(id: InstrumentId, archived: Boolean) { data().instruments.setArchived(id, archived) }

    override fun observeEvents(): Flow<List<Event>> = observe { it.events.observeAll() }
    override suspend fun events(): List<Event> = data().events.getAll()
    override suspend fun saveManual(entry: ManualEntry) = data().events.saveManual(entry)
    override suspend fun deleteManual(id: EventId) { data().events.deleteManual(id) }
    override suspend fun setRupees(id: EventId, amount: Paise?, at: Instant): Boolean = data().events.setRupees(id, amount, at)
    override fun observeSaidSpends(): Flow<Set<EventId>> = observe { it.events.observeSaidSpends() }
    override suspend fun setSaidSpend(id: EventId, said: Boolean, at: Instant): Boolean = data().events.setSaidSpend(id, said, at)

    override fun observeOpenReview(): Flow<List<ReviewItem>> = observe { it.reviewQueue.observeOpen() }
    override fun observeAccountAnswers(): Flow<Map<UnprovenAccount, Boolean>> = observe { it.accountAnswers.observeAll() }
    override suspend fun reviewItem(id: RawSmsId): ReviewItem? = data().reviewQueue.get(id)
    override suspend fun rawSms(id: RawSmsId): RawSms? = data().rawSms.get(id)
    override suspend fun rawSms(ids: List<RawSmsId>): List<RawSms> = data().rawSms.getMany(ids)
    override suspend fun arrivals(ids: List<RawSmsId>): Map<RawSmsId, Pair<String, Instant>> = data().rawSms.arrivals(ids)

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
    override fun packVersion(): Long = CurrentPack.shared.pack.version
    override fun packCreatedAt(): Instant = CurrentPack.shared.pack.createdAt
    override suspend fun templateCount(): Int = data().templates.all().size
}
