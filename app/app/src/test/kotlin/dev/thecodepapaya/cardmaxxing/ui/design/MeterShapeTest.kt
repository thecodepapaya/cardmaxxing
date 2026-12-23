package dev.thecodepapaya.cardmaxxing.ui.design

import org.junit.Assert.assertEquals
import org.junit.Test

/** The level meter's quota-to-bars mapping (ui-design.md "Level meter"): never fewer than four bars. */
class MeterShapeTest {
    @Test fun smallQuotasMapOntoFourBars() {
        assertEquals(MeterShape(4, 4), meterShape(1, 1))
        assertEquals(MeterShape(4, 0), meterShape(0, 1))
        assertEquals(MeterShape(4, 2), meterShape(1, 2))
        assertEquals(MeterShape(4, 4), meterShape(2, 2))
        assertEquals(MeterShape(4, 1), meterShape(1, 3))
        assertEquals(MeterShape(4, 3), meterShape(2, 3))
    }

    @Test fun unknownOrZeroQuotaIsFourDimBars() {
        assertEquals(MeterShape(4, 0), meterShape(0, 0))
        assertEquals(MeterShape(4, 0), meterShape(3, -1))
    }

    @Test fun quotasInRangeAreExactSteps() {
        assertEquals(MeterShape(4, 3), meterShape(3, 4))
        assertEquals(MeterShape(5, 4), meterShape(4, 5))
        assertEquals(MeterShape(8, 8), meterShape(8, 8))
    }

    @Test fun largeQuotasMapInProportionButNeverFullOrEmptyByRounding() {
        assertEquals(MeterShape(8, 4), meterShape(6, 12))
        assertEquals(MeterShape(8, 1), meterShape(1, 40))
        assertEquals(MeterShape(8, 7), meterShape(39, 40))
        assertEquals(MeterShape(8, 8), meterShape(40, 40))
        assertEquals(MeterShape(8, 0), meterShape(0, 40))
    }

    @Test fun smallerMinimumKeepsExactSteps() {
        assertEquals(MeterShape(3, 1), meterShape(1, 3, minBars = 3))
    }
}
