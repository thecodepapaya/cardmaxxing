package app.cccompare.android.data

import app.cccompare.core.model.BalanceAnchor
import app.cccompare.core.model.BalanceKind
import app.cccompare.core.model.BalanceReading
import app.cccompare.core.model.BenefitType
import app.cccompare.core.model.BenefitUsageLogged
import app.cccompare.core.model.BillingCycleEstimate
import app.cccompare.core.model.BillingCycleMethod
import app.cccompare.core.model.EventId
import app.cccompare.core.model.EventSource
import app.cccompare.core.model.EventType
import app.cccompare.core.model.FundingSource
import app.cccompare.core.model.Instrument
import app.cccompare.core.model.InstrumentId
import app.cccompare.core.model.InstrumentKind
import app.cccompare.core.model.ManualEntry
import app.cccompare.core.model.Paise
import app.cccompare.core.model.ParseStatus
import app.cccompare.core.model.ParsedBy
import app.cccompare.core.model.ParserVersion
import app.cccompare.core.model.Rail
import app.cccompare.core.model.RawSms
import app.cccompare.core.model.RawSmsId
import app.cccompare.core.model.ReviewItem
import app.cccompare.core.model.ReviewReason
import app.cccompare.core.model.ReviewResolution
import app.cccompare.core.model.Spend
import app.cccompare.core.model.TemplateLocalState
import app.cccompare.core.model.template.FieldSpec
import app.cccompare.core.model.template.SmsTemplate
import app.cccompare.core.model.template.TemplateOriginKind
import app.cccompare.core.model.template.TemplateStatus
import java.time.Instant
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Synthetic data only: fake card digits, fake merchant, fake sender. */
class EntityMappersTest {
    private val t0 = Instant.parse("2026-12-20T18:45:00Z") // 21 Dec 00:15 India time
    private val rawId = RawSmsId("a".repeat(64))

    @Test
    fun enumsAreStoredAsSerialNames() {
        assertEquals("credit_card", InstrumentKind.serializer().dbName(InstrumentKind.CREDIT_CARD))
        assertEquals("awaiting_upload_consent", ReviewReason.serializer().dbName(ReviewReason.AWAITING_UPLOAD_CONSENT))
        assertEquals(ParsedBy.ON_DEVICE_LLM, ParsedBy.serializer().fromDb("on_device_llm"))
    }

    @Test
    fun instrumentRoundTrip() {
        val i = Instrument(
            InstrumentId("inst-1"), InstrumentKind.CREDIT_CARD, "testbank", "0042", "testbank-gold", "Gold",
            t0, rawId, LocalDate.of(2024, 2, 29), 12, false,
        )
        val e = i.toEntity()
        assertEquals("credit_card", e.kind)
        assertEquals("2024-02-29", e.cardSince)
        assertEquals(t0.toEpochMilli(), e.discoveredAt)
        assertEquals(i, e.toModel())
    }

    @Test
    fun rawSmsRoundTripSplitsParserVersion() {
        val sms = RawSms(
            rawId, "AD-TSTBNK-S", "TSTBNK", t0, "Spent Rs.10.00 on card 0042 at FAKE MART", ParseStatus.PARSED,
            ParsedBy.TEMPLATE, "tst-spend-v1", ParserVersion(3, 1007), t0,
        )
        val e = sms.toEntity()
        assertEquals(3, e.parserPipeline)
        assertEquals(1007L, e.parserTemplateSet)
        assertEquals("parsed", e.status)
        assertEquals(sms, e.toModel())
        val pending = sms.copy(status = ParseStatus.PENDING, parsedBy = null, templateId = null, parserVersion = null, lastParsedAt = null)
        assertEquals(pending, pending.toEntity().toModel())
    }

    @Test
    fun spendEventColumnsAndPayload() {
        val spend = Spend(
            EventId("sms:${rawId.value}:0"), InstrumentId("inst-1"), t0, EventSource.Sms(rawId, ParserVersion(1, 2)),
            Paise(12_345), Rail.UPI, "FAKE MART", "fake mart", null, "600000000001",
            BalanceReading(BalanceKind.AVAILABLE_CREDIT_LIMIT, Paise(100_000)),
        )
        val e = spend.toEntity(duplicateOf = EventId("sms:other:0"))
        assertEquals("spend", e.type)
        assertEquals("sms", e.source)
        assertEquals(rawId.value, e.rawSmsId)
        assertEquals(12_345L, e.amount)
        assertEquals("upi", e.rail)
        assertEquals("600000000001", e.upiRef)
        assertEquals("2026-12-21", e.localDate)
        assertEquals("sms:other:0", e.duplicateOf)
        assertEquals(spend, e.toModel())
        assertEquals(EventType.SPEND, spend.eventTypeOrNull())
    }

    @Test
    fun manualEntryRoundTrip() {
        val ev = BenefitUsageLogged(EventId("manual:1"), InstrumentId("inst-1"), t0, EventSource.Manual, BenefitType.RAILWAY_LOUNGE, 1)
        val entry = ManualEntry(ev.id, t0, ev)
        assertEquals(entry, entry.toEntity().toModel())
        val row = ev.toEntity()
        assertEquals("manual", row.source)
        assertEquals("benefit_usage_logged", row.type)
        assertNull(row.rawSmsId)
        assertNull(row.amount)
        assertNull(ev.eventTypeOrNull())
    }

    @Test
    fun templateRecordAndState() {
        val t = SmsTemplate(
            1, "tst-spend-v1", 1001, listOf("TSTBNK", "TSTBNK", "TSTCRD"), EventType.SPEND, Rail.CARD, FundingSource.CREDIT_CARD,
            "^Spent Rs\\.(?<amt>[0-9.]+)", mapOf("amount" to FieldSpec("amt")), 100, TemplateStatus.ACTIVE,
            TemplateOriginKind.CURATED,
        )
        val e = t.toEntity()
        assertEquals("active", e.status)
        assertEquals("spend", e.eventType)
        assertEquals(t, e.toModel())
        assertEquals(listOf("TSTBNK", "TSTCRD"), t.senderEntities().map { it.senderKey })
        val s = TemplateLocalState("tst-spend-v1", t0, null)
        assertEquals(s, s.toEntity().toModel())
    }

    @Test
    fun reviewAnchorAndCycleRoundTrip() {
        val r = ReviewItem(rawId, ReviewReason.LLM_GUARD_REJECTED, EventType.REFUND, t0, 2, t0, ReviewResolution.DISMISSED)
        assertEquals(r, r.toEntity().toModel())
        val a = BalanceAnchor(InstrumentId("i"), BalanceKind.OUTSTANDING, Paise(-5), t0, EventId("e"))
        assertEquals(a, a.toEntity().toModel())
        val c = BillingCycleEstimate(
            InstrumentId("i"), 31, BillingCycleMethod.STATEMENT_HISTORY, 0.75, 3, 4, 18,
            LocalDate.of(2026, 12, 31), LocalDate.of(2027, 1, 18),
        )
        val ce = c.toEntity(t0)
        assertEquals("statement_history", ce.method)
        assertEquals(t0.toEpochMilli(), ce.computedAt)
        assertEquals(c, ce.toModel())
    }
}
