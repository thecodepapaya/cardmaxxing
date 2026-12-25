package dev.thecodepapaya.cardmaxxing.core.benefits

import dev.thecodepapaya.cardmaxxing.core.model.catalog.NotEarned
import dev.thecodepapaya.cardmaxxing.core.model.BenefitType
import dev.thecodepapaya.cardmaxxing.core.model.Paise
import dev.thecodepapaya.cardmaxxing.core.model.catalog.BenefitRule
import dev.thecodepapaya.cardmaxxing.core.model.catalog.Cap
import dev.thecodepapaya.cardmaxxing.core.model.catalog.Delivery
import dev.thecodepapaya.cardmaxxing.core.model.catalog.Earn
import dev.thecodepapaya.cardmaxxing.core.model.catalog.GateMeasuredOver
import dev.thecodepapaya.cardmaxxing.core.model.catalog.PeriodType
import dev.thecodepapaya.cardmaxxing.core.model.catalog.QuotaLimit
import dev.thecodepapaya.cardmaxxing.core.model.catalog.SpendGate
import dev.thecodepapaya.cardmaxxing.core.model.catalog.SpendRegion
import java.time.LocalDate
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** catalog-schema.md 4.2: what counts as a benefit, repeats, and what earns nothing. All rules are synthetic. */
class CardBenefitsTest {
    private val today = LocalDate.parse("2026-12-23")

    private fun rule(series: String, type: BenefitType = BenefitType.OTHER) = BenefitRule(
        id = "$series.v1", series = series, productId = "nwb-aurora-credit", benefitType = type, title = "A title",
        period = PeriodType.CALENDAR_QUARTER, quota = null, spendGate = null, earn = null, cap = null,
        eligibleCategories = emptyList(), eligibleMerchants = emptyList(), excludedCategories = emptyList(), upiSpendCounts = true,
        delivery = Delivery.REWARD_POINTS, rewardDescription = null, effectiveFrom = LocalDate.parse("2025-01-01"), effectiveTo = null,
        citations = emptyList(),
    )

    private fun cashback(series: String, bp: Int = 100) = rule(series, BenefitType.CASHBACK).copy(earn = Earn.Cashback(bp), cap = Cap(100_000))
    private fun milestone(series: String, rupees: Long = 50_000) =
        rule(series, BenefitType.MILESTONE_REWARD).copy(spendGate = SpendGate(Paise(rupees * 100), GateMeasuredOver.CURRENT_PERIOD))

    private fun kept(vararg rules: BenefitRule): List<String> {
        val forward = CardBenefits.of(rules.toList(), today)
        assertEquals(forward, CardBenefits.of(rules.reversed(), today), "the order of the rules decides nothing")
        return forward.map { it.series }
    }

    private fun notEarnedOn(vararg rules: BenefitRule, stated: NotEarned? = null) = CardBenefits.notEarnedOn(rules.toList(), stated, today)
    private fun notEarned(vararg rules: BenefitRule, stated: NotEarned? = null) = notEarnedOn(*rules, stated = stated).categories

    @Test
    fun `a rule that only excludes or only describes is not a benefit`() {
        assertFalse(CardBenefits.gives(rule("a").copy(excludedCategories = listOf("rent"), rewardDescription = "Nothing on rent.")))
        assertFalse(CardBenefits.gives(rule("a").copy(rewardDescription = "Points can be earned on UPI purchases.")))
        assertFalse(CardBenefits.gives(rule("a")))
        assertFalse(CardBenefits.gives(rule("a", BenefitType.WELCOME_BENEFIT).copy(rewardDescription = " ")))
    }

    @Test
    fun `a benefit without a limit, and one of a kind that describes itself, are benefits`() {
        assertTrue(CardBenefits.gives(rule("a", BenefitType.DOMESTIC_AIRPORT_LOUNGE).copy(period = null, unlimited = true)))
        for (type in BenefitType.entries.filter { it.isDescribed }) {
            assertTrue(CardBenefits.gives(rule("a", type).copy(period = null, rewardDescription = "Someone to call")), "$type")
            assertFalse(CardBenefits.gives(rule("a", type).copy(period = null, rewardDescription = " ")), "$type")
        }
    }

    @Test
    fun `an unlimited count, a second limit, the months of a gate and the region tell benefits apart`() {
        val visits = rule("a", BenefitType.GOLF_ROUND).copy(quota = 8)
        val gated = milestone("m").copy(spendGate = SpendGate(Paise(1), GateMeasuredOver.PREVIOUS_MONTHS, months = 3))
        assertEquals(listOf("a", "b", "c"), kept(visits, visits.copy(series = "b", quota = null, unlimited = true), visits.copy(series = "c", quotaLimit = QuotaLimit(2, PeriodType.CALENDAR_MONTH))))
        assertEquals(listOf("m", "n"), kept(gated, gated.copy(series = "n", spendGate = gated.spendGate!!.copy(months = 6))))
        assertEquals(listOf("a", "b"), kept(cashback("a"), cashback("b").copy(spendRegion = SpendRegion.FOREIGN)))
        assertEquals(listOf("b"), kept(visits, visits.copy(series = "b", note = "Weekdays only")), "a note is wording")
    }

    @Test
    fun `two covers with one spend gate are two`() {
        fun cover(series: String, gives: String) = milestone(series).copy(benefitType = BenefitType.INSURANCE_COVER, rewardDescription = gives)
        assertEquals(listOf("a", "c"), kept(cover("a", "Accident cover"), cover("b", "Lost card cover"), cover("c", "Lost  card cover")))
    }

    @Test
    fun `earning abroad does not take a category off what the card earns nothing on`() {
        val abroad = cashback("b", bp = 500).copy(spendRegion = SpendRegion.FOREIGN)
        assertEquals(setOf("fuel"), notEarned(cashback("a").copy(excludedCategories = listOf("fuel")), abroad))
    }

    @Test
    fun `a rate, a count, a gate or a stated welcome gift is a benefit of any type`() {
        assertTrue(CardBenefits.gives(rule("a").copy(earn = Earn.Points(1, 10_000))))
        assertTrue(CardBenefits.gives(rule("a").copy(quota = 2)))
        assertTrue(CardBenefits.gives(milestone("a").copy(benefitType = BenefitType.OTHER)))
        assertTrue(CardBenefits.gives(rule("a", BenefitType.WELCOME_BENEFIT).copy(rewardDescription = "A ₹500 voucher")))
    }

    @Test
    fun `only products with a benefit have benefits`() {
        val excludes = rule("a").copy(productId = "p1", excludedCategories = listOf("rent"))
        assertEquals(setOf("nwb-aurora-credit"), CardBenefits.productsWithBenefits(listOf(excludes, cashback("b"))))
    }

    @Test
    fun `a repeat is one benefit whatever its title, text or list order`() {
        val a = cashback("a").copy(excludedCategories = listOf("fuel", "rent"))
        val b = a.copy(id = "b.v1", series = "b", title = "Another title", excludedCategories = listOf("rent", "fuel"), delivery = Delivery.STATEMENT_CREDIT)
        assertEquals(listOf("b"), kept(a, b), "same date: the greatest series")
        assertEquals(listOf("a"), kept(a.copy(effectiveFrom = LocalDate.parse("2026-01-01")), b), "the newest wins")
        assertEquals(listOf("m"), kept(milestone("m").copy(rewardDescription = "500 points"), milestone("n")), "the one that says what it gives")
    }

    @Test
    fun `milestones at one spend that give different amounts are two`() {
        fun gives(series: String, text: String?) = milestone(series).copy(rewardDescription = text)
        assertEquals(listOf("a", "b"), kept(gives("a", "Voucher worth Rs. 1000"), gives("b", "500 points"), gives("c", null)))
        assertEquals(listOf("b"), kept(gives("a", "Voucher worth Rs. 1000."), gives("b", "₹1,000 gift voucher")))
    }

    /** As one bank's FAQ and terms state it: rupees against points, everything against a list of categories. */
    private val inRupees = cashback("a").copy(title = "1% CashBack on other spends", excludedCategories = listOf("fuel", "rent"))
    private val inPoints = inRupees.copy(
        id = "b.v1", series = "b", title = "1% Cashback on  other spends", earn = Earn.Points(1, 10_000), cap = Cap(1_000),
        eligibleCategories = listOf("dining", "groceries"), effectiveFrom = LocalDate.parse("2026-01-01"),
    )

    @Test
    fun `one earning benefit in rupees and in points is one, and the wider rule is kept`() {
        assertEquals(listOf("a"), kept(inRupees, inPoints))
        assertEquals(listOf("a"), kept(inRupees, inPoints.copy(eligibleCategories = emptyList(), effectiveFrom = inRupees.effectiveFrom)))
    }

    @Test
    fun `the same title does not join earning benefits that differ`() {
        val others = listOf(
            inPoints.copy(title = "1% on dining"), inPoints.copy(earn = Earn.Points(2, 10_000)), inPoints.copy(cap = Cap(500)), inPoints.copy(cap = null),
            inPoints.copy(period = PeriodType.CALENDAR_MONTH), inPoints.copy(benefitType = BenefitType.REWARD_RATE), inPoints.copy(upiSpendCounts = false),
            inPoints.copy(excludedCategories = listOf("fuel")), inPoints.copy(eligibleMerchants = listOf("acme store")),
        )
        others.forEach { assertEquals(listOf("a", "b"), kept(inRupees, it), it.toString()) }
        assertEquals(listOf("a", "b"), kept(inRupees.copy(eligibleCategories = listOf("travel")), inPoints), "two lists of categories")
        val lounge = rule("l", BenefitType.DOMESTIC_AIRPORT_LOUNGE).copy(quota = 1)
        assertEquals(listOf("l", "m"), kept(lounge, lounge.copy(id = "m.v1", series = "m", quota = 2)), "counts are never joined by title")
    }

    @Test
    fun `any difference in figures or scope is another benefit`() {
        val a = cashback("a")
        val others = listOf(
            cashback("b", bp = 200), cashback("c").copy(cap = Cap(50_000)), cashback("d").copy(cap = null),
            cashback("e").copy(period = PeriodType.CALENDAR_MONTH), cashback("f").copy(eligibleCategories = listOf("dining")),
            cashback("g").copy(eligibleMerchants = listOf("acme store")), cashback("h").copy(excludedCategories = listOf("rent")),
            cashback("i").copy(upiSpendCounts = false), cashback("j").copy(benefitType = BenefitType.REWARD_RATE),
        )
        assertEquals(listOf("a") + others.map { it.series }, kept(a, *others.toTypedArray()))
        assertEquals(listOf("m", "n"), kept(milestone("m"), milestone("n", rupees = 1_00_000)))
    }

    @Test
    fun `two welcome gifts are one only when they give the same`() {
        fun welcome(series: String, gives: String) = rule(series, BenefitType.WELCOME_BENEFIT).copy(rewardDescription = gives)
        assertEquals(listOf("a", "c"), kept(welcome("a", "A voucher"), welcome("b", "1,000 points"), welcome("c", "1,000  Points ")))
    }

    @Test
    fun `a repeat that has ended does not hide the one in force`() {
        val ended = cashback("b").copy(effectiveFrom = LocalDate.parse("2026-02-01"), effectiveTo = LocalDate.parse("2026-06-30"))
        assertEquals(listOf("a"), kept(cashback("a"), ended))
    }

    @Test
    fun `a category is not earned on when no earning rule counts it`() {
        val base = cashback("a").copy(excludedCategories = listOf("fuel", "utilities", "dining"))
        val utilities = cashback("b").copy(eligibleCategories = listOf("utilities"))
        val shop = cashback("c", bp = 500).copy(eligibleMerchants = listOf("acme store"), excludedCategories = listOf("gift_cards"))
        // Utilities earn through their own rule, gift cards through the base rule; a shop's rule says nothing about dining.
        assertEquals(setOf("fuel", "dining"), notEarned(base, utilities, shop))
        assertEquals(emptySet<String>(), notEarned(cashback("a")))
    }

    @Test
    fun `what the bank says for the whole card counts unless a rule earns on that category by name`() {
        val stated = NotEarned(listOf("rent"), listOf("6513"), emptyList())
        assertEquals(setOf("rent"), notEarned(cashback("a"), stated = stated), "a rate on everything does not take it away")
        assertEquals(setOf("rent"), notEarned(stated = stated), "also with no rule at all")
        assertEquals(emptySet<String>(), notEarned(cashback("a").copy(eligibleCategories = listOf("rent")), stated = stated))
        assertEquals(setOf("fuel", "rent"), notEarned(cashback("a").copy(excludedCategories = listOf("fuel")), stated = stated))
    }

    @Test
    fun `its codes are those the earning rules and the card leave out, each once`() {
        val a = cashback("a").copy(mccExclude = listOf("5541", "6513"))
        val b = cashback("b", bp = 200).copy(eligibleCategories = listOf("travel"), mccInclude = listOf("3000-3299"))
        val gate = milestone("m").copy(mccExclude = listOf("7995"), mccInclude = listOf("5411"))
        val on = notEarnedOn(a, b, gate, stated = NotEarned(emptyList(), listOf("6513", "8999"), emptyList()))
        assertEquals(listOf("5541", "6513", "8999"), on.codes.toList())
        assertEquals(setOf("3000-3299"), on.countedCodes)
    }

    @Test
    fun `only earning rules say what is not earned on`() {
        val waiver = rule("f", BenefitType.FUEL_SURCHARGE_WAIVER).copy(earn = Earn.Cashback(100), eligibleCategories = listOf("fuel"))
        val gate = milestone("m").copy(excludedCategories = listOf("rent"))
        assertEquals(setOf("fuel"), notEarned(cashback("a").copy(excludedCategories = listOf("fuel")), waiver, gate))
    }
}
