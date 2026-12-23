package dev.thecodepapaya.cardmaxxing.ui.design

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MonogramTest {
    @Test fun bankSendersThatDifferInOneLetterGetDifferentHues() {
        val slots = listOf("NWBANK", "MRBANK", "LSBANK").map { monogramIndex(it, 6) }
        assertEquals(3, slots.toSet().size)
    }

    @Test fun slotIsStableCaseInsensitiveAndInRange() {
        assertEquals(monogramIndex("Northwind Cafe", 6), monogramIndex("NORTHWIND CAFE", 6))
        assertNotEquals(monogramIndex("Swiggy", 6), monogramIndex("Uber", 6))
        listOf("", "A", "Zest Grocers", "Blue Kettle Cafe").forEach { assertTrue(monogramIndex(it, 6) in 0 until 6) }
    }
}
