package dev.thecodepapaya.cardmaxxing.ui.source

import dev.thecodepapaya.cardmaxxing.data.repository.CategoryOverrideRepository
import dev.thecodepapaya.cardmaxxing.sms.CatalogMerchants
import dev.thecodepapaya.cardmaxxing.core.merchant.CategoryOverride
import dev.thecodepapaya.cardmaxxing.core.model.Event
import dev.thecodepapaya.cardmaxxing.core.model.Refund
import dev.thecodepapaya.cardmaxxing.core.model.Spend
import dev.thecodepapaya.cardmaxxing.core.model.catalog.CatalogSnapshot

/** The user's merchant category corrections (P1), as [RepositoryUiSource] needs them. */
interface MerchantCategories {
    /**
     * Stores [category] (a spend category id of the installed catalog, or null for "no category") for the merchant
     * whose key is [merchantKey], for every later event of that merchant, and re-categorises its stored events.
     * Returns how many stored events changed. Throws [IllegalArgumentException] when [category] is not a spend
     * category of the installed catalog, or [IllegalStateException] when no catalog is installed.
     */
    suspend fun setCategory(merchantKey: String, category: String?): Int
}

/**
 * [MerchantCategories] over the app's categoriser ([CatalogMerchants]) and the persistent correction store. The
 * category is checked against the active catalog as stored, so a correction works even before the SMS graph has
 * loaded the catalog in this process.
 */
class CatalogMerchantCategories(
    private val merchants: CatalogMerchants,
    private val overrides: CategoryOverrideRepository,
    private val activeCatalog: suspend () -> CatalogSnapshot?,
) : MerchantCategories {
    override suspend fun setCategory(merchantKey: String, category: String?): Int {
        val catalog = checkNotNull(activeCatalog()) { "no catalog is installed" }
        require(category == null || catalog.spendCategories.any { it.id == category }) {
            "'$category' is not a spend category of the installed catalog"
        }
        // Keep the categoriser on the same catalog, so the correction is honoured from the next message on.
        if (merchants.allowedCategories != catalog.spendCategories.mapTo(HashSet()) { it.id }) merchants.update(catalog)
        val key = requireNotNull(merchants.keyFor(merchantKey)) { "the merchant has no key" }
        return overrides.save(CategoryOverride(key, category))
    }
}

/** The merchant key of a spend or refund; null for events without a merchant. */
fun Event.merchantKeyOrNull(): String? = when (this) {
    is Spend -> merchantKey
    is Refund -> merchantKey
    else -> null
}
