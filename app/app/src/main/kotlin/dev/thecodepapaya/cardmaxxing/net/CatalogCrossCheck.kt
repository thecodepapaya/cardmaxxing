package dev.thecodepapaya.cardmaxxing.net

import dev.thecodepapaya.cardmaxxing.core.model.BenefitType
import dev.thecodepapaya.cardmaxxing.core.model.catalog.BenefitRule
import dev.thecodepapaya.cardmaxxing.core.model.catalog.CardProgramme
import dev.thecodepapaya.cardmaxxing.core.model.catalog.CatalogSnapshot
import dev.thecodepapaya.cardmaxxing.core.model.catalog.Network
import dev.thecodepapaya.cardmaxxing.core.model.catalog.PeriodType
import dev.thecodepapaya.cardmaxxing.core.model.catalog.ProductKind
import java.time.LocalDate

/**
 * Cross-reference rules of catalog-schema.md section 3, checked by the phone before a pack is used.
 * A catalog that breaks any of them refuses its pack, exactly as a bad signature does.
 * Returns the first problem found, or null when the snapshot is consistent.
 */
object CatalogCrossCheck {

    fun firstProblem(s: CatalogSnapshot): String? {
        // 1. Unique ids per collection.
        duplicate(s.issuers.map { it.id })?.let { return "duplicate issuer id $it" }
        duplicate(s.products.map { it.id })?.let { return "duplicate product id $it" }
        duplicate(s.spendCategories.map { it.id })?.let { return "duplicate spend category $it" }
        duplicate(s.benefitRules.map { it.id })?.let { return "duplicate benefit rule id $it" }
        duplicate(s.senders.map { it.key })?.let { return "duplicate sender key $it" }

        // 2. References resolve inside the snapshot.
        val issuers = s.issuers.map { it.id }.toSet()
        val products = s.products.associateBy { it.id }
        val categories = s.spendCategories.map { it.id }.toSet()
        s.products.firstOrNull { it.issuerId !in issuers }?.let { return "product ${it.id} names unknown issuer ${it.issuerId}" }
        for (product in s.products) {
            product.notEarned?.categories?.firstOrNull { it !in categories }?.let { return "product ${product.id} not_earned names unknown category $it" }
        }
        s.senders.firstOrNull { it.issuerId !in issuers }?.let { return "sender ${it.key} names unknown issuer ${it.issuerId}" }
        for (rule in s.benefitRules) {
            if (rule.productId !in products) return "rule ${rule.id} names unknown product ${rule.productId}"
            (rule.eligibleCategories + rule.excludedCategories).firstOrNull { it !in categories }
                ?.let { return "rule ${rule.id} names unknown category $it" }
        }
        for (cp in s.cardProgrammes) {
            if (cp.productId !in products) return "card programme names unknown product ${cp.productId}"
        }

        // 3. Series: shared product and benefit type, no overlapping versions.
        val bySeries = s.benefitRules.groupBy { it.series }
        for ((series, rules) in bySeries) {
            if (rules.map { it.productId }.toSet().size > 1) return "series $series spans products"
            if (rules.map { it.benefitType }.toSet().size > 1) return "series $series spans benefit types"
            overlappingPair(rules)?.let { return "series $series has overlapping versions ${it.first} and ${it.second}" }
        }

        // 4. One counted series per product and lounge type on any date: a voucher message names a type, not a series.
        val counted = s.benefitRules.filter { it.benefitType in LOUNGE_TYPES && (it.quota != null || it.unlimited) }.groupBy { it.productId }.values
        for (rules in counted) {
            for (i in rules.indices) for (j in i + 1 until rules.size) {
                val a = rules[i]
                val b = rules[j]
                if (a.series != b.series && oneCount(a.benefitType, b.benefitType) && overlaps(a, b)) {
                    return "two counted lounge series overlap: ${a.id} and ${b.id}"
                }
            }
        }

        // 5. No statement_cycle rule on a debit product.
        s.benefitRules.firstOrNull { it.period == PeriodType.STATEMENT_CYCLE && products[it.productId]?.kind == ProductKind.DEBIT }
            ?.let { return "rule ${it.id} uses statement_cycle on a debit product" }

        // 6. A category is not both eligible and excluded, and neither is a merchant code.
        s.benefitRules.firstOrNull { r -> r.eligibleCategories.any { it in r.excludedCategories } }
            ?.let { return "rule ${it.id} both includes and excludes a category" }

        s.benefitRules.firstOrNull { r -> r.mccInclude.any { it in r.mccExclude } }
            ?.let { return "rule ${it.id} both includes and excludes a merchant code" }

        // 7. upi_capable only on RuPay credit products.
        s.products.firstOrNull { it.upiCapable && (it.kind != ProductKind.CREDIT || it.network != Network.RUPAY) }
            ?.let { return "product ${it.id} is upi_capable but not a RuPay credit card" }

        // 9. A card programme's rule_series is a lounge rule of its product, with the zones that rule needs.
        for (cp in s.cardProgrammes) {
            val rules = bySeries[cp.ruleSeries] ?: return "card programme names unknown rule series ${cp.ruleSeries}"
            if (rules.any { it.productId != cp.productId }) return "rule series ${cp.ruleSeries} is not on product ${cp.productId}"
            val fits = when (val type = rules.first().benefitType) {
                BenefitType.RAILWAY_LOUNGE -> cp.zones == null
                BenefitType.INTERNATIONAL_AIRPORT_LOUNGE -> cp.zones != null
                else -> type in LOUNGE_TYPES
            }
            if (!fits) return "card programme of ${cp.ruleSeries} does not fit its rule"
        }

        // 10. previous_version below snapshot_version.
        val previous = s.previousVersion
        if (previous != null && previous >= s.snapshotVersion) return "previous_version is not lower than snapshot_version"

        // 11. One link of a series to a list is in force on a day.
        for (links in s.cardProgrammes.groupBy { Triple(it.productId, it.programmeId, it.ruleSeries) }.values) {
            for (i in links.indices) for (j in i + 1 until links.size) {
                if (overlaps(links[i], links[j])) return "card programme of ${links[i].ruleSeries} is in force twice"
            }
        }

        // Inclusive date ranges must not run backwards.
        s.benefitRules.firstOrNull { r -> r.effectiveTo?.isBefore(r.effectiveFrom) == true }
            ?.let { return "rule ${it.id} ends before it starts" }
        s.cardProgrammes.firstOrNull { cp -> cp.effectiveTo?.isBefore(cp.effectiveFrom) == true }
            ?.let { return "card programme ${it.productId}/${it.programmeId} ends before it starts" }
        return null
    }

    private fun duplicate(ids: List<String>): String? {
        val seen = HashSet<String>()
        return ids.firstOrNull { !seen.add(it) }
    }

    private fun overlappingPair(rules: List<BenefitRule>): Pair<String, String>? {
        for (i in rules.indices) for (j in i + 1 until rules.size) {
            if (overlaps(rules[i], rules[j])) return rules[i].id to rules[j].id
        }
        return null
    }

    private fun overlaps(a: BenefitRule, b: BenefitRule) = overlaps(a.effectiveFrom, a.effectiveTo, b.effectiveFrom, b.effectiveTo)

    private fun overlaps(a: CardProgramme, b: CardProgramme) = overlaps(a.effectiveFrom, a.effectiveTo, b.effectiveFrom, b.effectiveTo)

    /** Inclusive ranges; no end is open. */
    private fun overlaps(aFrom: LocalDate, aTo: LocalDate?, bFrom: LocalDate, bTo: LocalDate?) =
        !aFrom.isAfter(bTo ?: LocalDate.MAX) && !bFrom.isAfter(aTo ?: LocalDate.MAX)

    /** One count for both airport types is never beside either of them. */
    private fun oneCount(a: BenefitType, b: BenefitType) = a == b ||
        (a == BenefitType.AIRPORT_LOUNGE && b in SPLIT_AIRPORT_TYPES) || (b == BenefitType.AIRPORT_LOUNGE && a in SPLIT_AIRPORT_TYPES)

    private val SPLIT_AIRPORT_TYPES = setOf(BenefitType.DOMESTIC_AIRPORT_LOUNGE, BenefitType.INTERNATIONAL_AIRPORT_LOUNGE)

    /** The types a card link may name. */
    private val LOUNGE_TYPES = SPLIT_AIRPORT_TYPES + setOf(BenefitType.AIRPORT_LOUNGE, BenefitType.RAILWAY_LOUNGE, BenefitType.LOUNGE_GUEST_VISIT)
}
