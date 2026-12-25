package dev.thecodepapaya.cardmaxxing.sms

import dev.thecodepapaya.cardmaxxing.core.merchant.CategoryOverrideStore
import dev.thecodepapaya.cardmaxxing.core.merchant.CategorySource
import dev.thecodepapaya.cardmaxxing.core.merchant.DefaultMerchantNormaliser
import dev.thecodepapaya.cardmaxxing.core.merchant.InMemoryCategoryOverrideStore
import dev.thecodepapaya.cardmaxxing.core.ports.MerchantNormaliser
import dev.thecodepapaya.cardmaxxing.pack.Pack

/**
 * The merchant normaliser and spend categoriser (core-merchant) for the active [pack]: its merchant rules, and its
 * catalog's spend categories, the only ones allowed. Every spend category the app stores comes from here, through the
 * event factory, so spend aggregation and benefit eligibility and exclusions all see the same category.
 *
 * User corrections live in [overrides] and survive a new pack.
 */
class CatalogMerchants(
    private val overrides: CategoryOverrideStore = InMemoryCategoryOverrideStore(),
    private val pack: () -> Pack,
) {
    @Volatile
    private var built: Pair<Pack, DefaultMerchantNormaliser>? = null

    private val current: DefaultMerchantNormaliser
        get() {
            val now = pack()
            built?.let { (of, normaliser) -> if (of === now) return normaliser }
            return DefaultMerchantNormaliser.forCatalog(now.catalog, now.merchantRules, overrides).also { built = now to it }
        }

    val normaliser: MerchantNormaliser get() = current

    /** The spend category ids of the active catalog. */
    val allowedCategories: Set<String> get() = current.allowedCategories

    /**
     * The category a stored event has under the active pack (data-pack.md section 8): the user's correction, else what the
     * rules give for its merchant key, else its own while the catalog lists it (it may have come from the UPI address,
     * which an event does not keep).
     */
    fun recategorised(merchantKey: String?, category: String?): String? {
        val given = current.categorise(merchantKey, vpa = null)
        return if (given.category != null || given.source == CategorySource.USER_OVERRIDE) given.category else category?.takeIf { it in allowedCategories }
    }

    /** The merchant key corrections are stored under: [MerchantNormaliser.key] of [merchant] (idempotent on a key). */
    fun keyFor(merchant: String?): String? = current.key(merchant)
}
