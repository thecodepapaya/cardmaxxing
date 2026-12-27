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
        assertTrue(MaskedEndings.agree("4082", "774082"))
        assertTrue(MaskedEndings.agree("774082", "082"))
        assertTrue(MaskedEndings.agree("4082", "4082"))
        assertFalse(MaskedEndings.agree("4082", "4083"))
        assertFalse(MaskedEndings.agree("4082", "408299"))
        assertFalse(MaskedEndings.agree("82", "774082"))
    }

    @Test
    fun `a shorter or longer ending is the same account`() {
        assertEquals("none", match("4082"))
        assertEquals("same 4082", match("4082", "4082"))
        assertEquals("same 774082", match("4082", "774082", "5566"))
        assertEquals("longer 4082", match("774082", "4082", "5566"))
        assertEquals("longer 74082", match("774082", "74082"))
        assertEquals("none", match("82", "774082"))
    }

    @Test
    fun `an ending that several accounts end in is none of them`() {
        assertEquals("none", match("4082", "774082", "664082"))
        assertEquals("same 4082", match("4082", "4082", "774082", "664082"))
        assertEquals("the one that already stands for either", "same 4082", match("082", "4082", "774082", "664082"))
        assertEquals("none", match("082", "4082", "5082"))
        // 4082 stands for either of two, so a third long ending is not it.
        assertEquals("none", match("554082", "4082", "774082", "664082"))
        // Every longer ending known ends in 4082, so what was known as 082 is that.
        assertEquals("longer 082", match("4082", "082", "774082", "664082"))
        assertEquals("none", match("4082", "082", "774082", "555082", "664082"))
    }

    private fun assertEquals(message: String, expected: String, actual: String) = org.junit.jupiter.api.Assertions.assertEquals(expected, actual, message)

    @Test
    fun `pairs that are one account`() {
        fun pair(vararg known: String) = MaskedEndings.samePair(known.map(::account))?.let { it.first.last4 to it.second.last4 }
        assertEquals("4082" to "774082", pair("774082", "5566", "4082"))
        assertNull(pair("4082", "774082", "664082"))
        assertEquals("082" to "4082", pair("082", "4082", "774082", "664082"))
        assertNull(pair("4082", "5082", "082"))
    }

    @Test
    fun `accounts that could share a shorter ending`() {
        assertTrue(MaskedEndings.shareAnEnding("774082", "664082"))
        assertTrue(MaskedEndings.shareAnEnding("774082", "5082"))
        assertFalse(MaskedEndings.shareAnEnding("4082", "774082"))
        assertFalse(MaskedEndings.shareAnEnding("774082", "774083"))
    }
}
