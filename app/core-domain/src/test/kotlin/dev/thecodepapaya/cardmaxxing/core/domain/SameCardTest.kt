package dev.thecodepapaya.cardmaxxing.core.domain

import dev.thecodepapaya.cardmaxxing.core.model.Instrument
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentId
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentKind
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.Instant

/** Which card an answer would make one with the card asked about (phone-data-model.md 8.7, D114). Banks are invented. */
class SameCardTest {
    private fun card(id: String, issuer: String?, last4: String = "7720", kind: InstrumentKind = InstrumentKind.CREDIT_CARD, archived: Boolean = false) =
        Instrument(InstrumentId(id), kind, issuer, last4, null, null, Instant.parse("2026-12-01T06:00:00Z"), null, null, null, archived)

    private val found = card("found", "sender:TDWTRB")
    private val lakeshore = card("lakeshore", "lakeshore")
    private val hiddenDebit = card("hidden", "northwind", kind = InstrumentKind.DEBIT_CARD, archived = true)
    private val all = listOf(
        found, lakeshore, hiddenDebit,
        card("other-digits", "northwind", last4 = "1188"),
        card("account", "lakeshore", kind = InstrumentKind.BANK_ACCOUNT),
    )

    @Test
    fun `only other cards with the same digits can become one with it`() {
        assertEquals(listOf(lakeshore, hiddenDebit), SameCard.candidates(found, all))
        assertTrue(SameCard.candidates(card("account", "lakeshore", kind = InstrumentKind.BANK_ACCOUNT), all).isEmpty())
    }

    @Test
    fun `the same bank and kind make them one, a hidden card too`() {
        val candidates = SameCard.candidates(found, all)
        assertEquals(lakeshore, SameCard.of(candidates, "lakeshore", InstrumentKind.CREDIT_CARD))
        assertEquals(hiddenDebit, SameCard.of(candidates, "northwind", InstrumentKind.DEBIT_CARD))
        assertNull(SameCard.of(candidates, "lakeshore", InstrumentKind.DEBIT_CARD))
        assertNull(SameCard.of(candidates, "northwind", InstrumentKind.CREDIT_CARD))
        assertNull(SameCard.of(candidates, "tidewater", InstrumentKind.CREDIT_CARD))
    }
}
