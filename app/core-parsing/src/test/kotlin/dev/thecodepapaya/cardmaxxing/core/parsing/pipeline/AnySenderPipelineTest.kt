package dev.thecodepapaya.cardmaxxing.core.parsing.pipeline

import dev.thecodepapaya.cardmaxxing.core.model.EventType
import dev.thecodepapaya.cardmaxxing.core.model.FundingSource
import dev.thecodepapaya.cardmaxxing.core.model.ParseStatus
import dev.thecodepapaya.cardmaxxing.core.model.ParsedBy
import dev.thecodepapaya.cardmaxxing.core.model.ParserVersion
import dev.thecodepapaya.cardmaxxing.core.model.Rail
import dev.thecodepapaya.cardmaxxing.core.model.RawSmsId
import dev.thecodepapaya.cardmaxxing.core.model.ReviewReason
import dev.thecodepapaya.cardmaxxing.core.model.ReviewResolution
import dev.thecodepapaya.cardmaxxing.core.model.TemplateLocalState
import dev.thecodepapaya.cardmaxxing.core.model.template.TemplateStatus
import dev.thecodepapaya.cardmaxxing.core.parsing.bundledScrubRules
import dev.thecodepapaya.cardmaxxing.core.parsing.bundledWording
import dev.thecodepapaya.cardmaxxing.core.parsing.detect.DirectorySenderFilter
import dev.thecodepapaya.cardmaxxing.core.parsing.detect.HeaderClass
import dev.thecodepapaya.cardmaxxing.core.parsing.detect.HeaderClasses
import dev.thecodepapaya.cardmaxxing.core.parsing.structural.RuleStructuralExtractor
import dev.thecodepapaya.cardmaxxing.core.ports.ConsentDecision
import dev.thecodepapaya.cardmaxxing.core.ports.Detection
import dev.thecodepapaya.cardmaxxing.core.ports.GuardVerdict
import dev.thecodepapaya.cardmaxxing.core.ports.IgnoreReason
import dev.thecodepapaya.cardmaxxing.core.ports.IncomingSms
import dev.thecodepapaya.cardmaxxing.core.ports.LlmAvailability
import dev.thecodepapaya.cardmaxxing.core.ports.LlmExtraction
import dev.thecodepapaya.cardmaxxing.core.ports.LlmField
import dev.thecodepapaya.cardmaxxing.core.ports.ParseMode
import dev.thecodepapaya.cardmaxxing.core.ports.ParseOutcome
import dev.thecodepapaya.cardmaxxing.core.ports.ScrubResult
import dev.thecodepapaya.cardmaxxing.core.ports.SenderFilter
import dev.thecodepapaya.cardmaxxing.core.ports.StoredTemplate
import dev.thecodepapaya.cardmaxxing.core.ports.StructuralExtractor
import dev.thecodepapaya.cardmaxxing.core.ports.TemplateBackendResult
import dev.thecodepapaya.cardmaxxing.core.ports.TemplateMode
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Steps 1 and 5 of phone-data-model.md 8.1 (P34, P35): a sender in no directory, the admission gate, learned senders
 * and the structural extractor. Every collaborator is a fake, so nothing here depends on the real directory, gate or
 * extractor. Invented banks, shops and digits only.
 */
class AnySenderPipelineTest {
    private val now: Instant = Instant.parse("2026-12-23T10:00:00Z")
    private val receivedAt: Instant = Instant.parse("2026-12-21T09:02:30Z")

    private val body = "Rs.1,234.50 spent on Tidewater Bank Card XX4401 at ACME STORE on 21-12-26."
    private val sms = IncomingSms("AD-TDWTRB-S", body, receivedAt)

    private val engine = FakeEngine()
    private val templates = FakeTemplateRepository()
    private val llm = FakeLlm(availability = LlmAvailability.UNAVAILABLE)
    private val consent = FakeConsent(ConsentDecision.ASK_LATER)
    private val backend = FakeBackend()
    private val resolver = FakeResolver()
    private val store = FakeRawStore()
    private val gate = FakeGate()
    private val learned = FakeLearnedSenders()
    private val structural = FakeStructural()
    private var likelyEvent = true

    /** Marks what each stage claimed, so a test can tell whose claims the guard saw and which parse was saved. */
    private val structuralClaims = claims("123450")
    private val modelClaims = claims("999900")
    private val guarded = mutableListOf<LlmExtraction>()
    private var accept: (LlmExtraction) -> Boolean = { true }
    private val guard = FakeGuard { claimed ->
        guarded += claimed
        if (accept(claimed)) {
            GuardVerdict.Accepted(spendExtraction(null, claimed.fields.first().value.toLong(), "4401"), emptyList())
        } else {
            GuardVerdict.Rejected("amount")
        }
    }

    /** The directory sees a learned sender at once, as the phone's does after its rebuild. */
    private val directory = FakeDirectory(listed = mapOf("NWBANK" to "northwind-bank"), learned = learned.known)

    private fun claims(amount: String) = LlmExtraction(
        eventType = EventType.SPEND,
        rail = Rail.CARD,
        fundingSource = FundingSource.CREDIT_CARD,
        fields = listOf(LlmField("amount", "1,234.50", amount), LlmField("card_last4", "4401", "4401")),
    )

    private fun pipeline(
        filter: SenderFilter = directory,
        withGate: Boolean = true,
        withLearned: Boolean = true,
        at: Instant = now,
        extractor: StructuralExtractor = structural,
    ) = DefaultParsePipeline(
        scrubRules = { bundledScrubRules }, wording = { bundledWording },
        senderFilter = filter,
        templateEngine = engine,
        templateRepository = templates,
        detector = { _, _ -> Detection(likelyEvent, if (likelyEvent) EventType.SPEND else null, if (likelyEvent) 1f else 0f) },
        llm = llm,
        guard = guard,
        scrubber = { ScrubResult("Rs.{AMT} spent on Tidewater Bank Card XX{CARD4} at {MERCHANT} on {DATE:dd-MM-yy}.", emptyList()) },
        consent = consent,
        backend = backend,
        instrumentResolver = resolver,
        eventFactory = FakeEventFactory(),
        store = store,
        clock = Clock.fixed(at, ZoneOffset.UTC),
        admissionGate = gate.takeIf { withGate },
        learnedSenders = learned.takeIf { withLearned },
        structural = extractor,
    )

    private fun idOf(key: String, text: String = body): RawSmsId = RawSmsIds.of(key, receivedAt, text)
    private val id: RawSmsId get() = idOf("TDWTRB")

    /** The sender has been confirmed before: most of what follows is about its messages, not about admission. */
    private fun senderIsLearned() {
        learned.known += "TDWTRB"
    }

    private fun assertNothingKept() {
        assertTrue(store.raws.isEmpty())
        assertTrue(store.pendingInserts.isEmpty())
        assertTrue(store.reviews.isEmpty())
        assertTrue(store.events.isEmpty())
        assertEquals(0, resolver.calls)
        assertNothingSent()
    }

    private fun assertNothingSent() {
        assertTrue(backend.requests.isEmpty())
        assertTrue(consent.previews.isEmpty())
    }

    // -------------------------------------------------------------------------------------------- step 1

    @Test
    fun `an unknown sender whose message fails the gate stores nothing and is not learned`() = runTest {
        gate.admits = { false }
        for (mode in listOf(ParseMode.ON_ARRIVAL, ParseMode.BACKFILL)) {
            assertEquals(ParseOutcome.Ignored(IgnoreReason.UNREGISTERED_SENDER), pipeline().process(sms, mode))
        }
        assertEquals(2, gate.seen.size)
        assertTrue(learned.calls.isEmpty())
        assertTrue(engine.matchModes.isEmpty(), "no template is tried")
        assertTrue(structural.hints.isEmpty())
        assertEquals(0, llm.extractCalls)
        assertNothingKept()
    }

    @Test
    fun `the gate is shown the canonical text`() = runTest {
        pipeline().process(sms.copy(body = "Rs.1,234.50  spent on\nCard XX4401 "), ParseMode.ON_ARRIVAL)
        assertEquals(listOf("Rs.1,234.50 spent on Card XX4401"), gate.seen)
    }

    @Test
    fun `a rejected sender is never shown to the gate, whatever it says`() = runTest {
        val p = pipeline()
        assertEquals(ParseOutcome.Ignored(IgnoreReason.UNREGISTERED_SENDER), p.process(sms.copy(senderHeader = "+919000000001"), ParseMode.ON_ARRIVAL))
        assertEquals(ParseOutcome.Ignored(IgnoreReason.UNREGISTERED_SENDER), p.process(sms.copy(senderHeader = "567678"), ParseMode.ON_ARRIVAL))
        assertEquals(ParseOutcome.Ignored(IgnoreReason.PROMOTIONAL_SENDER), p.process(sms.copy(senderHeader = "VM-TDWTRB-P"), ParseMode.ON_ARRIVAL))
        assertEquals(ParseOutcome.Ignored(IgnoreReason.UNREGISTERED_SENDER), p.process(sms.copy(senderHeader = "VM-ZZTEST-G"), ParseMode.BACKFILL))
        assertEquals(ParseOutcome.Ignored(IgnoreReason.PROMOTIONAL_SENDER), p.process(sms.copy(senderHeader = "VM-NWBANK-P"), ParseMode.BACKFILL), "a listed bank's too")
        assertTrue(gate.seen.isEmpty(), "the body is never read")
        assertTrue(learned.calls.isEmpty())
        assertNothingKept()
    }

    @Test
    fun `a header the operators' list gives to a shop founds nothing, however many payments it reports`() = runTest {
        structural.result = structuralClaims
        llm.availability = LlmAvailability.AVAILABLE
        consent.decision = ConsentDecision.ALLOW
        val shops = HeaderClasses { if (it == "TDWTRB") HeaderClass.OTHER else null }
        val p = pipeline(filter = DirectorySenderFilter(listed = mapOf("NWBANK" to "northwind-bank"), headerClasses = shops))
        for ((i, mode) in listOf(ParseMode.ON_ARRIVAL, ParseMode.ON_ARRIVAL, ParseMode.BACKFILL).withIndex()) {
            assertEquals(ParseOutcome.Ignored(IgnoreReason.UNREGISTERED_SENDER), p.process(sms.copy(body = "$body Ref 700$i"), mode))
        }
        assertTrue(gate.seen.isEmpty(), "the body is never read")
        assertTrue(learned.calls.isEmpty(), "it never becomes a learned sender")
        assertEquals(0, resolver.calls)
        assertEquals(0, llm.extractCalls)
        assertNothingKept()
        assertNothingSent()
        // The same payments from a header the list does not have are read as before: held, then confirmed.
        val q = pipeline(filter = DirectorySenderFilter(headerClasses = { null }))
        assertEquals(ParseOutcome.Ignored(IgnoreReason.SENDER_NOT_CONFIRMED), q.process(sms, ParseMode.ON_ARRIVAL))
        assertTrue(q.process(sms.copy(body = "$body Ref 7001"), ParseMode.ON_ARRIVAL) is ParseOutcome.Parsed)
        assertEquals(listOf("TDWTRB" to receivedAt), learned.calls)
    }

    @Test
    fun `a listed sender is not shown to the gate and keeps its catalog issuer`() = runTest {
        structural.result = structuralClaims
        val out = pipeline().process(sms.copy(senderHeader = "AD-NWBANK-S"), ParseMode.ON_ARRIVAL) as ParseOutcome.Parsed
        assertTrue(gate.seen.isEmpty())
        assertTrue(learned.calls.isEmpty())
        assertEquals("inst-northwind-bank-4401", out.events.single().instrumentId.value)
    }

    @Test
    fun `a template sender is not shown to the gate and its card is under the sender key`() = runTest {
        structural.result = structuralClaims
        val p = pipeline(filter = FakeDirectory(templateKeys = setOf("MRDNBK")))
        val out = p.process(sms.copy(senderHeader = "JD-MRDNBK-T"), ParseMode.BACKFILL) as ParseOutcome.Parsed
        assertTrue(gate.seen.isEmpty())
        assertTrue(learned.calls.isEmpty())
        assertEquals("inst-sender:MRDNBK-4401", out.events.single().instrumentId.value)
    }

    @Test
    fun `the first message that passes the gate is held, the second different one confirms the sender and both are read`() = runTest {
        structural.result = structuralClaims
        llm.availability = LlmAvailability.AVAILABLE
        consent.decision = ConsentDecision.ALLOW
        val p = pipeline()
        assertEquals(ParseOutcome.Ignored(IgnoreReason.SENDER_NOT_CONFIRMED), p.process(sms, ParseMode.ON_ARRIVAL))
        assertEquals(ParseStatus.PENDING, store.raws.getValue(id).status)
        assertTrue(learned.calls.isEmpty())
        assertTrue(store.events.isEmpty() && store.reviews.isEmpty())
        assertEquals(0, resolver.calls)
        assertEquals(0, llm.extractCalls)
        assertNothingSent()

        val second = p.process(sms.copy(body = "$body Ref 7001"), ParseMode.ON_ARRIVAL) as ParseOutcome.Parsed
        assertEquals(listOf("TDWTRB" to receivedAt), learned.calls)
        assertEquals("inst-sender:TDWTRB-4401", second.events.single().instrumentId.value)
        assertEquals(setOf(ParseStatus.PARSED), store.raws.values.map { it.status }.toSet(), "the held one is read too")
        assertEquals(2, store.events.values.flatten().size)
        assertEquals("AD-TDWTRB-S", store.raws.getValue(id).senderHeader)
        assertNothingSent()
    }

    @Test
    fun `the suffixes S, T and none are one sender to the two-message rule`() = runTest {
        structural.result = structuralClaims
        for ((n, pair) in listOf("S" to "T", "T" to "S", "S" to "", "" to "S", "T" to "").withIndex()) {
            val key = "ZZTST" + ('A' + n)
            fun header(suffix: String) = "AD-$key" + if (suffix.isEmpty()) "" else "-$suffix"
            val p = pipeline()
            val first = p.process(sms.copy(senderHeader = header(pair.first)), ParseMode.ON_ARRIVAL)
            assertEquals(ParseOutcome.Ignored(IgnoreReason.SENDER_NOT_CONFIRMED), first, "$pair")
            val second = p.process(sms.copy(senderHeader = header(pair.second), body = "$body Ref 7001"), ParseMode.ON_ARRIVAL)
            assertTrue(second is ParseOutcome.Parsed, "$pair: $second")
            assertEquals(setOf(ParseStatus.PARSED), store.raws.values.filter { it.senderKey == key }.map { it.status }.toSet(), "$pair")
            assertTrue(key in learned.known, "$pair")
        }
    }

    @Test
    fun `the same text again, however often, does not confirm a sender`() = runTest {
        structural.result = structuralClaims
        val p = pipeline()
        repeat(4) { n ->
            val out = p.process(sms.copy(receivedAt = receivedAt.plusSeconds(3600L * n)), ParseMode.ON_ARRIVAL)
            assertEquals(ParseOutcome.Ignored(IgnoreReason.SENDER_NOT_CONFIRMED), out)
        }
        assertTrue(learned.calls.isEmpty())
        assertTrue(store.events.isEmpty())
    }

    @Test
    fun `a repeat of a held message is not stored a second time`() = runTest {
        repeat(3) { n ->
            val out = pipeline().process(IncomingSms("AD-TDWTRB-S", body, receivedAt.plusSeconds(60L * n)), ParseMode.ON_ARRIVAL)
            assertEquals(ParseOutcome.Ignored(IgnoreReason.SENDER_NOT_CONFIRMED), out)
        }
        assertEquals(1, store.raws.size)
    }

    @Test
    fun `an unreadable message of a third party is dropped before anybody is asked, one that is read is kept`() = runTest {
        senderIsLearned()
        resolver.thirdParties += "TDWTRB"
        structural.result = null
        val out = pipeline().process(sms, ParseMode.ON_ARRIVAL)
        assertEquals(ParseOutcome.Ignored(IgnoreReason.NOT_AN_EVENT), out)
        assertTrue(store.raws.isEmpty() && store.reviews.isEmpty() && backend.requests.isEmpty())
        assertTrue(consent.previews.isEmpty())

        structural.result = structuralClaims
        assertTrue(pipeline().process(sms, ParseMode.ON_ARRIVAL) is ParseOutcome.Parsed)
        // A listed sender is never one, whatever its cards say.
        resolver.thirdParties += "NWBANK"
        structural.result = null
        assertTrue(pipeline().process(sms.copy(senderHeader = "AD-NWBANK-S"), ParseMode.ON_ARRIVAL) is ParseOutcome.Queued)
    }

    @Test
    fun `a refused sender's new message is not read or kept, however many come, until it is taken back`() = runTest {
        structural.result = structuralClaims
        learned.refused += "TDWTRB"
        for (n in 0..3) for (mode in listOf(ParseMode.ON_ARRIVAL, ParseMode.BACKFILL)) {
            assertEquals(ParseOutcome.Ignored(IgnoreReason.UNREGISTERED_SENDER), pipeline().process(sms.copy(body = "$body Ref 700$n"), mode))
        }
        assertTrue(gate.seen.isEmpty(), "the body is never read")
        assertTrue(learned.calls.isEmpty())
        assertNothingKept()

        learned.refused.clear()
        senderIsLearned()
        assertTrue(pipeline().process(sms, ParseMode.ON_ARRIVAL) is ParseOutcome.Parsed)
    }

    @Test
    fun `what waits in review from a sender refused since is left alone, and what was read stays readable`() = runTest {
        senderIsLearned()
        pipeline().process(sms, ParseMode.BACKFILL)
        val waiting = store.reviews.getValue(id)
        structural.result = structuralClaims
        val read = sms.copy(body = "$body Ref 7001")
        pipeline().process(read, ParseMode.ON_ARRIVAL)
        val previews = consent.previews.size
        learned.known.clear()
        learned.refused += "TDWTRB"
        consent.decision = ConsentDecision.ALLOW
        assertEquals(ParseOutcome.Ignored(IgnoreReason.UNREGISTERED_SENDER), pipeline().retry(id, ParseMode.ON_ARRIVAL))
        assertEquals(waiting, store.reviews.getValue(id))
        assertEquals(previews, consent.previews.size)
        assertTrue(backend.requests.isEmpty())
        assertTrue(pipeline().reparse(listOf(idOf("TDWTRB", read.body))).none { it == ParseOutcome.Ignored(IgnoreReason.UNREGISTERED_SENDER) })
    }

    @Test
    fun `a sender nothing was ever read of waits for the phone's model, then its message is deleted, never asked about`() = runTest {
        senderIsLearned()
        resolver.thirdParties += "TDWTRB"
        llm.availability = LlmAvailability.DOWNLOADABLE
        assertEquals(ParseOutcome.Ignored(IgnoreReason.SENDER_NOT_CONFIRMED), pipeline().process(sms, ParseMode.BACKFILL))
        assertEquals(ParseStatus.PENDING, store.raws.getValue(id).status)
        assertTrue(store.reviews.isEmpty())
        assertNothingSent()

        // The model is there and cannot read it either.
        llm.availability = LlmAvailability.AVAILABLE
        guard.verdict = { GuardVerdict.Rejected("amount") }
        llm.result = modelClaims
        assertEquals(ParseOutcome.Ignored(IgnoreReason.NOT_AN_EVENT), pipeline().retry(id, ParseMode.BACKFILL))
        assertTrue(store.raws.isEmpty() && store.reviews.isEmpty())
        assertNothingSent()
    }

    @Test
    fun `a message dropped before another showed that the card is its sender's own is kept after all`() = runTest {
        // The held payment is read after the message that confirmed the sender, which no rule can read.
        val extractor = structural
        resolver.noCard = { store.events.isEmpty() }
        val unread = sms.copy(body = "Late fee on Card XX4401 Rs.99 charged.")
        val byText = StructuralExtractor { text, at, hint ->
            extractor.result = structuralClaims.takeIf { text == body }
            extractor.extract(text, at, hint)
        }
        val p = pipeline(extractor = byText)
        assertEquals(ParseOutcome.Ignored(IgnoreReason.SENDER_NOT_CONFIRMED), p.process(sms, ParseMode.ON_ARRIVAL))
        val out = p.process(unread, ParseMode.ON_ARRIVAL)
        assertTrue(out is ParseOutcome.Queued, "$out")
        assertEquals(setOf(ParseStatus.PARSED, ParseStatus.IN_REVIEW), store.raws.values.map { it.status }.toSet())
    }

    @Test
    fun `a held message stays held through retries and re-parses, and nothing of it is sent`() = runTest {
        structural.result = structuralClaims
        consent.decision = ConsentDecision.ALLOW
        val p = pipeline()
        p.process(sms, ParseMode.BACKFILL)
        val held = store.raws.getValue(id)
        for (mode in listOf(ParseMode.BACKFILL, ParseMode.ON_ARRIVAL)) {
            assertEquals(ParseOutcome.Ignored(IgnoreReason.SENDER_NOT_CONFIRMED), p.retry(id, mode))
        }
        assertEquals(listOf(ParseOutcome.Ignored(IgnoreReason.SENDER_NOT_CONFIRMED)), p.reparse(listOf(id)))
        assertEquals(held, store.raws.getValue(id))
        assertTrue(store.reviews.isEmpty())
        assertNothingSent()
    }

    @Test
    fun `every message of a learned sender is tested, and one that fails is not stored`() = runTest {
        senderIsLearned()
        val bill = sms.copy(body = "Your Tidewater Bank Card XX4401 statement is ready. Total due Rs.9,000.00 by 05-01-27.")
        val read = pipeline().process(bill, ParseMode.BACKFILL)
        assertTrue(read is ParseOutcome.Queued, "$read")
        assertEquals(listOf(bill.body), gate.seenFromLearned)
        assertTrue(gate.seen.isEmpty())

        gate.fromLearned = { false }
        engine.matcher = { _, _ -> spendExtraction("tdw-spend-v1") }
        consent.decision = ConsentDecision.ALLOW
        val out = pipeline().process(sms, ParseMode.ON_ARRIVAL)
        assertEquals(ParseOutcome.Ignored(IgnoreReason.NOT_AN_EVENT), out)
        assertEquals(1, store.raws.size)
        assertEquals(0, resolver.calls)
        assertEquals(1, consent.previews.size, "only the bill was ever offered for sending")
        assertTrue(backend.requests.isEmpty())
    }

    @Test
    fun `a message waiting in review from a learned sender that no longer passes the test is never sent`() = runTest {
        senderIsLearned()
        pipeline().process(sms, ParseMode.BACKFILL)
        gate.fromLearned = { false }
        consent.decision = ConsentDecision.ALLOW
        val before = store.reviews.getValue(id)
        assertEquals(ParseOutcome.Ignored(IgnoreReason.NOT_AN_EVENT), pipeline().retry(id, ParseMode.ON_ARRIVAL))
        assertEquals(before, store.reviews.getValue(id))
        assertTrue(backend.requests.isEmpty())
    }

    @Test
    fun `a directory that has not caught up asks the gate again and the sender is counted, not learned twice`() = runTest {
        val stale = FakeDirectory()
        for (n in 0..2) pipeline(filter = stale).process(sms.copy(body = "$body Ref 700$n"), ParseMode.BACKFILL)
        assertEquals(2, learned.calls.size)
        assertEquals(setOf("TDWTRB"), learned.known)
        assertEquals(3, store.reviews.size)
    }

    @Test
    fun `an admitted message the detector turns down is not stored`() = runTest {
        likelyEvent = false
        assertEquals(ParseOutcome.Ignored(IgnoreReason.NOT_AN_EVENT), pipeline().process(sms, ParseMode.ON_ARRIVAL))
        assertTrue(learned.known.isEmpty())
        assertNothingKept()
    }

    @Test
    fun `without a gate or without a place to remember, an unknown sender is ignored`() = runTest {
        structural.result = structuralClaims
        assertEquals(ParseOutcome.Ignored(IgnoreReason.UNREGISTERED_SENDER), pipeline(withGate = false).process(sms, ParseMode.ON_ARRIVAL))
        assertEquals(ParseOutcome.Ignored(IgnoreReason.UNREGISTERED_SENDER), pipeline(withLearned = false).process(sms, ParseMode.ON_ARRIVAL))
        assertTrue(gate.seen.isEmpty())
        assertTrue(learned.calls.isEmpty())
        assertNothingKept()
    }

    @Test
    fun `a sender that cannot be remembered fails the run before the message is stored`() = runTest {
        learned.fail = true
        val p = pipeline()
        p.process(sms, ParseMode.BACKFILL)
        assertThrows(IllegalStateException::class.java) {
            kotlinx.coroutines.runBlocking { p.process(sms.copy(body = "$body Ref 7001"), ParseMode.BACKFILL) }
        }
        assertEquals(setOf(id), store.raws.keys, "only the held one")
        assertEquals(0, resolver.calls)
        assertNothingSent()
    }

    @Test
    fun `the same admitted message twice is stored once`() = runTest {
        structural.result = structuralClaims
        val p = pipeline(filter = FakeDirectory())
        p.process(sms, ParseMode.BACKFILL)
        assertEquals(ParseOutcome.Ignored(IgnoreReason.ALREADY_STORED), p.process(sms, ParseMode.BACKFILL))
        assertEquals(1, store.raws.size)
    }

    @Test
    fun `a stored message whose sender is no longer admitted is left untouched by a retry and a re-parse`() = runTest {
        senderIsLearned()
        pipeline().process(sms, ParseMode.BACKFILL)
        val before = store.raws.getValue(id)
        val item = store.reviews.getValue(id)

        // The phone forgot the sender (a directory that lost it) and the gate now says no.
        val forgot = pipeline(filter = FakeDirectory())
        gate.admits = { false }
        engine.matcher = { _, _ -> spendExtraction("tdw-spend-v1") }
        assertEquals(ParseOutcome.Ignored(IgnoreReason.UNREGISTERED_SENDER), forgot.retry(id, ParseMode.BACKFILL))
        assertEquals(listOf(ParseOutcome.Ignored(IgnoreReason.UNREGISTERED_SENDER)), forgot.reparse(listOf(id)))
        assertEquals(before, store.raws.getValue(id))
        assertEquals(item, store.reviews.getValue(id))

        // Admitted by the gate again, but it is the only message there is: left alone until another one confirms the sender.
        gate.admits = { true }
        assertEquals(listOf(ParseOutcome.Ignored(IgnoreReason.SENDER_NOT_CONFIRMED)), forgot.reparse(listOf(id)))
        assertEquals(before, store.raws.getValue(id))
        store.raws[idOf("TDWTRB", "$body Ref 7001")] = before.copy(id = idOf("TDWTRB", "$body Ref 7001"), body = "$body Ref 7001")
        assertTrue(forgot.reparse(listOf(id)).single() is ParseOutcome.Parsed)
        assertEquals(1, learned.calls.size)
    }

    // -------------------------------------------------------------------------------------------- step 5

    @Test
    fun `a structural parse is saved as STRUCTURAL with no template id, in every mode`() = runTest {
        senderIsLearned()
        structural.result = structuralClaims
        llm.availability = LlmAvailability.AVAILABLE
        for ((n, mode) in listOf(ParseMode.ON_ARRIVAL, ParseMode.BACKFILL).withIndex()) {
            val text = "$body Ref 700$n"
            val out = pipeline().process(sms.copy(body = text), mode) as ParseOutcome.Parsed
            val raw = store.raws.getValue(idOf("TDWTRB", text))

            assertEquals(ParsedBy.STRUCTURAL, out.by, "$mode")
            assertNull(out.templateId)
            assertEquals(ParseStatus.PARSED, raw.status)
            assertEquals(ParsedBy.STRUCTURAL, raw.parsedBy)
            assertNull(raw.templateId)
            assertEquals(ParserVersion(DefaultParsePipeline.PIPELINE_VERSION, 1042), raw.parserVersion)
            assertEquals(now, raw.lastParsedAt)
            assertEquals(text, raw.body)
            assertEquals(123450L, (out.events.single() as dev.thecodepapaya.cardmaxxing.core.model.Spend).amount.value)
            assertNull(store.reviews[raw.id])
        }
        assertEquals(listOf<EventType?>(EventType.SPEND, EventType.SPEND), structural.hints, "the detector's type is the hint")
        assertEquals(listOf(structuralClaims, structuralClaims), guarded, "the extractor's claims went through the guard")
        assertEquals(0, llm.extractCalls, "the model is not asked")
        assertTrue(templates.direct.isEmpty())
        assertNothingSent()
    }

    @Test
    fun `the parser code version went up with the conditional credits it leaves out`() {
        assertEquals(14, DefaultParsePipeline.PIPELINE_VERSION)
    }

    @Test
    fun `figures with no mark are rupees, but not from an unlisted bank that has stated a balance in another currency`() = runTest {
        senderIsLearned()
        val unmarked = "A/c XX4401 debited by 1,234.50 on 05-11-26. Avl Bal Rs.2,400"
        val abroad = "AED 25.00 spent on card XX4401. Avl limit AED 2,400.00"
        val p = pipeline(extractor = RuleStructuralExtractor(bundledWording))
        p.process(sms.copy(body = unmarked), ParseMode.ON_ARRIVAL)
        assertEquals(setOf("amount", "account_suffix", "txn_date", "available_balance"), guarded.last().fields.map { it.name }.toSet())
        p.process(sms.copy(body = abroad), ParseMode.ON_ARRIVAL)
        p.process(sms.copy(body = "$unmarked."), ParseMode.ON_ARRIVAL)
        assertEquals(setOf("account_suffix", "txn_date", "available_balance"), guarded.last().fields.map { it.name }.toSet(), "the marked figure stays")
        // A bank of the catalog is Indian: a balance it states abroad changes nothing.
        p.process(sms.copy(senderHeader = "AD-NWBANK-S", body = abroad), ParseMode.ON_ARRIVAL)
        p.process(sms.copy(senderHeader = "AD-NWBANK-S", body = unmarked), ParseMode.ON_ARRIVAL)
        assertTrue(guarded.last().fields.any { it.name == "amount" })
    }

    @Test
    fun `what was read as rupees before the bank stated a balance abroad is taken back, whichever message came first`() = runTest {
        senderIsLearned()
        accept = { claimed -> claimed.fields.any { it.name == "amount" } }
        val unmarked = "A/c XX4401 debited by 1,234.50 on 05-11-26."
        val marked = "Rs.1,234.50 debited from A/c XX4401 on 05-11-26."
        val abroad = "AED 25.00 spent on card XX4401. Avl limit AED 2,400.00"
        val p = pipeline(extractor = RuleStructuralExtractor(bundledWording))
        // It goes to review, or, when the sender counts on no card, keeps its row and loses its event.
        for (countsNowhere in listOf(false, true)) {
            store.raws.clear()
            if (countsNowhere) resolver.thirdParties += "TDWTRB"
            for (text in listOf(unmarked, marked)) p.process(sms.copy(body = text), ParseMode.ON_ARRIVAL)
            assertEquals(1, store.events[idOf("TDWTRB", unmarked)]?.size)
            p.process(sms.copy(body = abroad), ParseMode.ON_ARRIVAL)
            assertTrue(store.events[idOf("TDWTRB", unmarked)].isNullOrEmpty())
            assertEquals(1, store.events[idOf("TDWTRB", marked)]?.size, "a marked figure stays")
        }
        // Later ones have nothing to take back.
        val reads = guarded.size
        p.process(sms.copy(body = "$abroad Ref 7001"), ParseMode.ON_ARRIVAL)
        assertEquals(reads + 1, guarded.size)
    }

    @Test
    fun `the message is stored before the structural extractor runs`() = runTest {
        senderIsLearned()
        structural.throws = true
        val out = pipeline().process(sms, ParseMode.BACKFILL)
        assertTrue(out is ParseOutcome.Queued, "a failing extractor does not lose the message")
        assertEquals(listOf(id), store.pendingInserts)
    }

    @Test
    fun `structural claims the guard rejects are discarded and the model is asked`() = runTest {
        senderIsLearned()
        structural.result = structuralClaims
        llm.availability = LlmAvailability.AVAILABLE
        llm.result = modelClaims
        accept = { it == modelClaims }

        val out = pipeline().process(sms, ParseMode.ON_ARRIVAL) as ParseOutcome.Parsed

        assertEquals(ParsedBy.ON_DEVICE_LLM, out.by)
        assertEquals(listOf(structuralClaims, modelClaims), guarded)
        assertEquals(1, llm.extractCalls)
        assertEquals(999900L, (out.events.single() as dev.thecodepapaya.cardmaxxing.core.model.Spend).amount.value)
        assertNothingSent()
    }

    @Test
    fun `a rejected structural parse is not the model's rejection`() = runTest {
        senderIsLearned()
        structural.result = structuralClaims
        accept = { false }
        llm.availability = LlmAvailability.AVAILABLE
        llm.result = null
        consent.decision = ConsentDecision.ALLOW

        // The model answered with nothing; the backend is down: the reason is the backend, not LLM_GUARD_REJECTED.
        val out = pipeline().process(sms, ParseMode.ON_ARRIVAL) as ParseOutcome.Queued
        assertEquals(ReviewReason.BACKEND_UNAVAILABLE, out.item.reason)
    }

    @Test
    fun `no structural answer goes on to the model and then to consent, as before`() = runTest {
        senderIsLearned()
        structural.result = null
        val out = pipeline().process(sms, ParseMode.ON_ARRIVAL) as ParseOutcome.Queued
        assertEquals(ReviewReason.AWAITING_UPLOAD_CONSENT, out.item.reason)
        assertEquals(1, structural.hints.size)
        assertEquals(1, consent.previews.size)
        assertTrue(backend.requests.isEmpty())
    }

    @Test
    fun `an unknown instrument queues a structural parse for review`() = runTest {
        senderIsLearned()
        structural.result = structuralClaims
        resolver.known = false
        val out = pipeline().process(sms, ParseMode.BACKFILL) as ParseOutcome.Queued
        assertEquals(ReviewReason.INSTRUMENT_UNKNOWN, out.item.reason)
        assertNothingSent()
    }

    @Test
    fun `a message waiting in review is parsed by the extractor on the next run, with nothing sent`() = runTest {
        senderIsLearned()
        llm.availability = LlmAvailability.DOWNLOADABLE
        consent.decision = ConsentDecision.ALLOW
        pipeline().process(sms, ParseMode.BACKFILL)
        assertEquals(ReviewReason.WAITING_FOR_PHONE_MODEL, store.reviews.getValue(id).reason)

        structural.result = structuralClaims
        val out = pipeline().retry(id, ParseMode.BACKFILL) as ParseOutcome.Parsed
        assertEquals(ParsedBy.STRUCTURAL, out.by)
        assertEquals(ReviewResolution.PARSED_BY_NEW_TEMPLATE, store.reviews.getValue(id).resolution)
        assertNothingSent()
    }

    // -------------------------------------------------------------------------------------------- re-parse

    private fun storeTemplate(id: String) {
        val tpl = template(id, TemplateStatus.ACTIVE)
        templates.stored[id] = StoredTemplate(tpl, TemplateLocalState(id, Instant.parse("2026-01-01T00:00:00Z"), null))
    }

    @Test
    fun `on re-parse a template that matches replaces the structural parse`() = runTest {
        senderIsLearned()
        structural.result = structuralClaims
        val p = pipeline()
        p.process(sms, ParseMode.BACKFILL)
        assertEquals(ParsedBy.STRUCTURAL, store.raws.getValue(id).parsedBy)

        storeTemplate("tdw-spend-v1")
        engine.matcher = { mode, _ -> if (mode == TemplateMode.REPARSE) spendExtraction("tdw-spend-v1", 123450, "4401") else null }
        val out = p.reparse(listOf(id)).single() as ParseOutcome.Parsed

        assertEquals(ParsedBy.TEMPLATE, out.by)
        assertEquals("tdw-spend-v1", out.templateId)
        val raw = store.raws.getValue(id)
        assertEquals(ParsedBy.TEMPLATE, raw.parsedBy)
        assertEquals("tdw-spend-v1", raw.templateId)
        assertEquals(1, store.events.getValue(id).size)
        assertEquals(receivedAt, templates.stored.getValue("tdw-spend-v1").state.lastMatchedAt)
        assertEquals("inst-sender:TDWTRB-4401", out.events.single().instrumentId.value, "still the same issuer key")
        assertNothingSent()
    }

    @Test
    fun `a re-parse that matches no template keeps the structural parse and its events`() = runTest {
        senderIsLearned()
        structural.result = structuralClaims
        val p = pipeline()
        p.process(sms, ParseMode.BACKFILL)
        val raw = store.raws.getValue(id)
        val events = store.events.getValue(id)
        val asked = structural.hints.size

        // Even an extractor that would now say nothing, and a model that would say something else, change nothing.
        structural.result = null
        llm.availability = LlmAvailability.AVAILABLE
        llm.result = modelClaims
        assertTrue(pipeline(at = now.plus(Duration.ofDays(2))).reparse(listOf(id)).isEmpty())

        assertEquals(raw, store.raws.getValue(id))
        assertEquals(events, store.events.getValue(id))
        assertNull(store.reviews[id])
        assertEquals(asked, structural.hints.size)
        assertEquals(0, llm.extractCalls)
        assertNothingSent()
    }

    // -------------------------------------------------------------------------------------------- waiting for the model

    @Test
    fun `with no structural answer a backfilled message from a learned sender still waits for the phone's model`() = runTest {
        senderIsLearned()
        llm.availability = LlmAvailability.DOWNLOADABLE
        consent.decision = ConsentDecision.ALLOW
        val out = pipeline().process(sms, ParseMode.BACKFILL) as ParseOutcome.Queued

        assertEquals(ReviewReason.WAITING_FOR_PHONE_MODEL, out.item.reason)
        assertEquals(0, out.item.attempts)
        assertNothingSent()

        // Tried again by a batch while the model is not there: nothing changes and nothing is sent.
        repeat(3) { assertEquals(out.item, (pipeline().retry(id, ParseMode.BACKFILL) as ParseOutcome.Queued).item) }
        assertNothingSent()

        // The phone turns out to have no model: now, and only now, the message is offered, and still not sent.
        llm.availability = LlmAvailability.UNAVAILABLE
        val offered = pipeline().retry(id, ParseMode.ON_ARRIVAL) as ParseOutcome.Queued
        assertEquals(ReviewReason.AWAITING_UPLOAD_CONSENT, offered.item.reason)
        assertNothingSent()
    }

    @Test
    fun `a structural answer the guard rejects leaves the wait for the model as it was`() = runTest {
        senderIsLearned()
        structural.result = structuralClaims
        accept = { false }
        llm.availability = LlmAvailability.AVAILABLE
        llm.throwOnExtract = true
        consent.decision = ConsentDecision.ALLOW

        val first = pipeline().process(sms, ParseMode.ON_ARRIVAL) as ParseOutcome.Queued
        assertEquals(ReviewReason.WAITING_FOR_PHONE_MODEL to 1, first.item.reason to first.item.attempts)
        val second = pipeline().retry(id, ParseMode.BACKFILL) as ParseOutcome.Queued
        assertEquals(ReviewReason.WAITING_FOR_PHONE_MODEL to 2, second.item.reason to second.item.attempts)
        val third = pipeline().retry(id, ParseMode.BACKFILL) as ParseOutcome.Queued
        assertEquals(ReviewReason.AWAITING_UPLOAD_CONSENT, third.item.reason)
        assertNothingSent()
    }

    // -------------------------------------------------------------------------------------------- what leaves the phone

    @Test
    fun `a learned sender's message is sent only after consent, and only the scrubbed text, the key and the type`() = runTest {
        senderIsLearned()
        // Not allowed: asked, nothing sent.
        consent.decision = ConsentDecision.ASK_LATER
        pipeline().process(sms, ParseMode.ON_ARRIVAL)
        assertEquals(1, consent.previews.size)
        assertTrue(backend.requests.isEmpty())

        consent.decision = ConsentDecision.DENY
        val other = sms.copy(body = "$body Ref 7002")
        pipeline().process(other, ParseMode.ON_ARRIVAL)
        assertEquals(2, consent.previews.size)
        assertTrue(backend.requests.isEmpty())

        // Allowed: one request, for the message that was asked about.
        consent.decision = ConsentDecision.ALLOW
        backend.answer = { TemplateBackendResult.Success(template("gen-tdw-1")) }
        engine.tester = { _, _ -> spendExtraction("gen-tdw-1", 123450, "4401") }
        val out = pipeline().retry(id, ParseMode.ON_ARRIVAL) as ParseOutcome.Parsed

        assertEquals(ParsedBy.BACKEND_TEMPLATE, out.by)
        assertEquals(3, consent.previews.size)
        val request = backend.requests.single()
        assertEquals("TDWTRB", request.senderKey)
        assertEquals(EventType.SPEND, request.detectedType)
        assertEquals(consent.previews.last().scrubbedText, request.scrubbedText)
        for (secret in listOf("1,234.50", "4401", "ACME STORE", "21-12-26", "AD-TDWTRB-S", "sender:")) {
            assertTrue(secret !in request.scrubbedText, secret)
        }
    }

    @Test
    fun `no path sends anything without asking for consent first`() = runTest {
        senderIsLearned()
        consent.decision = ConsentDecision.ALLOW
        backend.answer = { TemplateBackendResult.Success(template("gen-tdw-1")) }
        engine.tester = { _, _ -> spendExtraction("gen-tdw-1", 123450, "4401") }
        var n = 0

        suspend fun check(what: String, header: String = "AD-TDWTRB-S", mode: ParseMode = ParseMode.ON_ARRIVAL, arrange: () -> Unit) {
            // A fresh state for every path, the same collaborators.
            gate.fromLearned = { true }
            likelyEvent = true
            structural.result = null
            accept = { true }
            llm.availability = LlmAvailability.UNAVAILABLE
            llm.result = null
            engine.matcher = { _, _ -> null }
            resolver.known = true
            arrange()
            val text = "$body Ref 80${n++}"
            val asked = consent.previews.size
            val sent = backend.requests.size
            pipeline().process(IncomingSms(header, text, receivedAt), mode)
            pipeline().reparse(listOf(idOf("TDWTRB", text)))
            assertEquals(asked, consent.previews.size, "$what: consent was not asked")
            assertEquals(sent, backend.requests.size, "$what: nothing was sent")
        }

        check("body test refuses") { gate.fromLearned = { false } }
        check("personal number", header = "+919000000001") {}
        check("promotional header", header = "VM-TDWTRB-P") {}
        check("not an event") { likelyEvent = false }
        check("template match") { engine.matcher = { _, _ -> spendExtraction("tdw-spend-v1", 123450, "4401") } }
        check("structural parse") { structural.result = structuralClaims }
        check("structural parse, backfill", mode = ParseMode.BACKFILL) { structural.result = structuralClaims }
        check("structural parse, card unknown") {
            structural.result = structuralClaims
            resolver.known = false
        }
        check("model parse") {
            llm.availability = LlmAvailability.AVAILABLE
            llm.result = modelClaims
        }
        check("waiting for the model") { llm.availability = LlmAvailability.DOWNLOADABLE }
        check("waiting for the model, structural rejected", mode = ParseMode.BACKFILL) {
            structural.result = structuralClaims
            accept = { false }
            llm.availability = LlmAvailability.DOWNLOADABLE
        }

        // The one path that sends: it asked first, once, and sent once.
        structural.result = null
        llm.availability = LlmAvailability.UNAVAILABLE
        val asked = consent.previews.size
        pipeline().process(sms, ParseMode.ON_ARRIVAL)
        assertEquals(asked + 1, consent.previews.size)
        assertEquals(1, backend.requests.size)
    }

    @Test
    fun `a sender of the bank-sender list is read from its first message, under its bank, and asks before sending`() = runTest {
        structural.result = structuralClaims
        gate.admits = { false }
        val p = pipeline(filter = DirectorySenderFilter(bankIssuers = mapOf("TDWTRB" to "tidewater-bank")))
        val out = p.process(sms, ParseMode.ON_ARRIVAL) as ParseOutcome.Parsed
        assertEquals("inst-tidewater-bank-4401", out.events.single().instrumentId.value)
        assertTrue(gate.seen.isEmpty(), "the gate for unknown senders is not asked")
        assertEquals(1, gate.seenFromLearned.size, "a bank writes about more than cards, so each message is tested")
        assertTrue(learned.calls.isEmpty())
        assertNothingSent()

        // What the detector says is no event is not kept: a bank's code or offer founds nothing.
        likelyEvent = false
        assertEquals(ParseOutcome.Ignored(IgnoreReason.NOT_AN_EVENT), p.process(sms.copy(body = "$body again"), ParseMode.ON_ARRIVAL))
        assertEquals(1, store.raws.size)

        // Nor is what the test refuses, whatever the detector makes of it.
        likelyEvent = true
        structural.result = null
        gate.fromLearned = { false }
        assertEquals(ParseOutcome.Ignored(IgnoreReason.NOT_AN_EVENT), p.process(sms.copy(body = "$body your loan"), ParseMode.ON_ARRIVAL))
        assertEquals(1, store.raws.size)
        gate.fromLearned = { true }

        // What nothing can read waits for the user's yes, exactly as a listed sender's does.
        for (header in listOf("AD-TDWTRB-S", "AD-NWBANK-S")) {
            val q = pipeline(filter = DirectorySenderFilter(listed = mapOf("NWBANK" to "northwind-bank"), bankIssuers = mapOf("TDWTRB" to "tidewater-bank")))
            val queued = q.process(sms.copy(senderHeader = header, body = "$body unread"), ParseMode.BACKFILL) as ParseOutcome.Queued
            assertEquals(ReviewReason.AWAITING_UPLOAD_CONSENT, queued.item.reason, header)
        }
        assertTrue(backend.requests.isEmpty())
    }
}
