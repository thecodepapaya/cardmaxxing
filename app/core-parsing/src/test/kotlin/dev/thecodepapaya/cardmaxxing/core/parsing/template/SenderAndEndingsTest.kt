package dev.thecodepapaya.cardmaxxing.core.parsing.template

import dev.thecodepapaya.cardmaxxing.core.model.EventType
import dev.thecodepapaya.cardmaxxing.core.model.FundingSource
import dev.thecodepapaya.cardmaxxing.core.model.Rail
import dev.thecodepapaya.cardmaxxing.core.parsing.bundledWording
import dev.thecodepapaya.cardmaxxing.core.ports.GuardVerdict
import dev.thecodepapaya.cardmaxxing.core.ports.LlmExtraction
import dev.thecodepapaya.cardmaxxing.core.ports.LlmField
import dev.thecodepapaya.cardmaxxing.core.ports.SenderHeader
import java.time.Instant
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource

/**
 * Sender normalisation steps 3 to 5 (template-format.md 5.1), the endings of 7.1 and the last paragraph of 8.4, as
 * changed on 2026-12-25 (P35). Banks, headers and digits are invented.
 */
class SenderAndEndingsTest {

    private val received: Instant = Instant.parse("2026-12-21T09:00:00Z")

    // ------------------------------------------------------------------------------------------------ 5.1

    @ParameterizedTest
    @CsvSource(
        "AD-NWBANK-S, NWBANK, S",
        "AD-NWBANK-X, NWBANK, X", // a letter outside S, T, P, G
        "ad-nwbank-x, NWBANK, X", // lower case; the category comes back upper case
        "vm-tdwtrb-q, TDWTRB, Q",
        "' lkshor-g ', LKSHOR, G",
        "NWBANK-T, NWBANK, T", // suffix only, no operator prefix
        "MRDNBK, MRDNBK,",
        "VM-MRDNBK, MRDNBK,",
        "JM-NWB-ANK, NWBANK,", // inner hyphen
        "JM-NWB-ANK-S, NWBANK, S",
        "NWB-ANK, NWBANK,",
        "AD-N-W-B-A-N-K-P, NWBANK, P",
        "AD-NWBANK-X-S, NWBANKX, S", // only one letter is the category
        "AD-ZZTEST-9, ZZTEST9,", // a digit is not a category
        "NWBANK-, NWBANK,", // step 4 removes every remaining hyphen
        "AD-, AD,",
        "JD-AAAAAAAAAA-BBBBBBBBBB-T, AAAAAAAAAABBBBBBBBBB, T",
    )
    fun `any suffix letter is the category and inner hyphens go`(raw: String, key: String, category: Char?) {
        assertEquals(SenderHeader(key, category), Normalization.senderHeader(raw))
        assertEquals(key, Normalization.senderId(raw))
    }

    @Test
    fun `a tab around the header is trimmed and every letter can be a category`() {
        assertEquals(SenderHeader("LKSHOR", 'G'), Normalization.senderHeader("\t lkshor-g\t"))
        for (c in 'A'..'Z') {
            assertEquals(SenderHeader("NWBANK", c), Normalization.senderHeader("AD-NWBANK-$c"))
            assertEquals(SenderHeader("NWBANK", c), Normalization.senderHeader("ad-nwbank-${c.lowercaseChar()}"))
        }
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "", " ", "-", "--", "-S", "A", "A-S", "AB-S", "AD-S", "AD--S", "+919000000001", "+91-9000000001", "NW BANK",
            "NW_BANK-S", "AD-NWB\u00C4NK-S",
            "JD-AAAAAAAAAA-BBBBBBBBBBB-T", // 21 characters after the hyphen goes
        ],
    )
    fun `headers that do not normalise`(raw: String) {
        assertNull(Normalization.senderHeader(raw))
        assertNull(Normalization.senderId(raw))
    }

    // ------------------------------------------------------------------------------------------------ 7.1

    @ParameterizedTest
    @CsvSource(
        "4321, 4321", "0007, 0007", "54321, 4321", "654321, 4321", "7654321, 4321", "12345678, 5678",
        "432,", "123456789,", "43a1,", "'',",
    )
    fun `a card ending is the last 4 of a run of 4 to 8 digits`(raw: String, expected: String?) {
        assertEquals(expected, FieldConversion.last4(raw))
        val c = FieldConversion.convert(FieldType.LAST4, raw, null, received)
        if (expected == null) assertTrue(c is Conversion.Failed) else assertEquals(Conversion.Value(FieldValue.Text(expected)), c)
    }

    @ParameterizedTest
    @CsvSource(
        "778, 778", "5566, 5566", "55667, 55667", "556677, 556677", "5566778, 6778", "00015566, 5566",
        "123456789012345678, 5678", "77,", "1234567890123456789,", "55a6,", "'',",
    )
    fun `an account ending is the run for 3 to 6 digits and the last 4 up to 18`(raw: String, expected: String?) {
        assertEquals(expected, FieldConversion.accountSuffix(raw))
        val c = FieldConversion.convert(FieldType.ACCOUNT_SUFFIX, raw, null, received)
        if (expected == null) assertTrue(c is Conversion.Failed) else assertEquals(Conversion.Value(FieldValue.Text(expected)), c)
    }

    @Test
    fun `every run length converts to its own last digits`() {
        val digits = "123456789012345678901"
        for (n in 1..digits.length) {
            val raw = digits.take(n)
            assertEquals(if (n in 4..8) raw.takeLast(4) else null, FieldConversion.last4(raw), raw)
            assertEquals(
                when (n) {
                    in 3..6 -> raw
                    in 7..18 -> raw.takeLast(4)
                    else -> null
                },
                FieldConversion.accountSuffix(raw),
                raw,
            )
        }
    }

    @Test
    fun `digit isolation covers the whole printed run`() {
        val text = "Card ending 54321 and A/c XXXXXXXX00015566 and no. 123456789."
        fun span(field: String, raw: String): Conversion {
            val from = text.indexOf(raw)
            return FieldConversion.convertSpan(field, text, from, from + raw.length, null, received)
        }

        assertEquals(Conversion.Value(FieldValue.Text("4321")), span("card_last4", "54321"))
        assertEquals(Conversion.Value(FieldValue.Text("5566")), span("account_suffix", "00015566"))
        // The last four digits of a run, taken on their own, are cut from a longer number.
        assertEquals(Conversion.Failed("not digit-isolated"), span("card_last4", "4321"))
        assertEquals(Conversion.Failed("not digit-isolated"), span("account_suffix", "5566"))
        assertEquals(Conversion.Failed("not digit-isolated"), span("account_suffix", "0001"))
        // Eight digits out of nine: a digit follows.
        assertEquals(Conversion.Failed("not digit-isolated"), span("card_last4", "12345678"))
        assertFalse(FieldConversion.isDigitIsolated(text, text.indexOf("4321"), text.indexOf("4321") + 4))
    }

    // ------------------------------------------------------------------------------------------------ 8.4

    private val guard = LiteralExtractionGuard(bundledWording.lexicon)
    private val sms = "Rs.1,500.75 spent on Northwind Bank Card ending 54321 at ACME STORE. A/c XXXXXXXX00015566"

    private fun spend(vararg f: LlmField, funding: FundingSource = FundingSource.CREDIT_CARD) =
        LlmExtraction(EventType.SPEND, Rail.CARD, funding, f.toList())

    @Test
    fun `the guard accepts the whole run with its last four as the value`() {
        val v = guard.check(sms, received, spend(LlmField("amount", "1,500.75", "150075"), LlmField("card_last4", "54321", "4321")))
        v as GuardVerdict.Accepted
        assertEquals("4321", v.extraction.fields.cardLast4)

        val a = guard.check(
            sms, received,
            spend(LlmField("amount", "1,500.75", "150075"), LlmField("account_suffix", "00015566", "5566"), funding = FundingSource.BANK_ACCOUNT),
        )
        a as GuardVerdict.Accepted
        assertEquals("5566", a.extraction.fields.accountSuffix)
        assertTrue(a.droppedFields.isEmpty())
    }

    @Test
    fun `the guard refuses a raw that is part of a longer run`() {
        // "4321" occurs in the text only inside "54321".
        val v = guard.check(sms, received, spend(LlmField("amount", "1,500.75", "150075"), LlmField("card_last4", "4321", "4321")))
        assertEquals(GuardVerdict.Rejected("card_last4"), v)

        // "5566" likewise: the account ending is dropped, and a spend with no instrument left is refused.
        val a = guard.check(
            sms, received,
            spend(LlmField("amount", "1,500.75", "150075"), LlmField("account_suffix", "5566", "5566"), funding = FundingSource.BANK_ACCOUNT),
        )
        assertTrue(a is GuardVerdict.Rejected, a.toString())
        assertNull(FieldConversion.checkLiteral("account_suffix", "5566", "5566", sms, received))
        assertEquals(FieldValue.Text("5566"), FieldConversion.checkLiteral("account_suffix", "00015566", "5566", sms, received))
    }

    @Test
    fun `the guard refuses a value that is not the conversion of the run`() {
        for (claimed in listOf("54321", "5432", "321", "4322")) {
            val v = guard.check(sms, received, spend(LlmField("amount", "1,500.75", "150075"), LlmField("card_last4", "54321", claimed)))
            assertEquals(GuardVerdict.Rejected("card_last4"), v, claimed)
        }
    }

    @Test
    fun `a four digit ending is checked as before`() {
        val text = "Rs.250 spent on Northwind Bank Card XX4321 at ACME STORE"
        val v = guard.check(text, received, spend(LlmField("amount", "250", "25000"), LlmField("card_last4", "4321", "4321")))
        v as GuardVerdict.Accepted
        assertEquals("4321", v.extraction.fields.cardLast4)
    }
}
