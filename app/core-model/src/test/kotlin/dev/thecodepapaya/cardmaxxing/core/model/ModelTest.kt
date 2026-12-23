package dev.thecodepapaya.cardmaxxing.core.model

import dev.thecodepapaya.cardmaxxing.core.model.serialization.CoreJson
import dev.thecodepapaya.cardmaxxing.core.model.serialization.indiaDate
import dev.thecodepapaya.cardmaxxing.core.ports.ParsedFields
import dev.thecodepapaya.cardmaxxing.core.ports.instrumentKindOf
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import kotlinx.serialization.SerializationException
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class ModelTest {
    @Test
    fun paiseArithmeticAndJson() {
        assertEquals(Paise(150), Paise(100) + Paise(50))
        assertEquals(Paise(-50), -Paise(50))
        assertTrue(Paise(1) > Paise.ZERO)
        assertEquals("12345", CoreJson.encodeToString(Paise.serializer(), Paise(12345)))
    }

    @Test
    fun dateWindowIsInclusive() {
        val w = DateWindow(LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 31))
        assertTrue(LocalDate.of(2026, 12, 1) in w)
        assertTrue(LocalDate.of(2026, 12, 31) in w)
        assertFalse(LocalDate.of(2027, 1, 1) in w)
        assertThrows<IllegalArgumentException> { DateWindow(LocalDate.of(2026, 12, 2), LocalDate.of(2026, 12, 1)) }
    }

    @Test
    fun indiaDateCrossesMidnight() {
        assertEquals(LocalDate.of(2026, 12, 24), Instant.parse("2026-12-23T19:00:00Z").indiaDate())
        assertEquals(LocalDate.of(2026, 12, 23), Instant.parse("2026-12-23T18:29:59Z").indiaDate())
    }

    @Test
    fun templateRetirementIsStrictlyAfter183Days() {
        val seen = Instant.parse("2026-01-01T00:00:00Z")
        val s = TemplateLocalState("t", seen, null)
        assertFalse(s.isRetiredAsOf(seen + Duration.ofDays(183)))
        assertTrue(s.isRetiredAsOf(seen + Duration.ofDays(183).plusMillis(1)))
        val later = s.matched(seen + Duration.ofDays(10)).matched(seen + Duration.ofDays(5))
        assertEquals(seen + Duration.ofDays(10), later.lastMatchedAt)
    }

    @Test
    fun instrumentValidation() {
        val now = Instant.parse("2026-12-01T00:00:00Z")
        fun mk(kind: InstrumentKind, last4: String, product: String? = null) =
            Instrument(InstrumentId("i"), kind, "bank", last4, product, null, now, null, null, null, false)
        mk(InstrumentKind.CREDIT_CARD, "1234")
        mk(InstrumentKind.BANK_ACCOUNT, "123")
        assertThrows<IllegalArgumentException> { mk(InstrumentKind.CREDIT_CARD, "123") }
        assertThrows<IllegalArgumentException> { mk(InstrumentKind.BANK_ACCOUNT, "1234", "p") }
        assertThrows<IllegalArgumentException> { mk(InstrumentKind.DEBIT_CARD, "12a4") }
    }

    @Test
    fun instrumentKindFromFundingSource() {
        assertEquals(InstrumentKind.CREDIT_CARD, instrumentKindOf(FundingSource.CREDIT_CARD, ParsedFields(cardLast4 = "1111")))
        assertEquals(InstrumentKind.DEBIT_CARD, instrumentKindOf(FundingSource.BANK_ACCOUNT, ParsedFields(cardLast4 = "1111")))
        assertEquals(InstrumentKind.BANK_ACCOUNT, instrumentKindOf(FundingSource.BANK_ACCOUNT, ParsedFields(accountSuffix = "123")))
        assertNull(instrumentKindOf(FundingSource.CREDIT_CARD, ParsedFields()))
    }

    @Test
    fun eventJsonUsesTypeDiscriminatorAndRejectsUnknownKeys() {
        val e: Event = BenefitUsageLogged(
            EventId("manual:0"), InstrumentId("i"), Instant.parse("2026-12-01T10:00:00Z"), EventSource.Manual,
            BenefitType.DOMESTIC_AIRPORT_LOUNGE, 1,
        )
        val text = CoreJson.encodeToString(Event.serializer(), e)
        assertTrue(text.contains("\"type\":\"benefit_usage_logged\""), text)
        assertEquals(e, CoreJson.decodeFromString(Event.serializer(), text))
        assertThrows<SerializationException> {
            val unused: Event = CoreJson.decodeFromString(Event.serializer(), text.replace("\"count\":1", "\"count\":1,\"extra\":2"))
        }
    }
}
