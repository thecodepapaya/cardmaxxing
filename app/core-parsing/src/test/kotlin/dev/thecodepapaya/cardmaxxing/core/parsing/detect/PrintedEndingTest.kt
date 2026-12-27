package dev.thecodepapaya.cardmaxxing.core.parsing.detect

import dev.thecodepapaya.cardmaxxing.core.parsing.bundledWording
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/** How much of account 774082 a message prints (phone-data-model.md 8.7). Invented text. */
class PrintedEndingTest {
    private fun of(printed: String) = PrintedEnding.of("Rs 10.00 debited from $printed at ACME STORE.", "774082", bundledWording.lexicon)

    @Test
    fun `masks and separators are not part of the ending`() {
        for (four in listOf("A/c XXXX4082", "A/c ...4082", "A/c XX4082", "a/c ending 4082", "a/c no. XXXXXXXX4082", "A/c *4082", "A/c x4082", "A/c no 4082")) {
            assertEquals("4082", of(four), four)
        }
        assertEquals("774082", of("A/c XX774082"))
        assertEquals("74082", of("A/c *74082"))
        assertEquals("082", of("A/c XXX082"))
        assertEquals("a run of 7 or more counts as its last 4", "4082", of("A/c XX00774082"))
        assertNull(of("A/c XX5566"))
    }

    private fun assertEquals(message: String, expected: String, actual: String?) = org.junit.jupiter.api.Assertions.assertEquals(expected, actual, message)

    @Test
    fun `an amount with the same digits is not the ending`() {
        assertEquals("082", PrintedEnding.of("Rs 4082 debited from A/c XX082.", "774082", bundledWording.lexicon))
        assertEquals("the longest one printed", "774082", PrintedEnding.of("A/c XX4082 (XX774082) debited for Rs 10", "774082", bundledWording.lexicon))
    }
}
