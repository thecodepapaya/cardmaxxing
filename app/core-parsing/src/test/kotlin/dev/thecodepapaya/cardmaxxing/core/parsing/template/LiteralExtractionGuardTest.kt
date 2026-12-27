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
import java.time.LocalDate
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Synthetic SMS only. */
class LiteralExtractionGuardTest {
    private val guard = LiteralExtractionGuard(bundledWording.lexicon)
    private val at = Instant.parse("2026-12-15T06:30:00Z")
    private val text = "Spent Rs.1,500.75 on Sample Bank Card XX4321 at ACME STORE on 05-12-26. Avl Lmt Rs.25,000"

    private fun spend(vararg f: LlmField, rail: Rail? = Rail.CARD, funding: FundingSource = FundingSource.CREDIT_CARD) =
        LlmExtraction(EventType.SPEND, rail, funding, f.toList())

    @Test
    fun `values that appear literally are accepted and converted`() {
        val v = guard.check(
            text, at,
            spend(
                LlmField("amount", "1,500.75", "150075"),
                LlmField("card_last4", "4321", "4321"),
                LlmField("merchant", "ACME STORE", "ACME STORE"),
                LlmField("txn_date", "05-12-26", "2026-12-05"),
                LlmField("available_limit", "25,000", "2500000"),
            ),
        )
        v as GuardVerdict.Accepted
        assertEquals(Paise(150075), v.extraction.fields.amount)
        assertEquals("4321", v.extraction.fields.cardLast4)
        assertEquals(LocalDate.of(2026, 12, 5), v.extraction.fields.txnDate)
        assertEquals(Paise(2500000), v.extraction.fields.availableLimit)
        assertTrue(v.droppedFields.isEmpty())
    }

    @Test
    fun `an amount not in the text rejects everything`() {
        val v = guard.check(text, at, spend(LlmField("amount", "1,600.75", "160075"), LlmField("card_last4", "4321", "4321")))
        assertEquals(GuardVerdict.Rejected("amount"), v)
    }

    @Test
    fun `an amount cut out of a longer number rejects everything`() {
        val v = guard.check(text, at, spend(LlmField("amount", "500", "50000"), LlmField("card_last4", "4321", "4321")))
        assertEquals(GuardVerdict.Rejected("amount"), v)
    }

    @Test
    fun `a claimed value that differs from its raw text rejects a card number`() {
        val v = guard.check(text, at, spend(LlmField("amount", "1,500.75", "150075"), LlmField("card_last4", "4321", "4322")))
        assertEquals(GuardVerdict.Rejected("card_last4"), v)
    }

    @Test
    fun `other failing fields and fields the funding source forbids are dropped`() {
        val v = guard.check(
            text, at,
            spend(
                LlmField("amount", "1,500.75", "150075"),
                LlmField("card_last4", "4321", "4321"),
                LlmField("merchant", "OTHER SHOP", "OTHER SHOP"),
                LlmField("available_balance", "25,000", "2500000"),
                LlmField("points", "4321", "4321"),
            ),
        )
        v as GuardVerdict.Accepted
        assertEquals(listOf("merchant", "available_balance", "points"), v.droppedFields)
        assertEquals(null, v.extraction.fields.merchant)
    }

    @Test
    fun `missing required fields and a missing rail are rejected`() {
        assertEquals(GuardVerdict.Rejected("card_last4"), guard.check(text, at, spend(LlmField("amount", "1,500.75", "150075"))))
        assertEquals(
            GuardVerdict.Rejected("rail"),
            guard.check(text, at, spend(LlmField("amount", "1,500.75", "150075"), LlmField("card_last4", "4321", "4321"), rail = null)),
        )
    }

    @Test
    fun `cents with no digit before the point are read as cents, and their digits alone are no amount`() {
        val cents = "INR .50 spent on Sample Bank Card XX4321 at ACME STORE"
        val v = guard.check(cents, at, spend(LlmField("amount", ".50", "50"), LlmField("card_last4", "4321", "4321"))) as GuardVerdict.Accepted
        assertEquals(Paise(50), v.extraction.fields.amount)
        for (claim in listOf(LlmField("amount", "50", "5000"), LlmField("amount", ".50", "5000"))) {
            assertEquals(GuardVerdict.Rejected("amount"), guard.check(cents, at, spend(claim, LlmField("card_last4", "4321", "4321"))))
        }
        // In "Rs.50" the point is the mark's.
        val rupees = "Rs.50 spent on Sample Bank Card XX4321 at ACME STORE"
        assertEquals(Paise(5000), (guard.check(rupees, at, spend(LlmField("amount", "50", "5000"), LlmField("card_last4", "4321", "4321"))) as GuardVerdict.Accepted).extraction.fields.amount)
        // A template's capture keeps the rule it shares with the server.
        assertEquals(null, FieldConversion.amount(".50"))
    }
}
