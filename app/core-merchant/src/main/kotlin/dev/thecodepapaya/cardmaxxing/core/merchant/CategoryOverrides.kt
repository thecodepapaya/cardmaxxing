package dev.thecodepapaya.cardmaxxing.core.merchant

import java.util.concurrent.ConcurrentHashMap

/**
 * A user's correction for one merchant key. [category] null means the user said "no category" (uncategorised),
 * which also beats the rules.
 */
data class CategoryOverride(val merchantKey: String, val category: String?)

/**
 * Where user corrections live. Keyed by merchant key, so a correction made once applies to every later event of
 * that merchant. Synchronous because [dev.thecodepapaya.cardmaxxing.core.ports.MerchantNormaliser.category] is; an Android
 * implementation backed by Room keeps an in-memory copy loaded at start-up and writes through.
 */
interface CategoryOverrideStore {
    fun get(merchantKey: String): CategoryOverride?

    fun put(override: CategoryOverride)

    fun remove(merchantKey: String)

    /** Every stored correction, ordered by merchant key. */
    fun all(): List<CategoryOverride>
}

/** Thread-safe in-memory store, for tests and as the cache behind a persistent store. */
class InMemoryCategoryOverrideStore(initial: Collection<CategoryOverride> = emptyList()) : CategoryOverrideStore {
    private val map = ConcurrentHashMap<String, CategoryOverride>()

    init {
        initial.forEach { put(it) }
    }

    override fun get(merchantKey: String): CategoryOverride? = map[merchantKey]

    override fun put(override: CategoryOverride) {
        map[override.merchantKey] = override
    }

    override fun remove(merchantKey: String) {
        map.remove(merchantKey)
    }

    override fun all(): List<CategoryOverride> = map.values.sortedBy { it.merchantKey }
}
