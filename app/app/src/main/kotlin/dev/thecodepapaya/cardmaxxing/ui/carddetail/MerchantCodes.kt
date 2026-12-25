package dev.thecodepapaya.cardmaxxing.ui.carddetail

import dev.thecodepapaya.cardmaxxing.core.model.catalog.MccTable

/**
 * Merchant category codes in words (data-pack.md section 9): `"6513"`, or a printed range `"5811-5814"`, which counts as one.
 */
internal object MerchantCodes {
    private const val MOST = 5

    /**
     * [categories] by name, A to Z, each with its codes in brackets, then the codes that belong to none of them by their
     * own name, except those in [counted]. [worded] writes "Fuel (codes 5541, 5542)" for "Fuel (5541, 5542)".
     */
    fun list(
        categories: Collection<String>,
        codes: Collection<String>,
        table: MccTable,
        worded: Boolean = false,
        counted: Collection<String> = emptyList(),
        categoryName: (String) -> String,
    ): List<String> {
        val byCategory = codes.sorted().groupBy { table.categoryOf(it) }
        val named = categories.map { id ->
            val own = byCategory[id].orEmpty()
            val word = if (!worded) "" else if (own.size == 1 && '-' !in own[0]) "code " else "codes "
            categoryName(id) + if (own.isEmpty()) "" else " (" + word + upTo(own.map(::printed)).joinToString(", ") + ")"
        }.sorted()
        val others = byCategory.filterKeys { it !in categories }.values.flatten()
            .filterNot { code -> counted.any { it.first <= code.first && code.last <= it.last } }
            .map { code ->
                val name = table.lookup(code)?.name
                when {
                    '-' in code -> "codes " + printed(code)
                    name == null -> "code $code"
                    else -> "$name (" + (if (worded) "code " else "") + "$code)"
                }
            }
        return named + upTo(others.sorted())
    }

    private fun upTo(items: List<String>): List<String> =
        if (items.size <= MOST) items else items.take(MOST) + "and ${items.size - MOST} more"

    /** The category a code maps to; for a range, the one that everything it overlaps has. */
    private fun MccTable.categoryOf(code: String): String? =
        if ('-' in code) overlapping(code.first, code.last).map { it.category }.distinct().singleOrNull() else lookup(code)?.category

    private fun printed(code: String) = code.replace('-', '\u2013')

    private val String.first get() = substringBefore('-')
    private val String.last get() = substringAfter('-')
}
