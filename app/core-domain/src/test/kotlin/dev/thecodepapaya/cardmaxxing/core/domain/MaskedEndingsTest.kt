package dev.thecodepapaya.cardmaxxing.core.domain

import dev.thecodepapaya.cardmaxxing.core.domain.MaskedEndings.Match
import dev.thecodepapaya.cardmaxxing.core.model.Instrument
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentId
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentKind
import java.time.Instant
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** phone-data-model.md 8.7, "One account, several endings". Invented digits. */
class MaskedEndingsTest {
    private fun account(ending: String) = Instrument(
        InstrumentId("acct:$ending"), InstrumentKind.BANK_ACCOUNT, "northwind", ending, null, null, Instant.EPOCH, null, null, null, false,
    )

    private fun match(digits: String, vararg known: String): String = when (val m = MaskedEndings.match(known.map(::account), digits)) {
        is Match.Same -> "same ${m.instrument.last4}"
        is Match.Longer -> "longer ${m.instrument.last4}"
        Match.None -> "none"
    }

    @Test
    fun `endings agree when one is the end of the other, from three digits on`() {
        assertTrue(MaskedEndings.agree("1301", "991301"))
        assertTrue(MaskedEndings.agree("991301", "301"))
        assertTrue(MaskedEndings.agree("1301", "1301"))
        assertFalse(MaskedEndings.agree("1301", "1302"))
        assertFalse(MaskedEndings.agree("1301", "130199"))
        assertFalse(MaskedEndings.agree("01", "991301"))
    }

    @Test
    fun `a shorter or longer ending is the same account`() {
        assertEquals("none", match("1301"))
        assertEquals("same 1301", match("1301", "1301"))
        assertEquals("same 991301", match("1301", "991301", "5566"))
        assertEquals("longer 1301", match("991301", "1301", "5566"))
        assertEquals("longer 91301", match("991301", "91301"))
        assertEquals("none", match("01", "991301"))
    }

    @Test
    fun `an ending that several accounts end in is none of them`() {
        assertEquals("none", match("1301", "991301", "881301"))
        assertEquals("same 1301", match("1301", "1301", "991301", "881301"))
        assertEquals("the one that already stands for either", "same 1301", match("301", "1301", "991301", "881301"))
        assertEquals("none", match("301", "1301", "2301"))
        // 1301 stands for either of two, so a third long ending is not it.
        assertEquals("none", match("771301", "1301", "991301", "881301"))
        // Every longer ending known ends in 1301, so what was known as 301 is that.
        assertEquals("longer 301", match("1301", "301", "991301", "881301"))
        assertEquals("none", match("1301", "301", "991301", "772301", "881301"))
    }

    private fun assertEquals(message: String, expected: String, actual: String) = org.junit.jupiter.api.Assertions.assertEquals(expected, actual, message)

    @Test
    fun `pairs that are one account`() {
        fun pair(vararg known: String) = MaskedEndings.samePair(known.map(::account))?.let { it.first.last4 to it.second.last4 }
        assertEquals("1301" to "991301", pair("991301", "5566", "1301"))
        assertNull(pair("1301", "991301", "881301"))
        assertEquals("301" to "1301", pair("301", "1301", "991301", "881301"))
        assertNull(pair("1301", "2301", "301"))
    }

    @Test
    fun `accounts that could share a shorter ending`() {
        assertTrue(MaskedEndings.shareAnEnding("991301", "881301"))
        assertTrue(MaskedEndings.shareAnEnding("991301", "2301"))
        assertFalse(MaskedEndings.shareAnEnding("1301", "991301"))
        assertFalse(MaskedEndings.shareAnEnding("991301", "991302"))
    }
}
