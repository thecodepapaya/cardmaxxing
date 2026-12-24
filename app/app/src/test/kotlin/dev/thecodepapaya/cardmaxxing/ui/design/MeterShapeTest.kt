package dev.thecodepapaya.cardmaxxing.ui.design

import org.junit.Assert.assertEquals
import org.junit.Test

/** The level meter draws a count as itself (ui-design.md "Level meter"): one bar per step, or nothing. */
class MeterShapeTest {
    @Test fun aCountOfNDrawsExactlyNBars() {
        for (of in 1..MAX_BARS) for (level in 0..of) assertEquals(MeterShape(of, level), meterShape(level, of))
    }

    @Test fun levelsOutsideTheCountAreClamped() {
        assertEquals(MeterShape(2, 2), meterShape(5, 2))
        assertEquals(MeterShape(2, 0), meterShape(-1, 2))
    }

    @Test fun unknownQuotaDrawsNothing() {
        assertEquals(MeterShape(0, 0), meterShape(0, 0))
        assertEquals(MeterShape(0, 0), meterShape(3, -1))
    }

    @Test fun aCountTooLongForBarsIsLeftToItsNumber() {
        assertEquals(MeterShape(0, 0), meterShape(6, MAX_BARS + 1))
        assertEquals(MeterShape(0, 0), meterShape(40, 40))
    }
}
