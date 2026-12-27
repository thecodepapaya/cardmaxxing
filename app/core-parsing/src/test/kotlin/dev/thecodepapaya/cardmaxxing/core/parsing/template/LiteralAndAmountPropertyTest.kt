package dev.thecodepapaya.cardmaxxing.core.parsing.template

import dev.thecodepapaya.cardmaxxing.core.model.EventType
import dev.thecodepapaya.cardmaxxing.core.model.FundingSource
import dev.thecodepapaya.cardmaxxing.core.model.Paise
import dev.thecodepapaya.cardmaxxing.core.model.Rail
import dev.thecodepapaya.cardmaxxing.core.parsing.bundledWording
import dev.thecodepapaya.cardmaxxing.core.ports.GuardVerdict
import dev.thecodepapaya.cardmaxxing.core.ports.LlmExtraction
import dev.thecodepapaya.cardmaxxing.core.ports.LlmField
import java.time.Instant
import kotlin.random.Random
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource

/** Amount parsing (template-format.md 7.1) and the literal-presence rule (8.4) as properties. Synthetic text only. */
class LiteralAndAmountPropertyTest {

    private val at = Instant.parse("2026-12-15T06:30:00Z")

    private fun indian(n: Long): String {
        val s = n.toString()
        return if (s.length <= 3) s else s.dropLast(3).reversed().chunked(2).joinToString(",").reversed() + "," + s.takeLast(3)
    }

    private fun western(n: Long): String = n.toString().reversed().chunked(3).joinToString(",").reversed()

    // ------------------------------------------------------------------------------------------- amount parsing

    @Test
    fun `every grouping of every amount up to 13 rupee digits reads back to the same paise`() {
        val r = Random(7_1)
        val rupeeSamples = listOf(0L, 1L, 999L, 1_000L, 99_999L, 1_00_000L, 9_999_999_999_999L) + List(5000) {
            // Spread over every number of digits, not just the large ones.
            val digits = r.nextInt(1, 14)
            r.nextLong(0, pow10(digits))
        }
        for (rupees in rupeeSamples) {
            for (text in setOf(rupees.toString(), indian(rupees), western(rupees))) {
                assertEquals(rupees * 100, FieldConversion.amount(text), text)
                val paise = r.nextInt(100)
                assertEquals(rupees * 100 + paise, FieldConversion.amount("$text.${paise.toString().padStart(2, '0')}"), text)
                assertEquals(rupees * 100 + (paise / 10) * 10, FieldConversion.amount("$text.${paise / 10}"), text)
            }
        }
    }

    @Test
    fun `fourteen rupee digits are refused however they are grouped`() {
        val r = Random(7_2)
        repeat(500) {
            val rupees = r.nextLong(pow10(13), Long.MAX_VALUE / 100)
            for (text in listOf(rupees.toString(), indian(rupees), western(rupees))) {
                if (text.replace(",", "").length > 13) assertNull(FieldConversion.amount(text), text)
            }
        }
    }

    @ParameterizedTest
    @CsvSource(
        "'0', 0", "'00', 0", "'007', 700", "'0.5', 50", "'0.05', 5", "'0.50', 50", "'1,00', 10000",
        "'12,34,56,789.01', 12345678901", "'1,234,567', 123456700",
    )
    fun `amount edge cases`(raw: String, paise: Long) {
        assertEquals(paise, FieldConversion.amount(raw))
    }

    @ParameterizedTest
    @CsvSource("'1,0'", "'1,0000'", "'1.005'", "'1..5'", "'1,.5'", "'-5'", "'+5'", "'5 '", "' 5'", "'５'", "'1e3'", "''")
    fun `malformed amounts are refused`(raw: String) {
        assertNull(FieldConversion.amount(raw))
    }

    // --------------------------------------------------------------------------------------- literal presence

    @Test
    fun `a claimed amount counts only if it is printed whole in the text`() {
        val r = Random(8_4)
        repeat(3000) {
            val rupees = r.nextLong(1, 1_00_00_000)
            val withPaise = r.nextBoolean()
            val p = r.nextInt(100)
            val printed = (if (r.nextBoolean()) indian(rupees) else western(rupees)) +
                if (withPaise) "." + p.toString().padStart(2, '0') else ""
            val value = rupees * 100 + if (withPaise) p else 0
            val text = "Spent Rs.$printed on Sample Card XX4321 at ACME STORE. Not you? SMS BLOCK"

            assertEquals(FieldValue.Amount(value), FieldConversion.checkLiteral("amount", printed, "$value", text, at), text)
            // Wrong value for the right text.
            assertNull(FieldConversion.checkLiteral("amount", printed, "${value + 1}", text, at), text)
            // Every strictly shorter piece of the printed number that is itself an amount is cut out of it.
            for (start in printed.indices) {
                for (end in start + 1..printed.length) {
                    if (start == 0 && end == printed.length) continue
                    val piece = printed.substring(start, end)
                    val v = FieldConversion.amount(piece) ?: continue
                    assertNull(FieldConversion.checkLiteral("amount", piece, "$v", text, at), "'$piece' out of '$printed'")
                }
            }
            // Same digits printed differently are not literal.
            val other = if (printed.contains(',')) printed.replace(",", "") else indian(rupees * 10 + 1)
            if (!text.contains(other)) {
                val v = FieldConversion.amount(other)
                if (v != null) assertNull(FieldConversion.checkLiteral("amount", other, "$v", text, at), other)
            }
        }
    }

    @Test
    fun `one isolated occurrence is enough when another is glued to a longer number`() {
        val text = "Ref 45000 for Rs.500 spent"
        assertEquals(FieldValue.Amount(50000), FieldConversion.checkLiteral("amount", "500", "50000", text, at))
        val glued = "Ref 45000 for Rs.5000 spent"
        assertNull(FieldConversion.checkLiteral("amount", "500", "50000", glued, at))
    }

    @Test
    fun `card digits glued to longer numbers do not count`() {
        for (text in listOf("Card 43210 used", "Card 1-4321-0 used".replace("-", ""), "Card 4321.5 used", "Card 9,4321 used")) {
            assertNull(FieldConversion.checkLiteral("card_last4", "4321", "4321", text, at), text)
        }
        for (text in listOf("Card XX4321 used", "Card *4321.", "Card ending 4321, thanks", "4321")) {
            assertEquals(FieldValue.Text("4321"), FieldConversion.checkLiteral("card_last4", "4321", "4321", text, at), text)
        }
    }

    @Test
    fun `dates and times claimed by the model must be the reading of the printed text`() {
        val text = "Rs.250 spent on 05/12/26 at 09:05 PM via card XX4321"
        assertNotNull(FieldConversion.checkLiteral("txn_date", "05/12/26", "2026-12-05", text, at))
        // The US reading of the same text is not one of the formats, so it is refused.
        assertNull(FieldConversion.checkLiteral("txn_date", "05/12/26", "2026-05-12", text, at))
        assertNotNull(FieldConversion.checkLiteral("txn_time", "09:05 PM", "21:05:00", text, at))
        assertNull(FieldConversion.checkLiteral("txn_time", "09:05 PM", "09:05:00", text, at))
        // Times are not digit-isolated (8.4 rule 2 covers numeric types only): "9:05 PM" is printed inside "09:05 PM".
        assertNotNull(FieldConversion.checkLiteral("txn_time", "9:05 PM", "21:05:00", text, at))
        assertNull(FieldConversion.checkLiteral("txn_time", "10:05 PM", "22:05:00", text, at))
    }

    // ------------------------------------------------------------------------------------------- the guard

    private val guard = LiteralExtractionGuard(bundledWording.lexicon)
    private val sms = "Rs.1,500.75 spent on Sample Card XX4321 at ACME STORE on 05-12-26. Avl Lmt Rs.25,000. Avl Bal Rs.9,999"

    private fun x(type: EventType, rail: Rail?, funding: FundingSource, vararg f: Pair<String, String>) =
        LlmExtraction(type, rail, funding, f.map { (name, raw) ->
            val value = FieldConversion.convert(FieldTypes.typeOf(name)!!, raw, null, at)
            val claim = (value as? Conversion.Value)?.value?.asClaimString() ?: raw
            LlmField(name, raw, claim)
        })

    private val amount = "amount" to "1,500.75"
    private val card = "card_last4" to "4321"

    @Test
    fun `fields the funding source forbids are dropped, never accepted`() {
        val credit = guard.check(
            sms, at,
            x(EventType.SPEND, Rail.CARD, FundingSource.CREDIT_CARD, amount, card, "available_balance" to "9,999", "account_suffix" to "4321"),
        ) as GuardVerdict.Accepted
        assertEquals(listOf("available_balance", "account_suffix"), credit.droppedFields)
        assertNull(credit.extraction.fields.availableBalance)

        val bank = guard.check(
            sms, at,
            x(EventType.SPEND, Rail.CARD, FundingSource.BANK_ACCOUNT, amount, card, "available_limit" to "25,000", "available_balance" to "9,999"),
        ) as GuardVerdict.Accepted
        assertEquals(listOf("available_limit"), bank.droppedFields)
        assertEquals(Paise(999_900), bank.extraction.fields.availableBalance)
    }

    @Test
    fun `a repeated field keeps the first and drops the rest, even when the repeat is wrong`() {
        val v = guard.check(sms, at, x(EventType.SPEND, Rail.CARD, FundingSource.CREDIT_CARD, amount, card, "amount" to "9,999")) as GuardVerdict.Accepted
        assertEquals(Paise(150_075), v.extraction.fields.amount)
        assertEquals(listOf("amount"), v.droppedFields)
    }

    @Test
    fun `rail rules`() {
        // ATM only for a bank-account spend.
        assertEquals(GuardVerdict.Rejected("rail"), guard.check(sms, at, x(EventType.SPEND, Rail.ATM, FundingSource.CREDIT_CARD, amount, card)))
        assertEquals(GuardVerdict.Rejected("rail"), guard.check(sms, at, x(EventType.REFUND, Rail.ATM, FundingSource.BANK_ACCOUNT, amount, card)))
        assertTrue(guard.check(sms, at, x(EventType.SPEND, Rail.ATM, FundingSource.BANK_ACCOUNT, amount, card)) is GuardVerdict.Accepted)
        // A rail on an event that has none.
        assertEquals(
            GuardVerdict.Rejected("rail"),
            guard.check(sms, at, x(EventType.BALANCE_UPDATE, Rail.CARD, FundingSource.CREDIT_CARD, card, "available_limit" to "25,000")),
        )
        assertTrue(
            guard.check(sms, at, x(EventType.BALANCE_UPDATE, null, FundingSource.CREDIT_CARD, card, "available_limit" to "25,000")) is GuardVerdict.Accepted,
        )
    }

    @Test
    fun `a card number not printed rejects the whole extraction even when the amount is right`() {
        assertEquals(
            GuardVerdict.Rejected("card_last4"),
            guard.check(sms, at, x(EventType.SPEND, Rail.CARD, FundingSource.CREDIT_CARD, amount, "card_last4" to "1234")),
        )
        // An empty raw is never literal.
        assertEquals(
            GuardVerdict.Rejected("amount"),
            guard.check(sms, at, LlmExtraction(EventType.SPEND, Rail.CARD, FundingSource.CREDIT_CARD, listOf(LlmField("amount", "", "0"), LlmField("card_last4", "4321", "4321")))),
        )
    }

    @Test
    fun `text fields are compared exactly`() {
        for (raw in listOf("acme store", "ACME  STORE", "ACME STORE.", "ACME\u00A0STORE")) {
            val v = guard.check(sms, at, LlmExtraction(EventType.SPEND, Rail.CARD, FundingSource.CREDIT_CARD, listOf(
                LlmField("amount", "1,500.75", "150075"), LlmField("card_last4", "4321", "4321"), LlmField("merchant", raw, raw),
            ))) as GuardVerdict.Accepted
            assertEquals(listOf("merchant"), v.droppedFields, raw)
        }
    }

    private fun pow10(n: Int): Long = (1..n).fold(1L) { acc, _ -> acc * 10 }
}
