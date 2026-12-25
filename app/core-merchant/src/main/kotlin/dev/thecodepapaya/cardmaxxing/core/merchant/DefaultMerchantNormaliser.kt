package dev.thecodepapaya.cardmaxxing.core.merchant

import dev.thecodepapaya.cardmaxxing.core.model.catalog.CatalogSnapshot
import dev.thecodepapaya.cardmaxxing.core.ports.MerchantNormaliser

/**
 * The phone's [MerchantNormaliser] (phone-data-model.md, `Ports.kt`). Deterministic, local, no network.
 *
 * - [key] cleans SMS merchant text into a stable key with [MerchantKeyCleaner].
 * - [category] returns a catalog `spend_categories` id or null, deciding in this order:
 *   1. a user override for the key ([CategoryOverrideStore]), if its category is still in the catalog;
 *   2. [RuleBasedCategoriser] over the dictionary and keywords;
 *   3. each assistant in [assistants], in order (for example a small on-device model), only when the rules are
 *      unsure.
 *   A result counts only if its category is in [allowedCategories] and its confidence is at least
 *   [minConfidence]; otherwise the merchant is unknown (null).
 *
 * @param allowedCategories the active catalog's `spend_categories` ids. Results outside it are discarded, so
 *   the phone never stores a category key the catalog does not define (catalog-schema.md cross-reference rule 2).
 */
class DefaultMerchantNormaliser(
    allowedCategories: Set<String>,
    rules: MerchantRules,
    private val overrides: CategoryOverrideStore = InMemoryCategoryOverrideStore(),
    private val assistants: List<MerchantCategoriser> = emptyList(),
    private val minConfidence: Double = DEFAULT_MIN_CONFIDENCE,
) : MerchantNormaliser {
    val allowedCategories: Set<String> = allowedCategories.toSet()

    private val compiled = CompiledRules(rules)
    private val cleaner = MerchantKeyCleaner(compiled)
    private val rulesCategoriser = RuleBasedCategoriser(compiled)

    init {
        require(minConfidence in 0.0..1.0) { "minConfidence out of range" }
    }

    override fun key(merchant: String?): String? = cleaner.clean(merchant)

    override fun category(merchantKey: String?, vpa: String?): String? = categorise(merchantKey, vpa).category

    /** [category] with its confidence and source. */
    fun categorise(merchantKey: String?, vpa: String?): CategoryResult {
        val key = MerchantText.basicKey(merchantKey)
        if (key != null) {
            val o = overrides.get(key)
            if (o != null && (o.category == null || o.category in allowedCategories)) {
                return CategoryResult(o.category, 1.0, CategorySource.USER_OVERRIDE, key)
            }
        }
        val fromRules = rulesCategoriser.categorise(key, vpa)
        if (accepts(fromRules)) return fromRules
        for (assistant in assistants) {
            val r = assistant.categorise(key, vpa)
            if (accepts(r)) return CategoryResult(r.category, r.confidence, CategorySource.ASSISTANT, r.matched)
        }
        return CategoryResult.UNKNOWN
    }

    /**
     * Records the user's correction for a merchant. [merchantKey] may be raw SMS text or a key from [key]; it is
     * cleaned the same way. Pass null [category] to mark the merchant as uncategorised.
     * Returns the key the correction was stored under.
     */
    fun correct(merchantKey: String, category: String?): String {
        require(category == null || category in allowedCategories) { "'$category' is not a catalog spend category" }
        val key = requireNotNull(normaliseForOverride(merchantKey)) { "blank merchant" }
        overrides.put(CategoryOverride(key, category))
        return key
    }

    /** Removes a correction, so the rules decide again. */
    fun clearCorrection(merchantKey: String) {
        normaliseForOverride(merchantKey)?.let { overrides.remove(it) }
    }

    /** [key] is idempotent, so a key that came from [key] is stored unchanged. */
    private fun normaliseForOverride(s: String): String? = cleaner.clean(s)

    private fun accepts(r: CategoryResult): Boolean =
        r.category != null && r.category in allowedCategories && r.confidence >= minConfidence

    companion object {
        const val DEFAULT_MIN_CONFIDENCE = 0.6

        /** A normaliser limited to the categories [snapshot] defines. */
        fun forCatalog(
            snapshot: CatalogSnapshot,
            rules: MerchantRules,
            overrides: CategoryOverrideStore = InMemoryCategoryOverrideStore(),
            assistants: List<MerchantCategoriser> = emptyList(),
        ): DefaultMerchantNormaliser = DefaultMerchantNormaliser(
            allowedCategories = snapshot.spendCategories.map { it.id }.toSet(),
            rules = rules,
            overrides = overrides,
            assistants = assistants,
        )
    }
}
