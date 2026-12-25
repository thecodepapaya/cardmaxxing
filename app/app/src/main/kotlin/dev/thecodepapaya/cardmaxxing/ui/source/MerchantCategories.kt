package dev.thecodepapaya.cardmaxxing.ui.source

import dev.thecodepapaya.cardmaxxing.data.repository.CategoryOverrideRepository
import dev.thecodepapaya.cardmaxxing.sms.CatalogMerchants
import dev.thecodepapaya.cardmaxxing.core.merchant.CategoryOverride
import dev.thecodepapaya.cardmaxxing.core.model.Event
import dev.thecodepapaya.cardmaxxing.core.model.Refund
import dev.thecodepapaya.cardmaxxing.core.model.Spend

/** The user's merchant category corrections (P1), as [RepositoryUiSource] needs them. */
interface MerchantCategories {
    /**
     * Stores [category] (a spend category id of the active catalog, or null for "no category") for the merchant
     * whose key is [merchantKey], for every later event of that merchant, and re-categorises its stored events.
     * Returns how many stored events changed. Throws [IllegalArgumentException] when [category] is not a spend
     * category of the active catalog.
     */
    suspend fun setCategory(merchantKey: String, category: String?): Int
}

/**
 * [MerchantCategories] over the app's categoriser ([CatalogMerchants]) and the persistent correction store.
 */
class CatalogMerchantCategories(
    private val merchants: CatalogMerchants,
    private val overrides: CategoryOverrideRepository,
) : MerchantCategories {
    override suspend fun setCategory(merchantKey: String, category: String?): Int {
        require(category == null || category in merchants.allowedCategories) { "'$category' is not a spend category of the active catalog" }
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
