package dev.thecodepapaya.cardmaxxing.net

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScrubbedPayloadGuardTest {

    @Test
    fun acceptsScrubbedCanonicalText() {
        assertTrue(ScrubbedPayloadGuard.isSendable("TSTBNK", "Rs.{AMT} spent on card XX{CARD4} at {MERCHANT} on {DATE:dd-MMM-yy}. Avl Lmt Rs.{BAL}"))
        // Three digits are allowed (for example "OTP valid for 10 min", "XX123" style short numbers already scrubbed).
        assertTrue(ScrubbedPayloadGuard.isSendable("TSTBNK", "Call 123 for help"))
    }

    @Test
    fun refusesDigitRunsOfFourOrMoreInAnyScript() {
        assertFalse(ScrubbedPayloadGuard.isSendable("TSTBNK", "card XX4821"))
        assertFalse(ScrubbedPayloadGuard.isSendable("TSTBNK", "card XX४८२१"))
        assertFalse(ScrubbedPayloadGuard.isSendable("TSTBNK", "ref ٠١٢٣"))
        assertTrue(ScrubbedPayloadGuard.isSendable("TSTBNK", "1,234.56")) // runs of at most three digits
    }

    @Test
    fun refusesNonCanonicalEmptyLongTextAndRawSenders() {
        assertFalse(ScrubbedPayloadGuard.isSendable("TSTBNK", ""))
        assertFalse(ScrubbedPayloadGuard.isSendable("TSTBNK", "   "))
        assertFalse(ScrubbedPayloadGuard.isSendable("TSTBNK", "a\nb"))
        assertFalse(ScrubbedPayloadGuard.isSendable("TSTBNK", "x".repeat(2001)))
        assertTrue(ScrubbedPayloadGuard.isSendable("TSTBNK", "x".repeat(2000)))
        assertFalse(ScrubbedPayloadGuard.isSendable("AD-TSTBNK-S", "ok"))
        assertFalse(ScrubbedPayloadGuard.isSendable("tstbnk", "ok"))
    }

    @Test(expected = UnscrubbedPayloadError::class)
    fun assertionThrows() {
        ScrubbedPayloadGuard.assertSendable("TSTBNK", "Rs.5000 debited")
    }
}
