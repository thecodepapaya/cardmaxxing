package dev.thecodepapaya.cardmaxxing.core.merchant

/** Where a category came from, most trusted first. */
enum class CategorySource {
    /** The user corrected this merchant once; it applies from then on. */
    USER_OVERRIDE,

    /** The merchant key is, or contains, a name in the bundled dictionary. */
    DICTIONARY,

    /** A category keyword appears in the merchant key (`petrol`, `school`, `cafe`). */
    KEYWORD,

    /** Found from the payee VPA's name part, not the merchant text. */
    VPA,

    /** An assisting categoriser, such as a small on-device model. */
    ASSISTANT,

    /** Nothing decided. */
    NONE,
}

/**
 * The outcome of categorising one merchant.
 *
 * @property category a catalog `spend_categories` id, or null for unknown.
 * @property confidence 0.0 to 1.0. 1.0 only for a user override. Unknown results carry 0.0.
 * @property matched the dictionary name, keyword or override key that decided it, for explanations and debugging.
 */
data class CategoryResult(
    val category: String?,
    val confidence: Double,
    val source: CategorySource,
    val matched: String? = null,
) {
    init {
        require(confidence in 0.0..1.0) { "confidence out of range: $confidence" }
    }

    val isUnknown: Boolean get() = category == null

    companion object {
        val UNKNOWN = CategoryResult(null, 0.0, CategorySource.NONE)
    }
}

/**
 * Maps a merchant key (and optionally the payee VPA) to a spend category. Deterministic for a given input and
 * state, no network. The bundled implementation is [RuleBasedCategoriser]; a small on-device model can implement
 * this interface too and be passed to [DefaultMerchantNormaliser] as an assistant, consulted only when the rules
 * are unsure.
 *
 * An implementation may return any category id; [DefaultMerchantNormaliser] discards ids that are not in the
 * installed catalog's `spend_categories` and results below its confidence threshold.
 */
fun interface MerchantCategoriser {
    fun categorise(merchantKey: String?, vpa: String?): CategoryResult
}
