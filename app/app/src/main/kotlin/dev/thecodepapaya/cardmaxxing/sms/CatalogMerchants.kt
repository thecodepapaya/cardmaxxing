package dev.thecodepapaya.cardmaxxing.sms

import dev.thecodepapaya.cardmaxxing.core.merchant.CategoryOverrideStore
import dev.thecodepapaya.cardmaxxing.core.merchant.DefaultMerchantNormaliser
import dev.thecodepapaya.cardmaxxing.core.merchant.InMemoryCategoryOverrideStore
import dev.thecodepapaya.cardmaxxing.core.model.catalog.CatalogSnapshot
import dev.thecodepapaya.cardmaxxing.core.ports.MerchantNormaliser

/**
 * The merchant normaliser and spend categoriser (core-merchant) for the installed catalog. Every spend category the
 * app stores comes from here, through the event factory, so spend aggregation and benefit eligibility and exclusions
 * all see the same category. Until a catalog is installed no category is allowed, so every merchant is uncategorised
 * (null) rather than given a key the catalog does not define.
 *
 * User corrections live in [overrides] and survive catalog updates.
 */
class CatalogMerchants(private val overrides: CategoryOverrideStore = InMemoryCategoryOverrideStore()) {
    @Volatile
    private var current: DefaultMerchantNormaliser = DefaultMerchantNormaliser(emptySet(), overrides)

    val normaliser: MerchantNormaliser get() = current

    /** Rebuilds the categoriser for [snapshot]'s spend_categories. */
    fun update(snapshot: CatalogSnapshot) {
        current = DefaultMerchantNormaliser.forCatalog(snapshot, overrides)
    }

    /** The spend category ids of the catalog last passed to [update]; empty before that. */
    val allowedCategories: Set<String> get() = current.allowedCategories

    /** The merchant key corrections are stored under: [MerchantNormaliser.key] of [merchant] (idempotent on a key). */
    fun keyFor(merchant: String?): String? = current.key(merchant)
}
