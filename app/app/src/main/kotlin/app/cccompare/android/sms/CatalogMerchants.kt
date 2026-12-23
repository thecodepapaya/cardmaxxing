package app.cccompare.android.sms

import app.cccompare.core.merchant.CategoryOverrideStore
import app.cccompare.core.merchant.DefaultMerchantNormaliser
import app.cccompare.core.merchant.InMemoryCategoryOverrideStore
import app.cccompare.core.model.catalog.CatalogSnapshot
import app.cccompare.core.ports.MerchantNormaliser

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
}
