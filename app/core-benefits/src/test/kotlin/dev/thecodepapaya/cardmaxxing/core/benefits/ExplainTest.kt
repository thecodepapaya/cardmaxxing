package dev.thecodepapaya.cardmaxxing.core.benefits

import dev.thecodepapaya.cardmaxxing.core.model.BenefitType
import dev.thecodepapaya.cardmaxxing.core.model.catalog.EarnUnit
import dev.thecodepapaya.cardmaxxing.core.model.catalog.PeriodType
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class ExplainTest {
    @Test
    fun `money uses Indian grouping and shows paise only when non-zero`() {
        assertEquals("₹0", Explain.money(0))
        assertEquals("₹0.05", Explain.money(5))
        assertEquals("₹324.99", Explain.money(32499))
        assertEquals("₹999", Explain.money(99900))
        assertEquals("₹1,000", Explain.money(100000))
        assertEquals("₹12,500", Explain.money(1250000))
        assertEquals("₹1,02,000", Explain.money(10200000))
        assertEquals("₹1,75,125.50", Explain.money(17512550))
        assertEquals("₹12,34,56,789.01", Explain.money(123456789_01))
    }

    @Test
    fun points() {
        assertEquals("1 point", Explain.pts(1))
        assertEquals("0 points", Explain.pts(0))
        assertEquals("1,000 points", Explain.pts(1000))
        assertEquals("1,00,000 points", Explain.pts(100000))
        assertEquals("₹10", Explain.unit(EarnUnit.PAISE, 1000))
        assertEquals("10 points", Explain.unit(EarnUnit.POINTS, 10))
    }

    @Test
    fun nouns() {
        assertEquals("railway lounge visit", Explain.noun(BenefitType.RAILWAY_LOUNGE, 1))
        assertEquals("railway lounge visits", Explain.noun(BenefitType.RAILWAY_LOUNGE, 0))
        assertEquals("international airport lounge visits", Explain.noun(BenefitType.INTERNATIONAL_AIRPORT_LOUNGE, 2))
        assertEquals("domestic airport lounge visit", Explain.noun(BenefitType.DOMESTIC_AIRPORT_LOUNGE, 1))
        assertEquals("uses", Explain.noun(BenefitType.OTHER, 3))
    }

    @Test
    fun `period words`() {
        assertEquals("this card year", Explain.thisPeriod(PeriodType.CARD_ANNIVERSARY_YEAR))
        assertEquals("last statement cycle", Explain.lastPeriod(PeriodType.STATEMENT_CYCLE))
        assertEquals("last quarter", Explain.lastPeriod(PeriodType.CALENDAR_QUARTER))
    }
}
