package dev.thecodepapaya.cardmaxxing.core.parsing.template

import dev.thecodepapaya.cardmaxxing.core.model.EventType
import dev.thecodepapaya.cardmaxxing.core.model.FundingSource
import dev.thecodepapaya.cardmaxxing.core.model.Rail
import dev.thecodepapaya.cardmaxxing.core.model.TemplateLocalState
import dev.thecodepapaya.cardmaxxing.core.model.template.FieldSpec
import dev.thecodepapaya.cardmaxxing.core.model.template.SmsTemplate
import dev.thecodepapaya.cardmaxxing.core.model.template.TemplateOriginKind
import dev.thecodepapaya.cardmaxxing.core.model.template.TemplateStatus
import dev.thecodepapaya.cardmaxxing.core.ports.StoredTemplate
import dev.thecodepapaya.cardmaxxing.core.ports.TemplateMode
import dev.thecodepapaya.cardmaxxing.core.ports.TemplateSync
import java.time.Instant
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Rule ordering, the 9.3 value check, store re-validation and format_version handling. All data synthetic. */
class TemplateValidatorTest {

    private val engine = DefaultTemplateEngine()
    private val validator = TemplateValidator(engine)

    private val goodPattern =
        "^Spent Rs\\.(?<amt>[0-9]+(?:,[0-9]{2,3})*(?:\\.[0-9]{1,2})?) on card XX(?<card>[0-9]{4}) at (?<m>.+?)\\.$"

    private fun generated(
        pattern: String = goodPattern,
        sample: String? = "Spent Rs.{AMT} on card XX{CARD4} at {MERCHANT}.",
        fields: Map<String, FieldSpec> = mapOf("amount" to FieldSpec("amt"), "card_last4" to FieldSpec("card"), "merchant" to FieldSpec("m")),
        id: String = "gen-tstbnk-0001",
        version: Long = 5,
        priority: Int = 50,
    ) = SmsTemplate(
        formatVersion = 1, id = id, version = version, senders = listOf("TSTBNK"), eventType = EventType.SPEND,
        rail = Rail.CARD, fundingSource = FundingSource.CREDIT_CARD, pattern = pattern, fields = fields,
        priority = priority, status = TemplateStatus.ACTIVE, origin = TemplateOriginKind.GENERATED, scrubbedSample = sample,
    )

    @Test
    fun `a sound generated template passes rehydration`() {
        val r = validator.validate(generated())
        assertTrue(r.valid, r.violations.toString())
    }

    @Test
    fun `T10 is reported ahead of T11 when both fail`() {
        // The whole body is optional, so the pattern matches the empty string (T11) and rehydration finds no fields (T10).
        val p = "^(?:Spent Rs\\.(?<amt>[0-9,]+(?:\\.[0-9]{1,2})?) on card XX(?<card>[0-9]{4}) at (?<m>.+?)\\.)?"
        val r = validator.validate(generated(pattern = p, sample = "Paid Rs.{AMT} with card XX{CARD4} at {MERCHANT}."))
        assertEquals(RuleCode.T10, r.lowestRule, r.violations.toString())
        assertTrue(r.violations.any { it.rule == RuleCode.T11 })
    }

    @Test
    fun `a field captured over a placeholder that does not fit it fails T10`() {
        // amount sits where {BAL} stood: the 9.3 value check refuses it, as the Go validator does.
        val r = validator.validate(generated(sample = "Spent Rs.{BAL} on card XX{CARD4} at {MERCHANT}."))
        assertEquals(RuleCode.T10, r.lowestRule, r.violations.toString())
    }

    @Test
    fun `a field that captures a literal instead of a placeholder fails T10`() {
        // Sample value copied as a literal: card 4321 matches set A only by accident, and in any case no placeholder
        // stands where the card is captured.
        val p = "^Spent Rs\\.(?<amt>[0-9]+(?:,[0-9]{2,3})*(?:\\.[0-9]{1,2})?) on card XX(?<card>[0-9]{4}) at (?<m>.+?)\\.$"
        val r = validator.validate(generated(pattern = p, sample = "Spent Rs.{AMT} on card XX4321 at {MERCHANT}."))
        assertEquals(RuleCode.T10, r.lowestRule, r.violations.toString())
    }

    @Test
    fun `value check still runs when the rehydrated text is not canonical`() {
        // Double spaces and a trailing newline: spans are mapped into the canonical text rather than dropped.
        val ok = validator.validate(generated(sample = "Spent  Rs.{AMT} on card XX{CARD4}  at {MERCHANT}.\n"))
        assertTrue(ok.valid, ok.violations.toString())
        val bad = validator.validate(generated(sample = "Spent  Rs.{BAL} on card XX{CARD4}  at {MERCHANT}.\n"))
        assertEquals(RuleCode.T10, bad.lowestRule, bad.violations.toString())
    }

    @Test
    fun `canonical offsets agree with canonical text`() {
        val bodies = listOf("  a  b\u00A0\u00A0c \n", "Rs.5", "\u20B9 1,234.56  at\tX", "x\uD83D\uDE00  y", "", "   ")
        for (b in bodies) {
            val canon = Normalization.canonicalText(b)
            val off = Normalization.canonicalOffsets(b)
            var i = 0
            while (i < b.length) {
                val cp = b.codePointAt(i)
                if (!RegexDialect.isW(cp)) assertEquals(b[i], canon[off[i]], "body '$b' index $i")
                i += Character.charCount(cp)
            }
            assertEquals(canon.length, off[b.length], "body '$b'")
        }
    }

    @Test
    fun `an update to a known id is validated and a bad one keeps the stored record`() {
        val store = TemplateStore(validator)
        val now = Instant.parse("2026-12-01T00:00:00Z")
        val first = generated(sample = null, id = "tstbnk-cc-spend-v1", version = 5)
        assertTrue(store.applySync(TemplateSync(5, listOf(first)), now).rejected.isEmpty())

        val badPriority = first.copy(version = 6, priority = 5000)
        val badSender = first.copy(version = 7, senders = listOf("tst-bnk"))
        val r = store.applySync(TemplateSync(7, listOf(badPriority, badSender)), now)
        assertEquals(2, r.rejected.size)
        assertTrue(r.rejected.all { it is TemplateRejection.Invalid })
        assertTrue(r.changedIds.isEmpty())
        assertEquals(first, store[first.id]!!.template)

        val good = first.copy(version = 8, priority = 900, description = "Priority raised.")
        assertEquals(setOf(first.id), store.applySync(TemplateSync(8, listOf(good)), now).changedIds)
        assertEquals(900, store[first.id]!!.template.priority)
    }

    @Test
    fun `the engine ignores templates with an unknown format_version passed in directly`() {
        val now = Instant.parse("2026-12-01T00:00:00Z")
        val future = generated(sample = null).copy(formatVersion = 2)
        val sms = "Spent Rs.1,250.00 on card XX4821 at SAMPLE MART."
        val r = engine.evaluate("AD-TSTBNK-S", sms, now, TemplateMode.NEW, listOf(StoredTemplate(future, TemplateLocalState(future.id, now, null))))
        assertTrue(r.attempts.isEmpty())
        assertNull(r.match)
        assertNull(engine.test(future, "AD-TSTBNK-S", sms, now))
        // Same template at format_version 1 matches.
        assertEquals(future.id, engine.test(future.copy(formatVersion = 1), "AD-TSTBNK-S", sms, now)?.templateId)
    }
}
