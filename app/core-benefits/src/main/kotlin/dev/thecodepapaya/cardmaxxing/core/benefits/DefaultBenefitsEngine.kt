package dev.thecodepapaya.cardmaxxing.core.benefits

import dev.thecodepapaya.cardmaxxing.core.benefits.Explain.lastPeriod
import dev.thecodepapaya.cardmaxxing.core.benefits.Explain.money
import dev.thecodepapaya.cardmaxxing.core.benefits.Explain.noun
import dev.thecodepapaya.cardmaxxing.core.benefits.Explain.previousMonths
import dev.thecodepapaya.cardmaxxing.core.benefits.Explain.thisPeriod
import dev.thecodepapaya.cardmaxxing.core.benefits.Explain.unit
import dev.thecodepapaya.cardmaxxing.core.model.BenefitPeriod
import dev.thecodepapaya.cardmaxxing.core.model.BenefitType
import dev.thecodepapaya.cardmaxxing.core.model.BenefitUsageLogged
import dev.thecodepapaya.cardmaxxing.core.model.DateWindow
import dev.thecodepapaya.cardmaxxing.core.model.EarnProgress
import dev.thecodepapaya.cardmaxxing.core.model.Entitlement
import dev.thecodepapaya.cardmaxxing.core.model.EntitlementContribution
import dev.thecodepapaya.cardmaxxing.core.model.EntitlementState
import dev.thecodepapaya.cardmaxxing.core.model.EntitlementStatus
import dev.thecodepapaya.cardmaxxing.core.model.EntitlementTotal
import dev.thecodepapaya.cardmaxxing.core.model.Event
import dev.thecodepapaya.cardmaxxing.core.model.GateProgress
import dev.thecodepapaya.cardmaxxing.core.model.Instrument
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentId
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentKind
import dev.thecodepapaya.cardmaxxing.core.model.LoungeVoucherIssued
import dev.thecodepapaya.cardmaxxing.core.model.Paise
import dev.thecodepapaya.cardmaxxing.core.model.QuotaLimitProgress
import dev.thecodepapaya.cardmaxxing.core.model.Rail
import dev.thecodepapaya.cardmaxxing.core.model.Refund
import dev.thecodepapaya.cardmaxxing.core.model.RuleShape
import dev.thecodepapaya.cardmaxxing.core.model.Spend
import dev.thecodepapaya.cardmaxxing.core.model.catalog.BenefitRule
import dev.thecodepapaya.cardmaxxing.core.model.catalog.CatalogSnapshot
import dev.thecodepapaya.cardmaxxing.core.model.catalog.Earn
import dev.thecodepapaya.cardmaxxing.core.model.catalog.GateMeasuredOver
import dev.thecodepapaya.cardmaxxing.core.model.catalog.PeriodType
import dev.thecodepapaya.cardmaxxing.core.model.catalog.Product
import dev.thecodepapaya.cardmaxxing.core.model.catalog.SpendRegion
import dev.thecodepapaya.cardmaxxing.core.model.isEstimated
import dev.thecodepapaya.cardmaxxing.core.model.isUnconverted
import dev.thecodepapaya.cardmaxxing.core.model.serialization.indiaDate
import dev.thecodepapaya.cardmaxxing.core.ports.BenefitsEngine
import java.time.LocalDate

/**
 * The benefits engine (D24): a pure, deterministic function of catalog, instruments, statement days, events and an
 * as-of date. No LLM, no clock, no I/O, no randomness. Semantics and explanation templates: catalog-schema.md
 * section 4. Acceptance tests: docs/specs/fixtures/benefits.
 */
class DefaultBenefitsEngine : BenefitsEngine {

    override fun evaluate(
        catalog: CatalogSnapshot,
        instruments: List<Instrument>,
        statementDays: Map<InstrumentId, Int>,
        events: List<Event>,
        asOf: LocalDate,
    ): EntitlementState {
        val products = catalog.products.associateBy { it.id }
        val rulesByProduct = catalog.benefitRules.groupBy { it.productId }

        // Events dated after as-of never count (4.1). Group the rest by instrument once.
        val datedEvents = events
            .map { DatedEvent(it, it.occurredAt.indiaDate()) }
            .filter { !it.date.isAfter(asOf) }
            .groupBy { it.event.instrumentId }

        val evaluated = instruments
            .filter { it.kind != InstrumentKind.BANK_ACCOUNT && !it.archived && it.productId != null }
            .mapNotNull { inst -> products[inst.productId]?.let { inst to it } }
            .sortedBy { it.first.id.value }
            .flatMap { (inst, product) ->
                val rules = CardBenefits.of(rulesByProduct[product.id].orEmpty(), asOf)
                val ctx = InstrumentContext(
                    instrument = inst,
                    product = product,
                    rules = rules,
                    // A day outside 1..31 (4.1) is treated as missing, so only this card's
                    // statement-cycle rules report needs_setup instead of the whole evaluation failing.
                    statementDay = statementDays[inst.id]?.takeIf { it in 1..31 },
                    events = datedEvents[inst.id].orEmpty(),
                    asOf = asOf,
                )
                rules.map { ctx.evaluate(it) }
            }

        val entitlements = evaluated.map { it.entitlement }
        return EntitlementState(asOf = asOf, entitlements = entitlements, totals = totals(evaluated))
    }

    private fun totals(evaluated: List<Evaluated>): List<EntitlementTotal> {
        val quota = evaluated.filter { it.entitlement.shape == RuleShape.QUOTA }
        return BenefitType.entries.mapNotNull { type ->
            val ofType = quota.filter { it.entitlement.benefitType == type }
            if (ofType.isEmpty()) return@mapNotNull null
            val total = ofType.sumOf { it.entitlement.available ?: 0 }
            val unlimitedCards = ofType.filter { it.entitlement.unlimited && it.entitlement.status == EntitlementStatus.UNLOCKED }
                .distinctBy { it.entitlement.instrumentId }.size
            val contributing = ofType.mapNotNull { e ->
                val available = e.entitlement.available?.takeIf { it > 0 } ?: return@mapNotNull null
                val period = e.entitlement.availablePeriod ?: return@mapNotNull null
                val part = "$available on ${e.card} ${thisPeriod(period.type)}"
                EntitlementContribution(e.entitlement.instrumentId, e.entitlement.ruleId, available, period.end) to part
            }
            val contributions = contributing.map { it.first }
            val onCards = "on $unlimitedCards ${if (unlimitedCards == 1) "card" else "cards"}"
            val head = when {
                unlimitedCards == 0 -> "$total ${noun(type, total)} available"
                total == 0 -> "Unlimited ${noun(type, 0)} $onCards"
                else -> "$total ${noun(type, total)} available, and unlimited $onCards"
            }
            val explanation = head + if (contributing.isEmpty()) "" else contributing.joinToString(", ", prefix = ": ") { it.second }
            EntitlementTotal(type, total, contributions, explanation, unlimitedCards)
        }
    }

    private data class DatedEvent(val event: Event, val date: LocalDate)

    private data class Evaluated(val entitlement: Entitlement, val card: String)

    private class InstrumentContext(
        val instrument: Instrument,
        val product: Product,
        /** The benefits of [product] now. */
        val rules: List<BenefitRule>,
        val statementDay: Int?,
        val events: List<DatedEvent>,
        val asOf: LocalDate,
    ) {
        val card: String = "${product.shortName} x${instrument.last4}"

        fun evaluate(rule: BenefitRule): Evaluated {
            val shape = shapeOf(rule)
            val current = rule.period?.let { period(it) ?: return Evaluated(needsSetup(rule, shape), card) }
            val entitlement = when (shape) {
                RuleShape.EARN -> earn(rule, checkNotNull(current))
                RuleShape.QUOTA -> if (rule.unlimited) unlimited(rule, current) else quota(rule, checkNotNull(current))
                RuleShape.THRESHOLD -> threshold(rule, current)
                RuleShape.INFO -> base(rule, shape, current).copy(
                    status = EntitlementStatus.INFO,
                    explanation = "${rule.title} on $card",
                )
            }
            return Evaluated(entitlement, card)
        }

        /** The period of [type] that as-of is in; null while the date it runs from is not known. */
        private fun period(type: PeriodType): BenefitPeriod? =
            Periods.containing(type, asOf, statementDay, instrument.cardSince)?.let { BenefitPeriod(type, it.start, it.end) }

        private val BenefitPeriod.window: DateWindow get() = DateWindow(start, end)

        /** " this quarter", or nothing for a rule with no period. */
        private fun inThis(period: BenefitPeriod?): String = period?.let { " " + thisPeriod(it.type) }.orEmpty()

        private fun shapeOf(rule: BenefitRule): RuleShape = when {
            rule.earn != null -> RuleShape.EARN
            rule.quota != null || rule.unlimited -> RuleShape.QUOTA
            rule.spendGate != null -> RuleShape.THRESHOLD
            else -> RuleShape.INFO
        }

        private fun base(rule: BenefitRule, shape: RuleShape, period: BenefitPeriod?) = Entitlement(
            instrumentId = instrument.id,
            productId = product.id,
            ruleId = rule.id,
            ruleSeries = rule.series,
            benefitType = rule.benefitType,
            shape = shape,
            status = EntitlementStatus.INFO,
            period = period,
            quota = null,
            used = null,
            available = null,
            gate = null,
            earn = null,
            delivery = rule.delivery,
            explanation = "",
            unlimited = rule.unlimited,
        )

        private fun needsSetup(rule: BenefitRule, shape: RuleShape): Entitlement {
            val missing = when (rule.period) {
                PeriodType.STATEMENT_CYCLE -> "needs the statement day"
                else -> "needs the card anniversary date"
            }
            return base(rule, shape, null).copy(
                status = EntitlementStatus.NEEDS_SETUP,
                quota = if (shape == RuleShape.QUOTA) rule.quota else null,
                available = if (shape == RuleShape.QUOTA) 0 else null,
                explanation = "${rule.title} on $card: $missing",
            )
        }

        // ------------------------------------------------------------ eligibility (4.4)

        private fun counts(rule: BenefitRule, category: String?, merchantKey: String?, rail: Rail, international: Boolean): Boolean {
            if (rule.spendRegion != null && international != (rule.spendRegion == SpendRegion.FOREIGN)) return false
            if (!rule.upiSpendCounts && rail == Rail.UPI) return false
            if (category != null && category in rule.excludedCategories) return false
            if (rule.eligibleCategories.isNotEmpty() || rule.eligibleMerchants.isNotEmpty()) {
                val byCategory = category != null && category in rule.eligibleCategories
                val byMerchant = merchantKey != null && merchantKey in rule.eligibleMerchants
                if (!byCategory && !byMerchant) return false
            }
            return true
        }

        /** The spends and refunds in [window] that count for [rule]. */
        private fun eligible(rule: BenefitRule, window: DateWindow): List<Event> =
            events.filter { it.date in window }.map { it.event }.filter { e ->
                when (e) {
                    is Spend -> counts(rule, e.category, e.merchantKey, e.rail, e.international)
                    is Refund -> counts(rule, e.category, e.merchantKey, e.rail, e.international)
                    else -> false
                }
            }

        /** Rupees, signed: spends positive, refunds negative. One not in rupees yet is 0. */
        private fun List<Event>.amounts(): List<Long> = mapNotNull { e ->
            when (e) {
                is Spend -> e.amount.value
                is Refund -> -e.amount.value
                else -> null
            }
        }

        private fun List<Event>.unconverted(): Int = count { it is Spend && it.isUnconverted }

        private fun gate(rule: BenefitRule, current: BenefitPeriod?): GateProgress? {
            val g = rule.spendGate ?: return null
            val window = when (g.measuredOver) {
                GateMeasuredOver.CURRENT_PERIOD -> checkNotNull(current).window
                GateMeasuredOver.PREVIOUS_PERIOD ->
                    Periods.previous(checkNotNull(current).type, current.window, statementDay, instrument.cardSince)!!
                GateMeasuredOver.PREVIOUS_MONTHS -> Periods.previousMonths(asOf, checkNotNull(g.months))
            }
            val counted = eligible(rule, window)
            val spent = maxOf(0L, counted.amounts().sum())
            val threshold = g.thresholdPaise.value
            return GateProgress(
                thresholdPaise = g.thresholdPaise,
                measuredOver = g.measuredOver,
                window = window,
                eligibleSpendPaise = Paise(spent),
                remainingPaise = Paise(maxOf(0L, threshold - spent)),
                met = spent >= threshold,
                estimatedPaise = Paise(counted.filter { it.isEstimated }.amounts().sum()),
                unconverted = counted.unconverted(),
            )
        }

        /** When the gate's spending is or was: "this quarter", "last quarter", "in the previous 3 months". */
        private fun gateWord(rule: BenefitRule): String {
            val gate = checkNotNull(rule.spendGate)
            return when (gate.measuredOver) {
                GateMeasuredOver.PREVIOUS_PERIOD -> lastPeriod(checkNotNull(rule.period))
                GateMeasuredOver.CURRENT_PERIOD -> thisPeriod(checkNotNull(rule.period))
                GateMeasuredOver.PREVIOUS_MONTHS -> previousMonths(checkNotNull(gate.months))
            }
        }

        private fun reason(rule: BenefitRule, g: GateProgress?): String =
            if (g == null) "included with the card" else "unlocked by ${money(g.eligibleSpendPaise.value)} spend ${gateWord(rule)}"

        // ------------------------------------------------------------ quota (4.6, 4.8)

        private fun used(rule: BenefitRule, window: DateWindow): Int =
            events.filter { it.date in window }.sumOf { (e, _) ->
                when (e) {
                    is LoungeVoucherIssued -> if (CardBenefits.usedOn(rules, e.benefitType, null) === rule) e.count else 0
                    is BenefitUsageLogged -> if (CardBenefits.usedOn(rules, e.benefitType, e.ruleSeries) === rule) e.count else 0
                    else -> 0
                }
            }

        private fun quota(rule: BenefitRule, current: BenefitPeriod): Entitlement {
            val q = rule.quota!!
            val u = used(rule, current.window)
            val left = maxOf(0, q - u)
            val limit = rule.quotaLimit?.let { l ->
                val over = checkNotNull(period(l.period))
                val usedInIt = used(rule, over.window)
                QuotaLimitProgress(l.quota, usedInIt, over, binds = maxOf(0, l.quota - usedInIt) < left)
            }
            val binding = limit?.takeIf { it.binds }
            val available = if (binding != null) maxOf(0, binding.quota - binding.used) else left
            val g = gate(rule, current)
            val type = rule.benefitType
            val thisP = thisPeriod((binding?.period ?: current).type)
            val base = base(rule, RuleShape.QUOTA, current).copy(quota = q, used = u, available = available, gate = g, quotaLimit = limit)
            return when {
                g != null && !g.met -> base.copy(status = EntitlementStatus.LOCKED, available = 0, explanation = locked(rule, current, g, q.toString()))
                available > 0 -> {
                    val usedNote = when {
                        binding != null -> " ($u of $q used ${thisPeriod(current.type)})"
                        u > 0 -> " ($u of $q used)"
                        else -> ""
                    }
                    base.copy(status = EntitlementStatus.UNLOCKED, explanation = "$available ${noun(type, available)} $thisP on $card: ${reason(rule, g)}$usedNote")
                }
                else -> base.copy(
                    status = EntitlementStatus.EXHAUSTED,
                    explanation = "0 ${noun(type, 0)} left $thisP on $card: all " + (if (binding != null) "${binding.quota} for $thisP" else "$q") + " used",
                )
            }
        }

        private fun unlimited(rule: BenefitRule, current: BenefitPeriod?): Entitlement {
            val g = gate(rule, current)
            val nouns = noun(rule.benefitType, 0)
            val base = base(rule, RuleShape.QUOTA, current).copy(gate = g)
            return if (g != null && !g.met) {
                base.copy(status = EntitlementStatus.LOCKED, available = 0, explanation = locked(rule, current, g, "unlimited $nouns"))
            } else {
                base.copy(status = EntitlementStatus.UNLOCKED, explanation = "Unlimited $nouns on $card: ${reason(rule, g)}")
            }
        }

        /** Why nothing is there yet; [prize] is what the spending unlocks. */
        private fun locked(rule: BenefitRule, current: BenefitPeriod?, g: GateProgress, prize: String): String {
            val thisP = inThis(current)
            return "0 ${noun(rule.benefitType, 0)}$thisP on $card: " + if (g.measuredOver == GateMeasuredOver.CURRENT_PERIOD) {
                "spend ${money(g.remainingPaise.value)} more$thisP to unlock $prize"
            } else {
                "${money(g.eligibleSpendPaise.value)} spent ${gateWord(rule)}, ${money(g.thresholdPaise.value)} needed"
            }
        }

        // ------------------------------------------------------------ threshold (4.5, 4.8)

        private fun threshold(rule: BenefitRule, current: BenefitPeriod?): Entitlement {
            val g = gate(rule, current)!!
            val s = money(g.eligibleSpendPaise.value)
            val t = money(g.thresholdPaise.value)
            val (status, explanation) = when {
                g.met -> EntitlementStatus.ACHIEVED to
                    "${rule.title} on $card: unlocked by $s spend ${gateWord(rule)}"
                g.measuredOver == GateMeasuredOver.CURRENT_PERIOD -> EntitlementStatus.IN_PROGRESS to
                    "${rule.title} on $card: $s of $t spent${inThis(current)}, " +
                    "${money(g.remainingPaise.value)} to go"
                else -> EntitlementStatus.MISSED to
                    "${rule.title} on $card: $s spent ${gateWord(rule)}, $t needed"
            }
            return base(rule, RuleShape.THRESHOLD, current).copy(status = status, gate = g, explanation = explanation)
        }

        // ------------------------------------------------------------ earn (4.7, 4.8)

        private fun earnFor(earn: Earn, amount: Long): Long = when (earn) {
            is Earn.Cashback -> Math.floorDiv(Math.multiplyExact(amount, earn.rateBp.toLong()), 10_000L)
            is Earn.Points -> Math.floorDiv(amount, earn.perSpendPaise) * earn.points
        }

        private fun earn(rule: BenefitRule, current: BenefitPeriod): Entitlement {
            val earn = rule.earn!!
            val counted = eligible(rule, current.window)
            val amounts = counted.amounts()
            val spent = maxOf(0L, amounts.sum())
            // A refund subtracts what the same amount would have earned: compute on the absolute amount, then negate.
            val uncapped = maxOf(0L, amounts.sumOf { if (it >= 0) earnFor(earn, it) else -earnFor(earn, -it) })
            val cap = rule.cap?.amount
            val earned = if (cap != null) minOf(uncapped, cap) else uncapped
            val capped = cap != null && uncapped >= cap
            val thisP = thisPeriod(current.type)
            val explanation = when {
                capped -> "${rule.title} on $card: ${unit(earn.unit, cap)} earned $thisP, cap reached"
                else -> {
                    val main = "${rule.title} on $card: ${unit(earn.unit, earned)} earned $thisP on ${money(spent)} eligible spend"
                    if (cap != null) "$main, ${unit(earn.unit, cap - earned)} left before the cap" else main
                }
            }
            return base(rule, RuleShape.EARN, current).copy(
                status = if (capped) EntitlementStatus.CAPPED else EntitlementStatus.EARNING,
                earn = EarnProgress(
                    unit = earn.unit,
                    eligibleSpendPaise = Paise(spent),
                    earned = earned,
                    uncapped = uncapped,
                    cap = cap,
                    unconverted = counted.unconverted(),
                ),
                explanation = explanation,
            )
        }
    }
}
