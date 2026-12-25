package dev.thecodepapaya.cardmaxxing.ui.cards

import androidx.compose.runtime.Immutable
import dev.thecodepapaya.cardmaxxing.core.benefits.CardBenefits
import dev.thecodepapaya.cardmaxxing.core.model.BenefitType
import dev.thecodepapaya.cardmaxxing.core.model.Paise
import dev.thecodepapaya.cardmaxxing.core.model.catalog.BenefitRule
import dev.thecodepapaya.cardmaxxing.core.model.catalog.CatalogSnapshot
import dev.thecodepapaya.cardmaxxing.core.model.catalog.EarnUnit
import dev.thecodepapaya.cardmaxxing.core.model.catalog.GateMeasuredOver
import dev.thecodepapaya.cardmaxxing.core.model.catalog.SpendRegion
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
        .sortedBy { Format.benefitOrder(it.benefitType) }
        .map(::perk)
        .distinct()

    /** The list has [productId] by name only: no benefit of it ([CardBenefits.gives]) is listed at all, now or at another time. */
    fun byNameOnly(productId: String): Boolean = catalog.benefitRules.none { it.productId == productId && CardBenefits.gives(it) }

    private fun perk(rule: BenefitRule): CardPerk {
        val quota = rule.quota
        val type = rule.benefitType
        val kind = Format.benefitKind(type)
        val text = when {
            rule.unlimited -> "Unlimited " + if (kind == null) CardDetailPresenter.benefitTitle(rule.title, type, rule) else Format.benefitNoun(type, 0)
            quota != null && kind != null -> "$quota\u00A0${Format.benefitNoun(type, quota)}" + rule.period?.let { " a ${CardDetailPresenter.periodName(it)}" }.orEmpty()
            else -> CardDetailPresenter.benefitTitle(rule.title, type, rule)
        }
        val detail = listOfNotNull(
            gate(rule) ?: cap(rule) ?: gives(rule),
            rule.quotaLimit?.let { "At most ${it.quota} a ${CardDetailPresenter.periodName(it.period)}" },
        )
        return CardPerk(type, text, detail.joinToString(". ").ifEmpty { null })
    }

    private fun gate(rule: BenefitRule): String? = rule.spendGate?.let { g ->
        val spend = Format.money(g.thresholdPaise) + when (rule.spendRegion) {
            SpendRegion.FOREIGN -> " abroad"
            SpendRegion.INDIA -> " in India"
            null -> ""
        }
        val period = rule.period?.let(CardDetailPresenter::periodName) ?: "period"
        when (g.measuredOver) {
            GateMeasuredOver.PREVIOUS_PERIOD -> "When you spent $spend the $period before"
            GateMeasuredOver.PREVIOUS_MONTHS -> "When you spent $spend in the ${if (g.months == 1) "month" else "${g.months} months"} before"
            GateMeasuredOver.CURRENT_PERIOD -> "When you spend $spend in a $period"
        }
    }

    private fun cap(rule: BenefitRule): String? {
        val cap = rule.cap?.amount ?: return null
        val most = if (rule.earn?.unit == EarnUnit.PAISE) Format.money(Paise(cap)) else Format.points(cap)
        return "Up to $most" + rule.period?.let { " a ${CardDetailPresenter.periodName(it)}" }.orEmpty()
    }

    /** What a welcome benefit, or one that only describes itself, gives. */
    private fun gives(rule: BenefitRule): String? =
        rule.takeIf { it.benefitType == BenefitType.WELCOME_BENEFIT || it.benefitType.isDescribed }?.rewardDescription?.trim()?.trimEnd('.')?.takeIf { it.isNotEmpty() }?.let(CardDetailPresenter::rupees)
}
