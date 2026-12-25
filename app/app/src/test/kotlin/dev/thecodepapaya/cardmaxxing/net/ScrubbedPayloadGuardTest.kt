package dev.thecodepapaya.cardmaxxing.net

import dev.thecodepapaya.cardmaxxing.core.model.pack.BundledPack
import dev.thecodepapaya.cardmaxxing.core.parsing.scrub.ScrubRules
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScrubbedPayloadGuardTest {
    private val rules = ScrubRules.parse(BundledPack.read("scrub_rules.json"))
    private fun sendable(sender: String, text: String) = ScrubbedPayloadGuard.problem(sender, text, rules) == null

    @Test
    fun acceptsScrubbedCanonicalText() {
        assertTrue(sendable("TSTBNK", "Rs.{AMT} spent on card XX{CARD4} at {MERCHANT} on {DATE:dd-MMM-yy}. Avl Lmt Rs.{BAL}"))
        // Three digits are allowed (for example "OTP valid for 10 min", "XX123" style short numbers already scrubbed).
        assertTrue(sendable("TSTBNK", "Call 123 for help"))
    }

    @Test
    fun refusesDigitRunsOfFourOrMoreInAnyScript() {
        assertFalse(sendable("TSTBNK", "card XX4821"))
        assertFalse(sendable("TSTBNK", "card XX४८२१"))
        assertFalse(sendable("TSTBNK", "ref ٠١٢٣"))
        assertTrue(sendable("TSTBNK", "1,234.56")) // runs of at most three digits
    }

    @Test
    fun refusesNonCanonicalEmptyLongTextAndRawSenders() {
        assertFalse(sendable("TSTBNK", ""))
        assertFalse(sendable("TSTBNK", "   "))
        assertFalse(sendable("TSTBNK", "a\nb"))
        assertFalse(sendable("TSTBNK", "x".repeat(2001)))
        assertTrue(sendable("TSTBNK", "x".repeat(2000)))
        assertFalse(sendable("AD-TSTBNK-S", "ok"))
        assertFalse(sendable("tstbnk", "ok"))
    }

    @Test(expected = UnscrubbedPayloadError::class)
    fun assertionThrows() {
        ScrubbedPayloadGuard.assertSendable("TSTBNK", "Rs.5000 debited", rules)
    }
}
