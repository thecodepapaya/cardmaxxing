package dev.thecodepapaya.cardmaxxing.core.benefits

import dev.thecodepapaya.cardmaxxing.core.model.BenefitType
import dev.thecodepapaya.cardmaxxing.core.model.catalog.BenefitRule
import dev.thecodepapaya.cardmaxxing.core.model.catalog.Earn
import dev.thecodepapaya.cardmaxxing.core.model.catalog.GateMeasuredOver
import dev.thecodepapaya.cardmaxxing.core.model.catalog.NotEarned
import java.time.LocalDate

/**
 * What a card earns nothing on: spend categories, and the merchant category codes the bank names (`"6513"`, or a range
 * `"3000-3299"`), ascending. [countedCodes] are the codes an earning rule names as counting.
 */
data class NotEarnedOn(val categories: Set<String>, val codes: Set<String>, val countedCodes: Set<String>)

/**
 * Which rules of a catalog are benefits of a card (catalog-schema.md 4.2). The one place that decides it, for the engine
 * and for every screen, so a rule that gives nothing is listed nowhere and a benefit stated twice counts once, whatever
 * snapshot is installed. What is a benefit is read from the rules' fields, never from the words of a title; a title only
 * helps to tell a repeat, and only when it is the same one.
 */
object CardBenefits {

    /** [rule] gives the cardholder something: it earns, has a count or unlocks at a spend, or is a welcome gift that says what it is. */
    fun gives(rule: BenefitRule): Boolean = isComputed(rule) &&
        (rule.hasFigure || (rule.benefitType == BenefitType.WELCOME_BENEFIT && !rule.rewardDescription.isNullOrBlank()))

    /**
     * The engine states [rule] exactly. One without a period, without a limit, with a second limit, with a gate over some
     * months or for spending in one region only is listed nowhere until the engine does (lounges-and-benefits.md section 11).
     */
    private fun isComputed(rule: BenefitRule): Boolean = rule.period != null && !rule.unlimited && rule.quotaLimit == null &&
        rule.spendGate?.measuredOver != GateMeasuredOver.PREVIOUS_MONTHS && rule.spendRegion == null

    /** The products with at least one benefit among [rules], now or at another time. */
    fun productsWithBenefits(rules: List<BenefitRule>): Set<String> = rules.filter(::gives).mapTo(HashSet()) { it.productId }

    /** The benefits among [productRules], the rules of one product, on [asOf]: each once, in series order. */
    fun of(productRules: List<BenefitRule>, asOf: LocalDate): List<BenefitRule> =
        effective(productRules, asOf).filter(::gives)
            .sortedWith(BEST.reversed())
            .fold(emptyList<BenefitRule>()) { kept, rule -> if (kept.any { isRepeat(it, rule) }) kept else kept + rule }
            .sortedBy { it.series }

    /**
     * What a card earns nothing on, on [asOf] (catalog-schema.md 4.2, "Not earned on"): what its earning rules leave out and
     * no other one counts, and what the bank says for the whole card ([stated]). For display; no figure uses it.
     */
    fun notEarnedOn(productRules: List<BenefitRule>, stated: NotEarned?, asOf: LocalDate): NotEarnedOn {
        // A surcharge waiver pays a charge back; it earns nothing on the fuel itself.
        val earning = effective(productRules, asOf).filter { it.earn != null && it.benefitType != BenefitType.FUEL_SURCHARGE_WAIVER }
        val leftOut = earning.flatMap { it.excludedCategories }.filter { c -> earning.none { it.countsCategory(c) } }
        val forTheCard = stated?.categories.orEmpty().filter { c -> earning.none { c in it.eligibleCategories } }
        return NotEarnedOn(
            categories = (leftOut + forTheCard).toSet(),
            codes = (earning.flatMap { it.mccExclude } + stated?.mcc.orEmpty()).toSortedSet(),
            countedCodes = earning.flatMapTo(HashSet()) { it.mccInclude },
        )
    }

    /** One rule per series: its version in force on [asOf], the latest when a broken catalog has more than one. */
    private fun effective(rules: List<BenefitRule>, asOf: LocalDate): List<BenefitRule> =
        rules.filter { it.isEffectiveOn(asOf) }.groupBy { it.series }.map { (_, versions) -> versions.maxWith(NEWEST) }

    private val NEWEST = compareBy<BenefitRule>({ it.effectiveFrom }, { it.series }, { it.id })

    /** Which of two repeats is kept: the one that counts more spending, then says what it gives, then the newest, then the one in rupees. */
    private val BEST = compareBy<BenefitRule>(
        { it.eligibleCategories.isEmpty() }, { !it.rewardDescription.isNullOrBlank() }, { it.effectiveFrom },
        { it.earn is Earn.Cashback }, { it.series }, { it.id },
    )

    private val BenefitRule.hasFigure: Boolean get() = earn != null || quota != null || spendGate != null

    private fun BenefitRule.countsCategory(category: String): Boolean = category !in excludedCategories &&
        (category in eligibleCategories || (eligibleCategories.isEmpty() && eligibleMerchants.isEmpty()))

    private fun isRepeat(a: BenefitRule, b: BenefitRule): Boolean =
        (terms(a) == terms(b) && !differentRewards(a, b)) || sameEarningInOtherUnits(a, b)

    /** Two milestones at one spend that each name an amount the other does not: "₹1,000 voucher" and "500 points". */
    private fun differentRewards(a: BenefitRule, b: BenefitRule): Boolean {
        if (a.benefitType != BenefitType.MILESTONE_REWARD) return false
        val (x, y) = figures(a) to figures(b)
        return !x.containsAll(y) && !y.containsAll(x)
    }

    private fun figures(r: BenefitRule): Set<String> =
        FIGURE.findAll(r.rewardDescription.orEmpty()).mapTo(HashSet()) { it.value.replace(",", "") }

    /**
     * One earning benefit read from two documents, once in rupees and once in points, perhaps once with its categories
     * spelled out: the same title, and the same rate and cap with a point taken as ₹1, a value used only to compare.
     */
    private fun sameEarningInOtherUnits(a: BenefitRule, b: BenefitRule): Boolean {
        val x = a.earn ?: return false
        val y = b.earn ?: return false
        return x.unit != y.unit && a.productId == b.productId && a.benefitType == b.benefitType && a.period == b.period &&
            words(a.title) == words(b.title) && a.upiSpendCounts == b.upiSpendCounts &&
            a.excludedCategories.toSet() == b.excludedCategories.toSet() && a.eligibleMerchants.toSet() == b.eligibleMerchants.toSet() &&
            // A rule for some shops only does not count everything when it names no category.
            (a.eligibleCategories.toSet() == b.eligibleCategories.toSet() ||
                (a.eligibleMerchants.isEmpty() && (a.eligibleCategories.isEmpty() || b.eligibleCategories.isEmpty()))) &&
            paisePer(x).let { (gain, spend) -> paisePer(y).let { (g, s) -> gain * s == g * spend } } &&
            capInPaise(a) == capInPaise(b)
    }

    /** What is earned, in paise, on how many paise spent. */
    private fun paisePer(earn: Earn): Pair<Long, Long> = when (earn) {
        is Earn.Cashback -> earn.rateBp.toLong() to 10_000L
        is Earn.Points -> earn.points * 100L to earn.perSpendPaise
    }

    private fun capInPaise(r: BenefitRule): Long? = r.cap?.let { if (r.earn is Earn.Points) it.amount * 100 else it.amount }

    private fun words(text: String): String = text.trim().lowercase().replace(SPACES, " ")

    /** All that the engine computes with. */
    private fun terms(r: BenefitRule): List<Any?> = listOf(
        r.productId, r.benefitType, r.period, r.earn, r.cap, r.spendGate, r.quota,
        r.eligibleCategories.toSet(), r.eligibleMerchants.toSet(), r.excludedCategories.toSet(), r.upiSpendCounts,
        // With no figure to compare, what it gives is all there is.
        if (r.hasFigure) null else r.rewardDescription?.let(::words),
    )

    private val SPACES = Regex("\\s+")
    private val FIGURE = Regex("\\d[\\d,]*(\\.\\d+)?")
}
