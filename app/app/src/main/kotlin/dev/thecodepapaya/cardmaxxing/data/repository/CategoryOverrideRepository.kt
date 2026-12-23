package dev.thecodepapaya.cardmaxxing.data.repository

import androidx.room3.withWriteTransaction
import dev.thecodepapaya.cardmaxxing.data.AppDatabase
import dev.thecodepapaya.cardmaxxing.data.CategoryOverrideEntity
import dev.thecodepapaya.cardmaxxing.data.EventSourceColumn
import dev.thecodepapaya.cardmaxxing.data.toEntity
import dev.thecodepapaya.cardmaxxing.data.toModel
import dev.thecodepapaya.cardmaxxing.core.merchant.CategoryOverride
import dev.thecodepapaya.cardmaxxing.core.merchant.CategoryOverrideStore
import dev.thecodepapaya.cardmaxxing.core.merchant.InMemoryCategoryOverrideStore
import dev.thecodepapaya.cardmaxxing.core.merchant.MerchantText
import dev.thecodepapaya.cardmaxxing.core.model.Event
import dev.thecodepapaya.cardmaxxing.core.model.EventId
import dev.thecodepapaya.cardmaxxing.core.model.Refund
import dev.thecodepapaya.cardmaxxing.core.model.Spend
import java.time.Clock
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * The storage [CategoryOverrideRepository] needs, kept narrow so its cache and re-categorisation logic is unit-tested
 * without a database. [RoomCategoryOverrideStorage] is the implementation over [AppDatabase].
 */
interface CategoryOverrideStorage {
    suspend fun loadAll(): List<CategoryOverride>

    /**
     * Stores [override] and rewrites the category of every SMS-derived spend and refund whose merchant key matches
     * ([matches]), in one transaction. Returns how many events changed.
     */
    suspend fun saveAndRecategorise(override: CategoryOverride, updatedAt: Long, matches: (String?) -> Boolean): Int

    suspend fun delete(merchantKey: String)
}

/**
 * User spend-category corrections (P1: "user corrections that stick"), persisted in the category_overrides table and
 * implementing core-merchant's synchronous [CategoryOverrideStore] for the categoriser.
 *
 * The categoriser reads an in-memory copy, filled by [load] (call it before the first SMS is categorised; it is
 * idempotent). [save] writes through and awaits the database; the synchronous [put] and [remove] of the port update
 * the copy at once and persist in [scope], in call order.
 *
 * Saving a correction also re-categorises the stored SMS-derived spends and refunds of that merchant, so the
 * correction applies to past events as well as to every later one. A re-parse or rebuild reaches the same result,
 * since the event factory consults this store. Manual entries are the user's own records and are left as they are.
 */
class CategoryOverrideRepository(
    private val storage: CategoryOverrideStorage,
    private val scope: CoroutineScope,
    private val clock: Clock = Clock.systemUTC(),
) : CategoryOverrideStore {

    constructor(db: AppDatabase, scope: CoroutineScope, clock: Clock = Clock.systemUTC()) :
        this(RoomCategoryOverrideStorage(db), scope, clock)

    private val cache = InMemoryCategoryOverrideStore()
    private val writes = Mutex()
    private val loadLock = Mutex()

    @Volatile
    private var loaded = false

    /** Corrections touched in memory before [load] finished; the stored copy must not overwrite them. */
    private val touchedBeforeLoad = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    val isLoaded: Boolean get() = loaded

    /** Reads every stored correction into memory. Later calls do nothing. */
    suspend fun load() {
        if (loaded) return
        loadLock.withLock {
            if (loaded) return
            storage.loadAll().forEach { o -> if (o.merchantKey !in touchedBeforeLoad) cache.put(o) }
            loaded = true
            touchedBeforeLoad.clear()
        }
    }

    override fun get(merchantKey: String): CategoryOverride? = cache.get(merchantKey)

    override fun all(): List<CategoryOverride> = cache.all()

    /** Port write: applies in memory now, persists (and re-categorises stored events) in [scope]. */
    override fun put(override: CategoryOverride) {
        remember(override)
        scope.launch { guarded { persist(override) } }
    }

    override fun remove(merchantKey: String) {
        forget(merchantKey)
        scope.launch { guarded { writes.withLock { storage.delete(merchantKey) } } }
    }

    /**
     * Stores [override] and re-categorises the stored SMS events of its merchant. Returns how many events changed.
     * The in-memory copy is updated first, so a message parsed meanwhile already gets the corrected category.
     */
    suspend fun save(override: CategoryOverride): Int {
        load()
        remember(override)
        return persist(override)
    }

    /** Removes a correction; the rules decide again for later events. Stored events keep their category until re-parsed. */
    suspend fun delete(merchantKey: String) {
        load()
        forget(merchantKey)
        writes.withLock { storage.delete(merchantKey) }
    }

    private fun remember(override: CategoryOverride) {
        if (!loaded) touchedBeforeLoad += override.merchantKey
        cache.put(override)
    }

    private fun forget(merchantKey: String) {
        if (!loaded) touchedBeforeLoad += merchantKey
        cache.remove(merchantKey)
    }

    private suspend fun persist(override: CategoryOverride): Int = writes.withLock {
        val key = override.merchantKey
        storage.saveAndRecategorise(override, clock.millis()) { merchantKey -> matchesKey(merchantKey, key) }
    }

    private suspend fun guarded(block: suspend () -> Unit) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // The in-memory copy already holds the correction; the next save of the same merchant persists it again.
        }
    }

    companion object {
        /**
         * True when an event's stored merchant key is the one a correction was made for. The categoriser looks
         * corrections up by [MerchantText.basicKey] of the event's key, so the same comparison is used here.
         */
        fun matchesKey(eventMerchantKey: String?, overrideKey: String): Boolean =
            eventMerchantKey != null && MerchantText.basicKey(eventMerchantKey) == overrideKey

        /** [event] with its category replaced when it is a spend or refund of the corrected merchant; else null. */
        fun recategorised(event: Event, category: String?, matches: (String?) -> Boolean): Event? = when (event) {
            is Spend -> event.takeIf { matches(it.merchantKey) && it.category != category }?.copy(category = category)
            is Refund -> event.takeIf { matches(it.merchantKey) && it.category != category }?.copy(category = category)
            else -> null
        }
    }
}

/** [CategoryOverrideStorage] over Room. */
class RoomCategoryOverrideStorage(private val db: AppDatabase) : CategoryOverrideStorage {
    private val overrides = db.categoryOverrideDao()
    private val events = db.eventDao()

    override suspend fun loadAll(): List<CategoryOverride> = overrides.getAll().map { CategoryOverride(it.merchantKey, it.category) }

    override suspend fun saveAndRecategorise(override: CategoryOverride, updatedAt: Long, matches: (String?) -> Boolean): Int =
        db.withWriteTransaction {
            overrides.upsert(CategoryOverrideEntity(override.merchantKey, override.category, updatedAt))
            val changed = events.withSourceAndTypes(EventSourceColumn.SMS, MERCHANT_EVENT_TYPES).mapNotNull { row ->
                CategoryOverrideRepository.recategorised(row.toModel(), override.category, matches)?.let { updated ->
                    // Keep the UPI duplicate mark: toEntity() alone would clear it.
                    updated.toEntity(duplicateOf = row.duplicateOf?.let(::EventId))
                }
            }
            if (changed.isNotEmpty()) events.upsertAll(changed)
            changed.size
        }

    override suspend fun delete(merchantKey: String) {
        overrides.delete(merchantKey)
    }

    private companion object {
        /** The events table "type" values of the events that carry a merchant: Spend and Refund. */
        val MERCHANT_EVENT_TYPES = listOf("spend", "refund")
    }
}
