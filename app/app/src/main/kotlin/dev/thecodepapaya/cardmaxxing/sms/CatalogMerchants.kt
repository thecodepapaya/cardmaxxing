package dev.thecodepapaya.cardmaxxing.sms

import dev.thecodepapaya.cardmaxxing.core.merchant.CategoryOverrideStore
import dev.thecodepapaya.cardmaxxing.core.merchant.DefaultMerchantNormaliser
import dev.thecodepapaya.cardmaxxing.core.merchant.InMemoryCategoryOverrideStore
import dev.thecodepapaya.cardmaxxing.core.merchant.MerchantRules
import dev.thecodepapaya.cardmaxxing.core.model.catalog.CatalogSnapshot
import dev.thecodepapaya.cardmaxxing.core.ports.MerchantNormaliser

/**
 * The merchant normaliser and spend categoriser (core-merchant) for the installed catalog. Every spend category the
 * app stores comes from here, through the event factory, so spend aggregation and benefit eligibility and exclusions
 * all see the same category. Until a catalog is installed the categories the bundled merchant rules know are allowed, so
 * a payment imported before the card list has one at once (P41); when a catalog is installed, [recategorised] settles
 * what is stored: the catalog's categories are the only ones left.
 *
 * User corrections live in [overrides] and survive catalog updates.
 */
class CatalogMerchants(private val overrides: CategoryOverrideStore = InMemoryCategoryOverrideStore()) {
    @Volatile
    private var current: DefaultMerchantNormaliser = DefaultMerchantNormaliser(MerchantRules.bundled().categories, overrides)

    val normaliser: MerchantNormaliser get() = current

    /** Rebuilds the categoriser for [snapshot]'s spend_categories. */
    fun update(snapshot: CatalogSnapshot) {
        current = DefaultMerchantNormaliser.forCatalog(snapshot, overrides)
    }

    /** The spend category ids of the catalog last passed to [update]; before that, the ones the bundled rules know. */
    val allowedCategories: Set<String> get() = current.allowedCategories

    /**
     * The category a stored event should have now: its own while the catalog defines it (it may have come from the UPI
     * address, which an event does not keep), else what the merchant key gives. The user's corrections come first.
     */
    fun recategorised(merchantKey: String?, category: String?): String? =
        if (category != null && category in allowedCategories) category else current.category(merchantKey, vpa = null)

    /** The merchant key corrections are stored under: [MerchantNormaliser.key] of [merchant] (idempotent on a key). */
    fun keyFor(merchant: String?): String? = current.key(merchant)
}
