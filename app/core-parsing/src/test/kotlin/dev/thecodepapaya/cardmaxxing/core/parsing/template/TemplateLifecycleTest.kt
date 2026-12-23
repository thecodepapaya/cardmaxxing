package dev.thecodepapaya.cardmaxxing.core.parsing.template

import dev.thecodepapaya.cardmaxxing.core.model.EventType
import dev.thecodepapaya.cardmaxxing.core.model.FundingSource
import dev.thecodepapaya.cardmaxxing.core.model.Paise
import dev.thecodepapaya.cardmaxxing.core.model.ParseStatus
import dev.thecodepapaya.cardmaxxing.core.model.ParsedBy
import dev.thecodepapaya.cardmaxxing.core.model.Rail
import dev.thecodepapaya.cardmaxxing.core.model.RawSms
import dev.thecodepapaya.cardmaxxing.core.model.RawSmsId
import dev.thecodepapaya.cardmaxxing.core.model.TemplateLocalState
import dev.thecodepapaya.cardmaxxing.core.model.template.FieldSpec
import dev.thecodepapaya.cardmaxxing.core.model.template.SmsTemplate
import dev.thecodepapaya.cardmaxxing.core.model.template.TemplateOriginKind
import dev.thecodepapaya.cardmaxxing.core.model.template.TemplateStatus
import dev.thecodepapaya.cardmaxxing.core.ports.StoredTemplate
import dev.thecodepapaya.cardmaxxing.core.ports.TemplateMode
import dev.thecodepapaya.cardmaxxing.core.ports.TemplateSync
import dev.thecodepapaya.cardmaxxing.core.ports.TrialOutcome
import java.time.Duration
import java.time.Instant
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Several live templates, last-matched tracking, retirement, loading, sync and re-parsing (sections 8, 10, 11). */
class TemplateLifecycleTest {

    private val engine = DefaultTemplateEngine()

    // All synthetic: invented sender, card digits, merchants.
    private val oldWording = template(
        id = "nwbank-cc-spend-old-v1", version = 10, priority = 100,
        pattern = "^Rs\\.(?<amt>[0-9,]+(?:\\.[0-9]{1,2})?) spent on card XX(?<card>[0-9]{4}) at (?<m>.+?)\\.",
    )
    private val newWording = template(
        id = "nwbank-cc-spend-new-v1", version = 20, priority = 100,
        pattern = "^INR (?<amt>[0-9,]+(?:\\.[0-9]{1,2})?) debited on card XX(?<card>[0-9]{4}) at (?<m>.+?)\\.",
    )
    private val oldSms = "Rs.1,250.00 spent on card XX4821 at SAMPLE MART."
    private val newSms = "INR 99.50 debited on card XX4821 at TEST CAFE."
    private val header = "AD-NWBANK-S"

    private fun template(
        id: String,
        version: Long,
        priority: Int,
        pattern: String,
        status: TemplateStatus = TemplateStatus.ACTIVE,
        senders: List<String> = listOf("NWBANK"),
    ) = SmsTemplate(
        formatVersion = 1, id = id, version = version, senders = senders, eventType = EventType.SPEND, rail = Rail.CARD,
        fundingSource = FundingSource.CREDIT_CARD, pattern = pattern,
        fields = mapOf("amount" to FieldSpec("amt"), "card_last4" to FieldSpec("card"), "merchant" to FieldSpec("m")),
        priority = priority, status = status, origin = TemplateOriginKind.CURATED,
    )

    private fun t(s: String): Instant = Instant.parse(s)

    private fun raw(id: String, body: String, at: Instant, status: ParseStatus, by: ParsedBy? = null, tpl: String? = null) = RawSms(
        id = RawSmsId(id), senderHeader = header, senderKey = "NWBANK", receivedAt = at, body = body, status = status,
        parsedBy = by, templateId = tpl, parserVersion = null, lastParsedAt = null,
    )

    @Test
    fun `several live templates for one sender each match their own wording`() {
        val now = t("2026-12-01T00:00:00Z")
        val stored = listOf(
            StoredTemplate(oldWording, TemplateLocalState(oldWording.id, now, null)),
            StoredTemplate(newWording, TemplateLocalState(newWording.id, now, null)),
        )
        val a = engine.evaluate(header, oldSms, now, TemplateMode.NEW, stored)
        assertEquals(oldWording.id, a.match?.template?.id)
        assertEquals(Paise(125000), a.extraction!!.fields.amount)
        assertEquals("INR", a.extraction!!.fields.currency)
        val b = engine.evaluate(header, newSms, now, TemplateMode.NEW, stored)
        // Same priority: id order puts "new" before "old", so "new" is tried first and matches.
        assertEquals(listOf(newWording.id), b.attempts.map { it.templateId })
        assertEquals(Paise(9950), b.extraction!!.fields.amount)
        assertEquals("TEST CAFE", b.extraction!!.fields.merchant)
    }

    @Test
    fun `retirement is strict at 183 days and a recent match revives`() {
        val last = t("2026-01-01T00:00:00Z")
        val state = TemplateLocalState(oldWording.id, t("2025-06-01T00:00:00Z"), last)
        val exactly = last.plus(Duration.ofDays(183))
        assertFalse(DefaultTemplateEngine.isRetired(state, exactly))
        assertTrue(DefaultTemplateEngine.isRetired(state, exactly.plusSeconds(1)))
        assertEquals(state.isRetiredAsOf(exactly.plusSeconds(1)), DefaultTemplateEngine.isRetired(state, exactly.plusSeconds(1)))

        val stored = listOf(StoredTemplate(oldWording, state))
        val late = exactly.plusSeconds(3600)
        val skipped = engine.evaluate(header, oldSms, late, TemplateMode.NEW, stored)
        assertEquals(listOf(TrialOutcome.SKIPPED_RETIRED), skipped.attempts.map { it.outcome })
        assertNull(skipped.updatedState)

        val reparsed = engine.evaluate(header, oldSms, late, TemplateMode.REPARSE, stored)
        assertEquals(TrialOutcome.MATCHED, reparsed.attempts.single().outcome)
        assertEquals(late, reparsed.updatedState!!.lastMatchedAt)
        // Revived: a new message an hour later is no longer skipped.
        val revived = reparsed.stateAfter(stored)
        assertEquals(TrialOutcome.MATCHED, engine.evaluate(header, oldSms, late.plusSeconds(3600), TemplateMode.NEW, revived).attempts.single().outcome)
    }

    @Test
    fun `a match on an old message never moves last_matched_at backwards`() {
        val st = TemplateLocalState(oldWording.id, t("2026-01-01T00:00:00Z"), t("2026-12-01T00:00:00Z"))
        val r = engine.evaluate(header, oldSms, t("2026-03-01T00:00:00Z"), TemplateMode.REPARSE, listOf(StoredTemplate(oldWording, st)))
        assertEquals(t("2026-12-01T00:00:00Z"), r.updatedState!!.lastMatchedAt)
    }

    @Test
    fun `test runs one template in mode new ignoring retirement`() {
        val x = engine.test(oldWording, header, oldSms, t("2030-01-01T00:00:00Z"))
        assertEquals(oldWording.id, x!!.templateId)
        assertNull(engine.test(oldWording, "AD-OTHERB-S", oldSms, t("2030-01-01T00:00:00Z")))
        assertNull(engine.test(oldWording, header, newSms, t("2030-01-01T00:00:00Z")))
    }

    @Test
    fun `sync upserts by id, keeps local state, ignores unknown versions and immutable conflicts`() {
        val store = TemplateStore()
        val first = t("2026-12-01T00:00:00Z")
        val r1 = store.applySync(TemplateSync(20, listOf(newWording, oldWording)), first)
        assertEquals(setOf(oldWording.id, newWording.id), r1.changedIds)
        assertEquals(20, store.datasetVersion)
        store.recordMatch(oldWording.id, t("2026-12-05T00:00:00Z"))

        // Mutable change (priority) under a new version: record replaced, state kept.
        val bumped = oldWording.copy(version = 30, priority = 300)
        // Immutable change (pattern) under a known id: ignored and reported.
        val conflicting = newWording.copy(version = 31, pattern = "^INR (?<amt>[0-9]+) on card XX(?<card>[0-9]{4}) at (?<m>.+?)\\.")
        val unknownFormat = template("nwbank-future-v1", 32, 100, "^X(?<amt>[0-9]+) XX(?<card>[0-9]{4}) (?<m>.+)").copy(formatVersion = 2)
        val r2 = store.applySync(TemplateSync(32, listOf(conflicting, unknownFormat, bumped)), t("2026-12-10T00:00:00Z"))
        assertEquals(setOf(oldWording.id), r2.changedIds)
        assertEquals(2, r2.rejected.size)
        assertTrue(r2.rejected.any { it is TemplateRejection.ImmutableConflict && it.properties == listOf("pattern") })
        assertTrue(r2.rejected.any { it is TemplateRejection.UnknownFormatVersion })
        assertEquals(300, store[oldWording.id]!!.template.priority)
        assertEquals(first, store[oldWording.id]!!.state.firstSeenAt)
        assertEquals(t("2026-12-05T00:00:00Z"), store[oldWording.id]!!.state.lastMatchedAt)
        assertEquals(newWording.pattern, store[newWording.id]!!.template.pattern)
        assertEquals(32, store.datasetVersion)
        assertEquals(listOf(oldWording.id, newWording.id), store.candidatesFor("NWBANK").map { it.template.id })
    }

    @Test
    fun `a candidate does not advance the dataset version and invalid templates are refused`() {
        val store = TemplateStore()
        store.applySync(TemplateSync(5, emptyList()), t("2026-12-01T00:00:00Z"))
        val cand = newWording.copy(id = "gen-nwbank-1a2b", version = 900, status = TemplateStatus.CANDIDATE, origin = TemplateOriginKind.GENERATED)
        assertEquals(setOf(cand.id), store.storeCandidate(cand, t("2026-12-02T00:00:00Z")).changedIds)
        assertEquals(5, store.datasetVersion)

        val bad = oldWording.copy(id = "nwbank-bad-v1", pattern = "^Rs\\.(?<amt>\\d+) XX(?<card>[0-9]{4}) (?<m>.+)")
        val r = store.applySync(TemplateSync(6, listOf(bad)), t("2026-12-03T00:00:00Z"))
        val rej = r.rejected.single() as TemplateRejection.Invalid
        assertEquals(RuleCode.T02, rej.violations.first().rule)
        assertNull(store[bad.id])
    }

    @Test
    fun `loading JSON accepts objects, arrays and template lists`() {
        val store = TemplateStore()
        val files = TemplateFixtures.caseFiles().take(3)
        for (f in files) {
            val r = store.loadJson(TemplateFixtures.read(f)["templates"]!!, t("2026-12-01T00:00:00Z"))
            assertTrue(r.rejected.isEmpty(), "${f.name}: ${r.rejected}")
        }
        assertTrue(store.all.isNotEmpty())
        val unknown = """{"format_version": 2, "id": "future-v1"}"""
        assertTrue(store.loadJson(unknown, t("2026-12-01T00:00:00Z")).rejected.single() is TemplateRejection.UnknownFormatVersion)
    }

    @Test
    fun `new templates re-parse pending and review messages, and withdrawals re-parse their messages`() {
        val store = TemplateStore()
        val day1 = t("2026-06-01T00:00:00Z")
        store.applySync(TemplateSync(10, listOf(oldWording)), day1)
        val reparser = TemplateReparser(engine, store)

        val messages = listOf(
            raw("a", newSms, t("2026-06-02T00:00:00Z"), ParseStatus.IN_REVIEW),
            raw("b", newSms, t("2026-06-03T00:00:00Z"), ParseStatus.PENDING),
            raw("c", oldSms, t("2026-06-04T00:00:00Z"), ParseStatus.PARSED, ParsedBy.TEMPLATE, oldWording.id),
            raw("d", newSms, t("2026-06-05T00:00:00Z"), ParseStatus.DISMISSED),
        )
        // The new wording arrives: messages a and b re-parse; c (parsed) and d (dismissed) do not.
        val applied = store.applySync(TemplateSync(20, listOf(newWording)), t("2026-12-20T00:00:00Z"))
        val results = reparser.afterSync(applied, messages)
        assertEquals(listOf("a", "b"), results.map { it.rawSmsId.value })
        assertTrue(results.all { it.report.match?.template?.id == newWording.id })
        // Matches on messages older than first_seen_at still count, latest one wins.
        assertEquals(t("2026-06-03T00:00:00Z"), store[newWording.id]!!.state.lastMatchedAt)

        // Withdrawing the old wording re-parses c, which now matches nothing.
        val withdrawn = oldWording.copy(version = 30, status = TemplateStatus.WITHDRAWN)
        val applied2 = store.applySync(TemplateSync(30, listOf(withdrawn)), t("2026-12-21T00:00:00Z"))
        assertEquals(setOf(oldWording.id), applied2.newlyWithdrawnIds)
        val again = reparser.afterSync(applied2, messages)
        val c = again.single { it.rawSmsId.value == "c" }
        assertNull(c.report.match)
        assertEquals(listOf(TrialOutcome.SKIPPED_WITHDRAWN), c.report.attempts.filter { it.templateId == oldWording.id }.map { it.outcome })

        // A sync that changes nothing re-parses nothing.
        assertTrue(reparser.afterSync(store.applySync(TemplateSync(30, emptyList()), t("2026-12-22T00:00:00Z")), messages).isEmpty())
    }

    @Test
    fun `retired templates still parse old messages on reparse`() {
        val store = TemplateStore()
        store.applySync(TemplateSync(10, listOf(oldWording)), t("2025-01-01T00:00:00Z"))
        // Long past retirement as of today, but reparse ignores retirement.
        val msg = raw("old", oldSms, t("2026-12-20T00:00:00Z"), ParseStatus.IN_REVIEW)
        val res = TemplateReparser(engine, store).reparse(listOf(msg)).single()
        assertEquals(oldWording.id, res.report.match?.template?.id)
        val fresh = engine.evaluate(header, oldSms, t("2026-12-20T00:00:00Z"), TemplateMode.NEW, listOf(StoredTemplate(oldWording, TemplateLocalState(oldWording.id, t("2025-01-01T00:00:00Z"), null))))
        assertEquals(TrialOutcome.SKIPPED_RETIRED, fresh.attempts.single().outcome)
    }
}
