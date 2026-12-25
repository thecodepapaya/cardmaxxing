package dev.thecodepapaya.cardmaxxing.ui.cards

import dev.thecodepapaya.cardmaxxing.core.model.BenefitType
import dev.thecodepapaya.cardmaxxing.core.model.Paise
import dev.thecodepapaya.cardmaxxing.core.model.catalog.BenefitRule
import dev.thecodepapaya.cardmaxxing.core.model.catalog.Cap
import dev.thecodepapaya.cardmaxxing.core.model.catalog.Earn
import dev.thecodepapaya.cardmaxxing.core.model.catalog.GateMeasuredOver
import dev.thecodepapaya.cardmaxxing.core.model.catalog.PeriodType
import dev.thecodepapaya.cardmaxxing.core.model.catalog.SpendGate
import dev.thecodepapaya.cardmaxxing.ui.preview.FakeData
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import dev.thecodepapaya.cardmaxxing.ui.preview.PremiumSamples
import org.junit.Test

/** What a card is said to give when it is added: only what its rules state, in plain words. */
class CardPerksTest {
    private val base = FakeData.catalog.benefitRules.first()

    private fun of(vararg rules: BenefitRule): List<Pair<String, String?>> =
        CardPerks(FakeData.catalog.copy(benefitRules = rules.toList()), FakeData.TODAY).of(base.productId).map { it.text.replace('\u00A0', ' ') to it.detail }

    @Test fun loungeVisitsSayHowManyAndHowOften() {
        val harbor = CardPerks(FakeData.catalog, FakeData.TODAY).of("lsb-harbor-credit").map { it.text.replace('\u00A0', ' ') to it.detail }
        assertEquals(
            listOf(
                "2 domestic airport lounge visits a quarter" to "When you spent ₹50,000 the quarter before",
                "1 railway lounge visit a quarter" to "When you spend ₹75,000 in a quarter",
            ),
            harbor,
        )
        assertEquals(listOf("2 domestic airport lounge visits a month" to null), of(base))
        assertEquals(
            listOf("1 international lounge visit a card year" to null),
            of(base.copy(benefitType = BenefitType.INTERNATIONAL_AIRPORT_LOUNGE, quota = 1, period = PeriodType.CARD_ANNIVERSARY_YEAR)),
        )
    }

    @Test fun theRestIsNamedByWhatItGives() {
        val cashback = base.copy(series = "cashback", benefitType = BenefitType.CASHBACK, quota = null, title = "5% cashback on dining",
            earn = Earn.Cashback(500), cap = Cap(50_000), period = PeriodType.CALENDAR_MONTH)
        val milestone = base.copy(series = "milestone", benefitType = BenefitType.MILESTONE_REWARD, quota = null, title = "Quarterly spend milestone", rewardDescription = "Rs 1,000 gift voucher.",
            spendGate = SpendGate(Paise(10_000_000), GateMeasuredOver.CURRENT_PERIOD), period = PeriodType.CALENDAR_QUARTER)
        val welcome = base.copy(series = "welcome", benefitType = BenefitType.WELCOME_BENEFIT, quota = null, title = "Welcome points", rewardDescription = "1,000 points and Rs 500 off")
        assertEquals(
            listOf(
                "5% cashback on dining" to "Up to ₹500 a month",
                "₹1,000 gift voucher" to "When you spend ₹1,00,000 in a quarter",
                "Welcome points" to "1,000 points and ₹500 off",
            ),
            of(welcome, milestone, cashback),
        )
    }

    @Test fun onlyRulesInForceToday() {
        assertTrue(of(base.copy(effectiveTo = FakeData.TODAY.minusDays(1))).isEmpty())
        assertTrue(of(base.copy(effectiveFrom = FakeData.TODAY.plusDays(1))).isEmpty())
        assertTrue(CardPerks(FakeData.catalog, FakeData.TODAY).of("nwb-pulse-upi-credit").isEmpty())
    }

    @Test fun aPremiumCardSaysEachBenefitInFull() {
        val perks = CardPerks(PremiumSamples.catalog, FakeData.TODAY).of("nwb-summit-credit").associate { it.text.replace('\u00A0', ' ') to it.detail }
        assertEquals(
            mapOf(
                "Unlimited domestic airport lounge visits" to null,
                "8 international lounge visits a year" to "At most 2 a quarter",
                "4 lounge visits for a guest a year" to null,
                "3 golf rounds a quarter" to "When you spent ₹50,000 the quarter before",
                "1 golf lesson a month" to null,
                "4 uses of airport assistance a year" to null,
                "2 airport pick-ups or drops a quarter" to "When you spend ₹1,00,000 in a quarter",
                "1 spa visit a quarter" to "When you spent ₹1,50,000 in the 3 months before",
                "Movie tickets" to "Buy one ticket and get one free, up to ₹500",
                "Concierge" to "Someone to book tables, tickets and trips for you, day and night",
                "Hotel club membership" to "One year of the Harbourline hotel club, renewed each year",
                "Air accident cover" to "Cover of ₹50,00,000 when you buy the ticket with this card",
                "Lost card cover" to "Cover for purchases you didn't make, from the time you report the card lost",
            ),
            perks,
        )
    }
}
