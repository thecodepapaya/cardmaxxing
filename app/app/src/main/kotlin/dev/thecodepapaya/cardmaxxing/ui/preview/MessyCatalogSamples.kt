package dev.thecodepapaya.cardmaxxing.ui.preview

import dev.thecodepapaya.cardmaxxing.core.benefits.DefaultBenefitsEngine
import dev.thecodepapaya.cardmaxxing.core.model.BenefitType
import dev.thecodepapaya.cardmaxxing.core.model.EntitlementState
import dev.thecodepapaya.cardmaxxing.core.model.Paise
import dev.thecodepapaya.cardmaxxing.core.model.catalog.BenefitRule
import dev.thecodepapaya.cardmaxxing.core.model.catalog.Cap
import dev.thecodepapaya.cardmaxxing.core.model.catalog.CatalogSnapshot
import dev.thecodepapaya.cardmaxxing.core.model.catalog.Delivery
import dev.thecodepapaya.cardmaxxing.core.model.catalog.Earn
import dev.thecodepapaya.cardmaxxing.core.model.catalog.GateMeasuredOver
import dev.thecodepapaya.cardmaxxing.core.model.catalog.NotEarned
import dev.thecodepapaya.cardmaxxing.core.model.catalog.PeriodType
import dev.thecodepapaya.cardmaxxing.core.model.catalog.SpendCategory
import dev.thecodepapaya.cardmaxxing.core.model.catalog.SpendGate
import dev.thecodepapaya.cardmaxxing.ui.benefits.BenefitsPresenter
import dev.thecodepapaya.cardmaxxing.ui.benefits.BenefitsUiState
import dev.thecodepapaya.cardmaxxing.ui.carddetail.CardDetailPresenter
import dev.thecodepapaya.cardmaxxing.ui.carddetail.CardDetailUiState
import dev.thecodepapaya.cardmaxxing.ui.home.HomePresenter
import dev.thecodepapaya.cardmaxxing.ui.home.HomeUiState

/**
 * A list of cards as a scraper can get it wrong: on the Aurora card, rules that only say what earns nothing, one that only
 * describes, and benefits stated twice. The screens are built through the real engine and presenters, and must read the
 * same with [messy] as with [clean], which has each benefit once. Synthetic, on top of [FakeData].
 */
object MessyCatalogSamples {
    private val f = FakeData
    private const val PRODUCT = "nwb-aurora-credit"
    private val base = f.catalog.benefitRules.first { it.productId == PRODUCT }

    private fun rule(slug: String, type: BenefitType, title: String, delivery: Delivery) = base.copy(
        id = "$PRODUCT.$slug.v1", series = "$PRODUCT.$slug", benefitType = type, title = title, quota = null, delivery = delivery,
    )

    private val cashback = rule("cashback-other", BenefitType.CASHBACK, "1% cashback on other spends", Delivery.STATEMENT_CREDIT)
        .copy(earn = Earn.Cashback(100), cap = Cap(100_000), excludedCategories = listOf("fuel", "wallet_load"))
    private val milestone = rule("milestone", BenefitType.MILESTONE_REWARD, "Quarterly spend milestone", Delivery.REWARD_POINTS)
        .copy(period = PeriodType.CALENDAR_QUARTER, spendGate = SpendGate(Paise(500_000), GateMeasuredOver.CURRENT_PERIOD), rewardDescription = "500 bonus points")

    private fun repeat(rule: BenefitRule, title: String) =
        rule.copy(id = "${rule.series}-again.v1", series = "${rule.series}-again", title = title, effectiveFrom = rule.effectiveFrom.minusYears(1))

    private val noRent = rule("no-rent", BenefitType.OTHER, "No reward points on rent", Delivery.REWARD_POINTS)
        .copy(excludedCategories = listOf("rent"), rewardDescription = "No reward points will be provided for transactions falling under the Rent category.")
    private val vague = rule("upi", BenefitType.OTHER, "CashPoints on UPI", Delivery.REWARD_POINTS)
        .copy(rewardDescription = "Cardholders can earn CashPoints for UPI purchases made using the credit card.")

    private fun catalog(vararg extra: BenefitRule): CatalogSnapshot = f.catalog.copy(
        benefitRules = f.catalog.benefitRules + extra,
        spendCategories = f.catalog.spendCategories + listOf(SpendCategory("fuel", "Fuel"), SpendCategory("rent", "Rent"), SpendCategory("wallet_load", "Wallet load")),
    )

    val clean: CatalogSnapshot = catalog(cashback, milestone)
    val messy: CatalogSnapshot = catalog(
        noRent, vague, cashback, repeat(cashback, "1% CashBack on other spends"), milestone, repeat(milestone, "Spend milestone every quarter"),
    ).let { c -> c.copy(products = c.products.map { if (it.id == PRODUCT) it.copy(notEarned = NotEarned(listOf("rent"), emptyList(), emptyList())) else it }) }

    /** Only what is not a benefit: the card reads as one with no benefits listed. */
    val nothingGiven: CatalogSnapshot = clean.copy(benefitRules = listOf(noRent, vague))

    private val cards = f.instruments.filterNot { it.id == f.NEW_CARD }

    fun entitlements(catalog: CatalogSnapshot): EntitlementState =
        DefaultBenefitsEngine().evaluate(catalog, cards, emptyMap(), f.events, f.TODAY)

    fun cardDetail(catalog: CatalogSnapshot = messy): CardDetailUiState =
        CardDetailPresenter.build(f.AURORA, catalog, cards, f.events, f.balances, f.cycles, entitlements(catalog), f.NOW, f.TODAY)

    fun benefits(catalog: CatalogSnapshot = messy): BenefitsUiState =
        BenefitsPresenter.build(catalog, f.lounges, cards, entitlements(catalog), "", f.TODAY)

    fun home(catalog: CatalogSnapshot = messy): HomeUiState =
        HomePresenter.build(catalog, cards, f.events, f.cycles, entitlements(catalog), 0, f.TODAY)
}
