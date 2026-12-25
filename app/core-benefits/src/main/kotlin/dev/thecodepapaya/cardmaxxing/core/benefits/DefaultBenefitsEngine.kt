package dev.thecodepapaya.cardmaxxing.core.benefits

import dev.thecodepapaya.cardmaxxing.core.benefits.Explain.lastPeriod
import dev.thecodepapaya.cardmaxxing.core.benefits.Explain.money
import dev.thecodepapaya.cardmaxxing.core.benefits.Explain.noun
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
import dev.thecodepapaya.cardmaxxing.core.model.isEstimated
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
                val ctx = InstrumentContext(
                    instrument = inst,
                    product = product,
                    // A day outside 1..31 (4.1) is treated as missing, so only this card's
                    // statement-cycle rules report needs_setup instead of the whole evaluation failing.
                    statementDay = statementDays[inst.id]?.takeIf { it in 1..31 },
                    events = datedEvents[inst.id].orEmpty(),
                    asOf = asOf,
                )
                CardBenefits.of(rulesByProduct[product.id].orEmpty(), asOf).map { ctx.evaluate(it) }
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
            val contributing = ofType.filter { (it.entitlement.available ?: 0) > 0 && it.entitlement.period != null }
            val contributions = contributing.map {
                EntitlementContribution(
                    instrumentId = it.entitlement.instrumentId,
                    ruleId = it.entitlement.ruleId,
                    available = it.entitlement.available!!,
                    periodEnd = it.entitlement.period!!.end,
                )
            }
            val head = "$total ${noun(type, total)} available"
            val explanation = if (contributing.isEmpty()) {
                head
            } else {
                head + ": " + contributing.joinToString(", ") {
                    "${it.entitlement.available} on ${it.card} ${thisPeriod(it.entitlement.period!!.type)}"
                }
            }
            EntitlementTotal(type, total, contributions, explanation)
        }
    }

    private data class DatedEvent(val event: Event, val date: LocalDate)

    private data class Evaluated(val entitlement: Entitlement, val card: String)

    private class InstrumentContext(
        val instrument: Instrument,
        val product: Product,
        val statementDay: Int?,
        val events: List<DatedEvent>,
        val asOf: LocalDate,
    ) {
        val card: String = "${product.shortName} x${instrument.last4}"

        fun evaluate(rule: BenefitRule): Evaluated {
            val shape = shapeOf(rule)
            val current = Periods.containing(rule.countedOver, asOf, statementDay, instrument.cardSince)
                ?: return Evaluated(needsSetup(rule, shape), card)
            val entitlement = when (shape) {
                RuleShape.EARN -> earn(rule, current)
                RuleShape.QUOTA -> quota(rule, current)
                RuleShape.THRESHOLD -> threshold(rule, current)
                RuleShape.INFO -> base(rule, shape, current).copy(
                    status = EntitlementStatus.INFO,
                    explanation = "${rule.title} on $card",
                )
            }
            return Evaluated(entitlement, card)
        }

        /** [CardBenefits.of] gives no rule without a period, and none with a gate over some months. */
        private val BenefitRule.countedOver: PeriodType get() = period ?: notComputed()

        private fun notComputed(): Nothing = error("a rule the engine does not compute")

        private fun shapeOf(rule: BenefitRule): RuleShape = when {
            rule.earn != null -> RuleShape.EARN
            rule.quota != null -> RuleShape.QUOTA
            rule.spendGate != null -> RuleShape.THRESHOLD
            else -> RuleShape.INFO
        }

        private fun base(rule: BenefitRule, shape: RuleShape, period: DateWindow?) = Entitlement(
            instrumentId = instrument.id,
            productId = product.id,
            ruleId = rule.id,
            ruleSeries = rule.series,
            benefitType = rule.benefitType,
            shape = shape,
            status = EntitlementStatus.INFO,
            period = period?.let { BenefitPeriod(rule.countedOver, it.start, it.end) },
            quota = null,
            used = null,
            available = null,
            gate = null,
            earn = null,
            delivery = rule.delivery,
            explanation = "",
        )

        private fun needsSetup(rule: BenefitRule, shape: RuleShape): Entitlement {
            val missing = when (rule.countedOver) {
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

        private fun counts(rule: BenefitRule, category: String?, merchantKey: String?, rail: Rail): Boolean {
            if (!rule.upiSpendCounts && rail == Rail.UPI) return false
            if (category != null && category in rule.excludedCategories) return false
            if (rule.eligibleCategories.isNotEmpty() || rule.eligibleMerchants.isNotEmpty()) {
                val byCategory = category != null && category in rule.eligibleCategories
                val byMerchant = merchantKey != null && merchantKey in rule.eligibleMerchants
                if (!byCategory && !byMerchant) return false
            }
            return true
        }

        /** Signed eligible amounts in [window]: spends positive, refunds negative. */
        private fun eligibleAmounts(rule: BenefitRule, window: DateWindow, estimatedOnly: Boolean = false): List<Long> =
            events.filter { it.date in window && (!estimatedOnly || it.event.isEstimated) }.mapNotNull { (e, _) ->
                when (e) {
                    is Spend -> if (counts(rule, e.category, e.merchantKey, e.rail)) e.amount.value else null
                    is Refund -> if (counts(rule, e.category, e.merchantKey, e.rail)) -e.amount.value else null
                    else -> null
                }
            }

        private fun netEligibleSpend(rule: BenefitRule, window: DateWindow): Long =
            maxOf(0L, eligibleAmounts(rule, window).sum())

        private fun gate(rule: BenefitRule, current: DateWindow): GateProgress? {
            val g = rule.spendGate ?: return null
            val window = when (g.measuredOver) {
                GateMeasuredOver.CURRENT_PERIOD -> current
                GateMeasuredOver.PREVIOUS_PERIOD ->
                    Periods.previous(rule.countedOver, current, statementDay, instrument.cardSince)!!
                GateMeasuredOver.PREVIOUS_MONTHS -> notComputed()
            }
            val spent = netEligibleSpend(rule, window)
            val threshold = g.thresholdPaise.value
            return GateProgress(
                thresholdPaise = g.thresholdPaise,
                measuredOver = g.measuredOver,
                window = window,
                eligibleSpendPaise = Paise(spent),
                remainingPaise = Paise(maxOf(0L, threshold - spent)),
                met = spent >= threshold,
                estimatedPaise = Paise(eligibleAmounts(rule, window, estimatedOnly = true).sum()),
            )
        }

        private fun gateWord(rule: BenefitRule, g: GateProgress): String = when (g.measuredOver) {
            GateMeasuredOver.PREVIOUS_PERIOD -> lastPeriod(rule.countedOver)
            GateMeasuredOver.CURRENT_PERIOD -> thisPeriod(rule.countedOver)
            GateMeasuredOver.PREVIOUS_MONTHS -> notComputed()
        }

        // ------------------------------------------------------------ quota (4.6, 4.8)

        private fun used(rule: BenefitRule, current: DateWindow): Int =
            events.filter { it.date in current }.sumOf { (e, _) ->
                when (e) {
                    is LoungeVoucherIssued -> if (e.benefitType == rule.benefitType) e.count else 0
                    is BenefitUsageLogged -> if (e.benefitType == rule.benefitType) e.count else 0
                    else -> 0
                }
            }

        private fun quota(rule: BenefitRule, current: DateWindow): Entitlement {
            val q = rule.quota!!
            val u = used(rule, current)
            val g = gate(rule, current)
            val type = rule.benefitType
            val thisP = thisPeriod(rule.countedOver)
            val status: EntitlementStatus
            val available: Int
            val explanation: String
            if (g != null && !g.met) {
                status = EntitlementStatus.LOCKED
                available = 0
                explanation = when (g.measuredOver) {
                    GateMeasuredOver.CURRENT_PERIOD ->
                        "0 ${noun(type, 0)} $thisP on $card: spend ${money(g.remainingPaise.value)} more $thisP to unlock $q"
                    GateMeasuredOver.PREVIOUS_PERIOD ->
                        "0 ${noun(type, 0)} $thisP on $card: ${money(g.eligibleSpendPaise.value)} spent " +
                            "${lastPeriod(rule.countedOver)}, ${money(g.thresholdPaise.value)} needed"
                    GateMeasuredOver.PREVIOUS_MONTHS -> notComputed()
                }
            } else {
                available = maxOf(0, q - u)
                if (available > 0) {
                    status = EntitlementStatus.UNLOCKED
                    val reason = if (g == null) {
                        "included with the card"
                    } else {
                        "unlocked by ${money(g.eligibleSpendPaise.value)} spend ${gateWord(rule, g)}"
                    }
                    val usedNote = if (u > 0) " ($u of $q used)" else ""
                    explanation = "$available ${noun(type, available)} $thisP on $card: $reason$usedNote"
                } else {
                    status = EntitlementStatus.EXHAUSTED
                    explanation = "0 ${noun(type, 0)} left $thisP on $card: all $q used"
                }
            }
            return base(rule, RuleShape.QUOTA, current).copy(
                status = status,
                quota = q,
                used = u,
                available = available,
                gate = g,
                explanation = explanation,
            )
        }

        // ------------------------------------------------------------ threshold (4.5, 4.8)

        private fun threshold(rule: BenefitRule, current: DateWindow): Entitlement {
            val g = gate(rule, current)!!
            val s = money(g.eligibleSpendPaise.value)
            val t = money(g.thresholdPaise.value)
            val (status, explanation) = when {
                g.met -> EntitlementStatus.ACHIEVED to
                    "${rule.title} on $card: unlocked by $s spend ${gateWord(rule, g)}"
                g.measuredOver == GateMeasuredOver.CURRENT_PERIOD -> EntitlementStatus.IN_PROGRESS to
                    "${rule.title} on $card: $s of $t spent ${thisPeriod(rule.countedOver)}, " +
                    "${money(g.remainingPaise.value)} to go"
                else -> EntitlementStatus.MISSED to
                    "${rule.title} on $card: $s spent ${lastPeriod(rule.countedOver)}, $t needed"
            }
            return base(rule, RuleShape.THRESHOLD, current).copy(status = status, gate = g, explanation = explanation)
        }

        // ------------------------------------------------------------ earn (4.7, 4.8)

        private fun earnFor(earn: Earn, amount: Long): Long = when (earn) {
            is Earn.Cashback -> Math.floorDiv(Math.multiplyExact(amount, earn.rateBp.toLong()), 10_000L)
            is Earn.Points -> Math.floorDiv(amount, earn.perSpendPaise) * earn.points
        }

        private fun earn(rule: BenefitRule, current: DateWindow): Entitlement {
            val earn = rule.earn!!
            val amounts = eligibleAmounts(rule, current)
            val spent = maxOf(0L, amounts.sum())
            // A refund subtracts what the same amount would have earned: compute on the absolute amount, then negate.
            val uncapped = maxOf(0L, amounts.sumOf { if (it >= 0) earnFor(earn, it) else -earnFor(earn, -it) })
            val cap = rule.cap?.amount
            val earned = if (cap != null) minOf(uncapped, cap) else uncapped
            val capped = cap != null && uncapped >= cap
            val thisP = thisPeriod(rule.countedOver)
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
                ),
                explanation = explanation,
            )
        }
    }
}
