package dev.thecodepapaya.cardmaxxing.core.parsing.detect

import dev.thecodepapaya.cardmaxxing.core.ports.SenderHeader
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/** The regulator's prefix tables (phone-data-model.md 8.5, "Sender id"). */
class SenderPrefixesTest {
    @Test
    fun `the tables are the regulator's - 11 access providers and 22 service areas`() {
        assertEquals("ABCDEJMQRTV".toSet(), SenderPrefixes.OPERATORS.keys)
        assertEquals("ABDEGHIJKLMNOPRSTVWXYZ".toSet(), SenderPrefixes.AREAS.keys)
    }

    @Test
    fun `a prefix of the tables names the provider and the area`() {
        val p = checkNotNull(SenderKeys.prefix("AD-NWBANK-S"))
        assertEquals(SenderPrefix('A', 'D'), p)
        assertEquals("Bharti Airtel", p.operator)
        assertEquals("Delhi", p.area)
        assertEquals(SenderPrefix('V', 'M'), SenderKeys.prefix(" vm-nwbank"))
        assertEquals(SenderPrefix('J', 'X'), SenderKeys.prefix("JX-NW-BANK-T"))
        assertEquals("Karnataka", SenderKeys.prefix("BX-NWBANK")?.area)
    }

    @Test
    fun `no prefix, or letters the tables do not have, is no prefix`() {
        for (h in listOf("NWBANK", "NWBANK-S", "59-NWBANK", "A1-NWBANK", "AU-NWBANK", "ZD-NWBANK", "AD-", "AD", "", "+919000000001", "ADNWBANK")) {
            assertNull(SenderKeys.prefix(h), "'$h'")
        }
    }

    @Test
    fun `the key and the suffix letter do not depend on the tables`() {
        for (h in listOf("AD-NWBANK-S", "ZQ-NWBANK-S", "59-NWBANK-S", "NWBANK-S")) {
            assertEquals(SenderHeader("NWBANK", 'S'), SenderKeys.parse(h), h)
        }
        // The message type the operator appends since May 2025: P, S, T or G. It is kept, never part of the key.
        for (type in "PSTG") assertEquals(SenderHeader("NWBANK", type), SenderKeys.parse("AD-NWBANK-$type"))
        assertEquals(SenderHeader("NWBANK", null), SenderKeys.parse("AD-NWBANK"))
    }
}
