package dev.thecodepapaya.cardmaxxing.net

import dev.thecodepapaya.cardmaxxing.core.model.catalog.BenefitRule
import dev.thecodepapaya.cardmaxxing.core.model.catalog.CatalogSnapshot
import dev.thecodepapaya.cardmaxxing.core.model.catalog.LoungeKind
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
        duplicate(s.loungeProgrammes.map { it.id })?.let { return "duplicate lounge programme id $it" }
        duplicate(s.lounges.map { it.id })?.let { return "duplicate lounge id $it" }
        duplicate(s.senders.map { it.key })?.let { return "duplicate sender key $it" }

        // 2. References resolve inside the snapshot.
        val issuers = s.issuers.map { it.id }.toSet()
        val products = s.products.associateBy { it.id }
        val categories = s.spendCategories.map { it.id }.toSet()
        val programmes = s.loungeProgrammes.map { it.id }.toSet()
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
        for (lounge in s.lounges) {
            lounge.programmeIds.firstOrNull { it !in programmes }?.let { return "lounge ${lounge.id} names unknown programme $it" }
        }
        for (cp in s.cardProgrammes) {
            if (cp.productId !in products) return "card programme names unknown product ${cp.productId}"
            if (cp.programmeId !in programmes) return "card programme names unknown programme ${cp.programmeId}"
        }

        // 3. Series: shared product and benefit type, no overlapping versions.
        val bySeries = s.benefitRules.groupBy { it.series }
        for ((series, rules) in bySeries) {
            if (rules.map { it.productId }.toSet().size > 1) return "series $series spans products"
            if (rules.map { it.benefitType }.toSet().size > 1) return "series $series spans benefit types"
            overlappingPair(rules)?.let { return "series $series has overlapping versions ${it.first} and ${it.second}" }
        }

        // 4. At most one quota series effective per (product, benefit type) on any date.
        val quotaRules = s.benefitRules.filter { it.quota != null }.groupBy { it.productId to it.benefitType }
        for ((key, rules) in quotaRules) {
            for (i in rules.indices) for (j in i + 1 until rules.size) {
                val a = rules[i]
                val b = rules[j]
                if (a.series != b.series && overlaps(a, b)) {
                    return "two quota series for ${key.first} ${key.second} overlap: ${a.id} and ${b.id}"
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

        // 8. zone is null exactly for railway lounges.
        s.lounges.firstOrNull { (it.zone == null) != (it.kind == LoungeKind.RAILWAY) }
            ?.let { return "lounge ${it.id} zone does not fit its kind" }

        // 9. A card programme's rule_series exists and belongs to its product.
        for (cp in s.cardProgrammes) {
            val rules = bySeries[cp.ruleSeries] ?: return "card programme names unknown rule series ${cp.ruleSeries}"
            if (rules.any { it.productId != cp.productId }) return "rule series ${cp.ruleSeries} is not on product ${cp.productId}"
        }

        // 10. previous_version below snapshot_version.
        val previous = s.previousVersion
        if (previous != null && previous >= s.snapshotVersion) return "previous_version is not lower than snapshot_version"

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

    private fun overlaps(a: BenefitRule, b: BenefitRule): Boolean {
        val aEnd = a.effectiveTo ?: LocalDate.MAX
        val bEnd = b.effectiveTo ?: LocalDate.MAX
        return !a.effectiveFrom.isAfter(bEnd) && !b.effectiveFrom.isAfter(aEnd)
    }
}
