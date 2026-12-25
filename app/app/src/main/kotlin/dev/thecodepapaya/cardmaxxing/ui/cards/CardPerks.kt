package dev.thecodepapaya.cardmaxxing.ui.cards

import androidx.compose.runtime.Immutable
import dev.thecodepapaya.cardmaxxing.core.benefits.CardBenefits
import dev.thecodepapaya.cardmaxxing.core.model.BenefitType
import dev.thecodepapaya.cardmaxxing.core.model.Paise
import dev.thecodepapaya.cardmaxxing.core.model.catalog.BenefitRule
import dev.thecodepapaya.cardmaxxing.core.model.catalog.CatalogSnapshot
import dev.thecodepapaya.cardmaxxing.core.model.catalog.EarnUnit
import dev.thecodepapaya.cardmaxxing.core.model.catalog.GateMeasuredOver
import dev.thecodepapaya.cardmaxxing.ui.carddetail.CardDetailPresenter
import dev.thecodepapaya.cardmaxxing.ui.format.Format
import java.time.LocalDate

/** One thing a card gives, as its published rule states it: "2 domestic airport lounge visits a quarter". */
@Immutable
data class CardPerk(
    val type: BenefitType,
    val text: String,
    /** What it takes or the most it comes to: "When you spend ₹1,00,000 in a quarter". */
    val detail: String? = null,
)

/**
 * What each card in the catalog gives on [today], for the moment a card is added or identified, before the benefits
 * engine has looked at the user's own spending. It restates the catalog's rules and promises nothing about this user.
 * Worked out only when asked for, so holding one costs nothing.
 */
@Immutable
data class CardPerks(private val catalog: CatalogSnapshot, private val today: LocalDate) {

    /** The benefits of [productId], the ones people look for first; empty when none is known. */
    fun of(productId: String): List<CardPerk> = CardBenefits.of(catalog.benefitRules.filter { it.productId == productId }, today)
        .sortedBy { ORDER.indexOf(it.benefitType).let { at -> if (at < 0) ORDER.size else at } }
        .map(::perk)
        .distinct()

    /** The list has [productId] by name only: no benefit of it ([CardBenefits.gives]) is listed at all, now or at another time. */
    fun byNameOnly(productId: String): Boolean = catalog.benefitRules.none { it.productId == productId && CardBenefits.gives(it) }

    private fun perk(rule: BenefitRule): CardPerk {
        val quota = rule.quota
        val title = CardDetailPresenter.benefitTitle(rule.title, rule.benefitType, rule)
        val text = if (Format.isLounge(rule.benefitType) && quota != null) {
            val noun = title.replaceFirstChar(Char::lowercase).let { if (quota == 1) it.removeSuffix("s") else it }
            "$quota\u00A0$noun a ${periodName(rule)}"
        } else {
            title
        }
        return CardPerk(rule.benefitType, text, gate(rule) ?: cap(rule) ?: welcome(rule))
    }

    /** Every rule [CardBenefits.of] gives has a period. */
    private fun periodName(rule: BenefitRule): String = CardDetailPresenter.periodName(checkNotNull(rule.period))

    private fun gate(rule: BenefitRule): String? = rule.spendGate?.let { g ->
        val period = periodName(rule)
        val amount = Format.money(g.thresholdPaise)
        if (g.measuredOver == GateMeasuredOver.PREVIOUS_PERIOD) "When you spent $amount the $period before" else "When you spend $amount in a $period"
    }

    private fun cap(rule: BenefitRule): String? {
        val cap = rule.cap?.amount ?: return null
        val most = if (rule.earn?.unit == EarnUnit.PAISE) Format.money(Paise(cap)) else Format.points(cap)
        return "Up to $most a ${periodName(rule)}"
    }

    private fun welcome(rule: BenefitRule): String? =
        rule.takeIf { it.benefitType == BenefitType.WELCOME_BENEFIT }?.rewardDescription?.trim()?.trimEnd('.')?.takeIf { it.isNotEmpty() }?.let(CardDetailPresenter::rupees)

    private companion object {
        val ORDER = listOf(
            BenefitType.DOMESTIC_AIRPORT_LOUNGE, BenefitType.INTERNATIONAL_AIRPORT_LOUNGE, BenefitType.AIRPORT_LOUNGE, BenefitType.RAILWAY_LOUNGE,
            BenefitType.CASHBACK, BenefitType.REWARD_RATE, BenefitType.MILESTONE_REWARD, BenefitType.FEE_WAIVER,
            BenefitType.WELCOME_BENEFIT, BenefitType.FUEL_SURCHARGE_WAIVER, BenefitType.OTHER,
        )
    }
}
