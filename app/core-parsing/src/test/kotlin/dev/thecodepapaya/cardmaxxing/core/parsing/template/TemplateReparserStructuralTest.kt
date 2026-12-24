package dev.thecodepapaya.cardmaxxing.core.parsing.template

import dev.thecodepapaya.cardmaxxing.core.model.EventType
import dev.thecodepapaya.cardmaxxing.core.model.FundingSource
import dev.thecodepapaya.cardmaxxing.core.model.ParseStatus
import dev.thecodepapaya.cardmaxxing.core.model.ParsedBy
import dev.thecodepapaya.cardmaxxing.core.model.Rail
import dev.thecodepapaya.cardmaxxing.core.model.RawSms
import dev.thecodepapaya.cardmaxxing.core.model.RawSmsId
import dev.thecodepapaya.cardmaxxing.core.model.template.FieldSpec
import dev.thecodepapaya.cardmaxxing.core.model.template.SmsTemplate
import dev.thecodepapaya.cardmaxxing.core.model.template.TemplateOriginKind
import dev.thecodepapaya.cardmaxxing.core.model.template.TemplateStatus
import dev.thecodepapaya.cardmaxxing.core.ports.TemplateSync
import java.time.Instant
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * phone-data-model.md 8.1: when templates are added or changed, messages the structural extractor parsed from a
 * sender one of them names are re-run, so a template that matches replaces the structural parse. Invented data.
 */
class TemplateReparserStructuralTest {
    private val engine = DefaultTemplateEngine()
    private val day: Instant = Instant.parse("2026-12-20T00:00:00Z")
    private val body = "Rs.1,250.00 spent on card XX4821 at SAMPLE MART."

    private fun template(id: String, sender: String, version: Long) = SmsTemplate(
        formatVersion = 1,
        id = id,
        version = version,
        senders = listOf(sender),
        eventType = EventType.SPEND,
        rail = Rail.CARD,
        fundingSource = FundingSource.CREDIT_CARD,
        pattern = "^Rs\\.(?<amt>[0-9,]+(?:\\.[0-9]{1,2})?) spent on card XX(?<card>[0-9]{4}) at (?<merchant>.+?)\\.",
        fields = mapOf("amount" to FieldSpec("amt"), "card_last4" to FieldSpec("card"), "merchant" to FieldSpec("merchant")),
        priority = 100,
        status = TemplateStatus.ACTIVE,
        origin = TemplateOriginKind.CURATED,
    )

    private fun raw(id: String, sender: String, status: ParseStatus, by: ParsedBy?) = RawSms(
        id = RawSmsId(id), senderHeader = "AD-$sender-S", senderKey = sender, receivedAt = day, body = body, status = status,
        parsedBy = by, templateId = null, parserVersion = null, lastParsedAt = null,
    )

    private val messages = listOf(
        raw("structural-tdwtrb", "TDWTRB", ParseStatus.PARSED, ParsedBy.STRUCTURAL),
        raw("structural-mrdnbk", "MRDNBK", ParseStatus.PARSED, ParsedBy.STRUCTURAL),
        raw("llm-tdwtrb", "TDWTRB", ParseStatus.PARSED, ParsedBy.ON_DEVICE_LLM),
        raw("manual-tdwtrb", "TDWTRB", ParseStatus.PARSED, ParsedBy.MANUAL),
        raw("dismissed-tdwtrb", "TDWTRB", ParseStatus.DISMISSED, ParsedBy.STRUCTURAL),
        raw("pending-lkshor", "LKSHOR", ParseStatus.PENDING, null),
    )

    @Test
    fun `structural parses are selected only from senders the changed templates name`() {
        val reparser = TemplateReparser(engine, TemplateStore())
        assertEquals(listOf("pending-lkshor"), reparser.selectForReparse(messages, emptySet()).map { it.id.value })
        assertEquals(
            listOf("structural-tdwtrb", "pending-lkshor"),
            reparser.selectForReparse(messages, emptySet(), changedSenders = setOf("TDWTRB")).map { it.id.value },
        )
    }

    @Test
    fun `after a sync a new template replaces the structural parse of its sender's messages`() {
        val store = TemplateStore()
        val reparser = TemplateReparser(engine, store)
        val applied = store.applySync(TemplateSync(10, listOf(template("tdwtrb-spend-v1", "TDWTRB", 10))), day)
        assertEquals(setOf("TDWTRB"), reparser.changedSenders(applied))

        val results = reparser.afterSync(applied, messages)
        assertEquals(setOf("structural-tdwtrb", "pending-lkshor"), results.map { it.rawSmsId.value }.toSet())
        assertEquals("tdwtrb-spend-v1", results.single { it.rawSmsId.value == "structural-tdwtrb" }.report.match?.template?.id)

        // A sync that changes nothing selects nothing, and one for another sender leaves these parses alone.
        assertTrue(reparser.afterSync(store.applySync(TemplateSync(10, emptyList()), day), messages).isEmpty())
        val other = store.applySync(TemplateSync(20, listOf(template("nwbank-spend-v1", "NWBANK", 20))), day)
        assertEquals(listOf("pending-lkshor"), reparser.afterSync(other, messages).map { it.rawSmsId.value })
    }
}
