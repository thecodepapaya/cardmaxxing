package dev.thecodepapaya.cardmaxxing.core.parsing.detect

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/** How much of account 991301 a message prints (phone-data-model.md 8.7). Invented text. */
class PrintedEndingTest {
    private fun of(printed: String) = PrintedEnding.of("Rs 10.00 debited from $printed at ACME STORE.", "991301")

    @Test
    fun `masks and separators are not part of the ending`() {
        for (four in listOf("A/c XXXX1301", "A/c ...1301", "A/c XX1301", "a/c ending 1301", "a/c no. XXXXXXXX1301", "A/c *1301", "A/c x1301", "A/c no 1301")) {
            assertEquals("1301", of(four), four)
        }
        assertEquals("991301", of("A/c XX991301"))
        assertEquals("91301", of("A/c *91301"))
        assertEquals("301", of("A/c XXX301"))
        assertEquals("a run of 7 or more counts as its last 4", "1301", of("A/c XX00991301"))
        assertNull(of("A/c XX5566"))
    }

    private fun assertEquals(message: String, expected: String, actual: String?) = org.junit.jupiter.api.Assertions.assertEquals(expected, actual, message)

    @Test
    fun `an amount with the same digits is not the ending`() {
        assertEquals("301", PrintedEnding.of("Rs 1301 debited from A/c XX301.", "991301"))
        assertEquals("the longest one printed", "991301", PrintedEnding.of("A/c XX1301 (XX991301) debited for Rs 10", "991301"))
    }
}
