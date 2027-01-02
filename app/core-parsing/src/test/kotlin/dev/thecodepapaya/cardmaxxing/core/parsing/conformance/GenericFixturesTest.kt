package dev.thecodepapaya.cardmaxxing.core.parsing.conformance

import dev.thecodepapaya.cardmaxxing.core.model.Event
import dev.thecodepapaya.cardmaxxing.core.model.EventType
import dev.thecodepapaya.cardmaxxing.core.model.FundingSource
import dev.thecodepapaya.cardmaxxing.core.model.Instrument
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentId
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentKind
import dev.thecodepapaya.cardmaxxing.core.model.MoneyEvent
import dev.thecodepapaya.cardmaxxing.core.model.ParseStatus
import dev.thecodepapaya.cardmaxxing.core.model.ParsedBy
import dev.thecodepapaya.cardmaxxing.core.model.PaymentReceived
import dev.thecodepapaya.cardmaxxing.core.model.Rail
import dev.thecodepapaya.cardmaxxing.core.model.RawSms
import dev.thecodepapaya.cardmaxxing.core.model.RawSmsId
import dev.thecodepapaya.cardmaxxing.core.model.Refund
import dev.thecodepapaya.cardmaxxing.core.model.Spend
import dev.thecodepapaya.cardmaxxing.core.model.TemplateLocalState
import dev.thecodepapaya.cardmaxxing.core.model.serialization.CoreJson
import dev.thecodepapaya.cardmaxxing.core.model.template.FieldSpec
import dev.thecodepapaya.cardmaxxing.core.model.template.SmsTemplate
import dev.thecodepapaya.cardmaxxing.core.model.template.TemplateOriginKind
import dev.thecodepapaya.cardmaxxing.core.model.template.TemplateStatus
import dev.thecodepapaya.cardmaxxing.core.parsing.bundledScrubRules
import dev.thecodepapaya.cardmaxxing.core.parsing.bundledWording
import dev.thecodepapaya.cardmaxxing.core.parsing.detect.DirectorySenderFilter
import dev.thecodepapaya.cardmaxxing.core.parsing.detect.HeaderClasses
import dev.thecodepapaya.cardmaxxing.core.parsing.detect.KeywordEventDetector
import dev.thecodepapaya.cardmaxxing.core.parsing.detect.Lexicon
import dev.thecodepapaya.cardmaxxing.core.parsing.detect.SenderKeys
import dev.thecodepapaya.cardmaxxing.core.parsing.detect.StructuralAdmissionGate
import dev.thecodepapaya.cardmaxxing.core.parsing.pipeline.DefaultEventFactory
import dev.thecodepapaya.cardmaxxing.core.parsing.pipeline.DefaultParsePipeline
import dev.thecodepapaya.cardmaxxing.core.parsing.pipeline.FakeBackend
import dev.thecodepapaya.cardmaxxing.core.parsing.pipeline.FakeConsent
import dev.thecodepapaya.cardmaxxing.core.parsing.pipeline.FakeLearnedSenders
import dev.thecodepapaya.cardmaxxing.core.parsing.pipeline.FakeRawStore
import dev.thecodepapaya.cardmaxxing.core.parsing.pipeline.FakeTemplateRepository
import dev.thecodepapaya.cardmaxxing.core.parsing.pipeline.RawSmsIds
import dev.thecodepapaya.cardmaxxing.core.parsing.scrub.RuleScrubber
import dev.thecodepapaya.cardmaxxing.core.parsing.structural.RuleStructuralExtractor
import dev.thecodepapaya.cardmaxxing.core.parsing.template.DefaultTemplateEngine
import dev.thecodepapaya.cardmaxxing.core.parsing.template.FieldConversion
import dev.thecodepapaya.cardmaxxing.core.parsing.template.LiteralExtractionGuard
import dev.thecodepapaya.cardmaxxing.core.parsing.template.TemplateFixtures
import dev.thecodepapaya.cardmaxxing.core.ports.AdmissionGate
import dev.thecodepapaya.cardmaxxing.core.ports.ConsentDecision
import dev.thecodepapaya.cardmaxxing.core.ports.Detection
import dev.thecodepapaya.cardmaxxing.core.ports.EndingProof
import dev.thecodepapaya.cardmaxxing.core.ports.EventDetector
import dev.thecodepapaya.cardmaxxing.core.ports.FieldExtraction
import dev.thecodepapaya.cardmaxxing.core.ports.IgnoreReason
import dev.thecodepapaya.cardmaxxing.core.ports.IncomingSms
import dev.thecodepapaya.cardmaxxing.core.ports.InstrumentResolver
import dev.thecodepapaya.cardmaxxing.core.ports.MerchantNormaliser
import dev.thecodepapaya.cardmaxxing.core.ports.ParseMode
import dev.thecodepapaya.cardmaxxing.core.ports.ParseOutcome
import dev.thecodepapaya.cardmaxxing.core.ports.SenderHeader
import dev.thecodepapaya.cardmaxxing.core.ports.SenderVerdict
import dev.thecodepapaya.cardmaxxing.core.ports.StoredTemplate
import dev.thecodepapaya.cardmaxxing.core.ports.instrumentKindOf
import java.io.File
import java.time.Clock
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test

/**
 * The generated matrix in docs/specs/fixtures/generic (phone-data-model.md 8.5, 8.6 "Conformance"; the fixtures'
 * README gives the semantics) through the phone's own code, stage by stage and then as one pipeline: header parsing,
 * the sender directory, the admission gate, the event detector, and what the parse pipeline stores. The extractor's
 * exact answers are [dev.thecodepapaya.cardmaxxing.core.parsing.structural.StructuralGenericFixturesTest]'s; here
 * the rest of each case's `expected` block is checked, and the four properties of 8.6 through the whole pipeline.
 *
 * Everything real: [DirectorySenderFilter], [StructuralAdmissionGate], [KeywordEventDetector],
 * [DefaultTemplateEngine], [RuleStructuralExtractor], [LiteralExtractionGuard], [RuleScrubber],
 * [DefaultEventFactory] and [DefaultParsePipeline]. Only the stores are in memory. No model, and the backend is never
 * allowed (consent says "ask later"), so a test also proves nothing was sent.
 */
class GenericFixturesTest {

    private class Case(
        val id: String,
        val group: String,
        val header: String,
        val directory: String,
        val receivedAt: Instant,
        val body: String,
        val expectedHeader: SenderHeader?,
        val verdict: String,
        val admitted: Boolean?,
        val likelyEvent: Boolean,
        val stored: Boolean,
        val structural: JsonObject?,
    )

    private val cases: List<Case> by lazy {
        val dir = File(TemplateFixtures.fixturesRoot, "generic")
        assumeTrue(dir.isDirectory, "docs/specs/fixtures/generic is not there")
        dir.listFiles { f -> f.name.endsWith(".json") }!!.sortedBy { it.name }.flatMap { file ->
            val root = CoreJson.parseToJsonElement(file.readText()).jsonObject
            assertEquals("1", root["fixture_format"]!!.jsonPrimitive.content, file.name)
            val generator = root["generator"]!!.jsonObject
            assertEquals("20261225", generator["seed"]!!.jsonPrimitive.content, file.name)
            root["cases"]!!.jsonArray.map { e ->
                val c = e.jsonObject
                val x = c["expected"]!!.jsonObject
                fun nullable(key: String) = x[key].takeIf { it != null && it !is JsonNull }
                Case(
                    id = c["id"]!!.jsonPrimitive.content,
                    group = root["group"]!!.jsonPrimitive.content,
                    header = c["header"]!!.jsonPrimitive.content,
                    directory = c["directory"]!!.jsonPrimitive.content,
                    receivedAt = OffsetDateTime.parse(c["received_at"]!!.jsonPrimitive.content).toInstant(),
                    body = c["body"]!!.jsonPrimitive.content,
                    expectedHeader = nullable("header")?.jsonObject?.let { h ->
                        SenderHeader(
                            h["key"]!!.jsonPrimitive.content,
                            h["category"].takeIf { it != null && it !is JsonNull }?.jsonPrimitive?.content?.single(),
                        )
                    },
                    verdict = x["verdict"]!!.jsonPrimitive.content,
                    admitted = nullable("admitted")?.jsonPrimitive?.content?.toBooleanStrict(),
                    likelyEvent = x["likely_event"]!!.jsonPrimitive.content.toBooleanStrict(),
                    stored = x["stored"]!!.jsonPrimitive.content.toBooleanStrict(),
                    structural = nullable("structural")?.jsonObject,
                )
            }
        }
    }

    // ------------------------------------------------------------------------------------------ the phone's parts

    private val engine = DefaultTemplateEngine()
    private val gate = StructuralAdmissionGate(bundledWording)
    private val detector = KeywordEventDetector(bundledWording)
    private val now: Instant = Instant.parse("2027-03-01T00:00:00Z")

    /**
     * Where the fixture says the phone holds the case's key (README, "Format"). An unknown word fails the test.
     *
     * No directory holds the header list (8.5): the matrix is about wordings and header forms, its headers are
     * invented, and a list of half a million real headers has some of them (`NWB` is a real business's). What the
     * list does is in DirectorySenderFilterTest and AnySenderPipelineTest.
     */
    private fun directory(standing: String, key: String?, learned: Set<String> = emptySet()): DirectorySenderFilter {
        val list: HeaderClasses? = null
        if (key == null) return DirectorySenderFilter(learnedKeys = learned, headerClasses = list)
        return when (standing) {
            "listed" -> DirectorySenderFilter(listed = mapOf(key to ISSUER), learnedKeys = learned, headerClasses = list)
            "template" -> DirectorySenderFilter(templateKeys = setOf(key), learnedKeys = learned, headerClasses = list)
            "learned" -> DirectorySenderFilter(learnedKeys = learned + key, headerClasses = list)
            "none" -> DirectorySenderFilter(learnedKeys = learned, headerClasses = list)
            else -> error("unknown directory '$standing'")
        }
    }

    private fun verdictName(v: SenderVerdict): String = when (v) {
        is SenderVerdict.Known -> "known"
        is SenderVerdict.Unknown -> "unknown"
        is SenderVerdict.Rejected -> when (v.reason) {
            IgnoreReason.UNREGISTERED_SENDER -> "rejected_unregistered"
            IgnoreReason.PROMOTIONAL_SENDER -> "rejected_promotional"
            else -> "rejected_${v.reason}"
        }
    }

    /** A stored template that names [key] and can match no message: it puts the key in the directory and nothing else. */
    private fun namingTemplate(key: String) = StoredTemplate(
        SmsTemplate(
            formatVersion = 1,
            id = "names-${key.lowercase()}",
            version = 1,
            senders = listOf(key),
            eventType = EventType.SPEND,
            rail = Rail.CARD,
            fundingSource = FundingSource.CREDIT_CARD,
            pattern = "^ZZ never sent (?<amt>[0-9]+) (?<card>[0-9]{4})$",
            fields = mapOf("amount" to FieldSpec("amt"), "card_last4" to FieldSpec("card")),
            priority = 100,
            status = TemplateStatus.ACTIVE,
            origin = TemplateOriginKind.CURATED,
        ),
        TemplateLocalState("names-${key.lowercase()}", Instant.parse("2026-01-01T00:00:00Z"), null),
    )

    /** Gives every message a card of its own digits and kind, and records what it was asked. */
    private class RecordingResolver : InstrumentResolver {
        val asked = mutableListOf<Pair<String, FieldExtraction>>()
        override suspend fun wallet(providerId: String, providerName: String, seenAt: Instant, from: RawSmsId): Instrument = error("no fixture is a wallet's")
        override suspend fun resolve(issuerId: String, extraction: FieldExtraction, seenAt: Instant, from: RawSmsId, proof: EndingProof): Instrument {
            asked += issuerId to extraction
            val kind = instrumentKindOf(extraction.fundingSource, extraction.fields) ?: InstrumentKind.CREDIT_CARD
            val digits = extraction.fields.cardLast4 ?: extraction.fields.accountSuffix ?: "0000"
            return Instrument(InstrumentId("$issuerId|$kind|$digits"), kind, issuerId, digits, null, null, seenAt, from, null, null, false)
        }
    }

    private class CountingGate(private val real: AdmissionGate) : AdmissionGate {
        val shown = mutableListOf<String>()
        val shownFromLearned = mutableListOf<String>()
        override fun admits(canonicalText: String): Boolean {
            shown += canonicalText
            return real.admits(canonicalText)
        }

        override fun admitsFromLearned(canonicalText: String): Boolean {
            shownFromLearned += canonicalText
            return real.admitsFromLearned(canonicalText)
        }
    }

    private class CountingDetector(private val real: EventDetector) : EventDetector {
        val shown = mutableListOf<String>()
        override fun detect(senderKey: String, canonicalText: String): Detection {
            shown += canonicalText
            return real.detect(senderKey, canonicalText)
        }
    }

    /** One phone: the real pipeline over in-memory stores, with the directory the case asks for. */
    private inner class Phone(standing: String, key: String?) {
        val store = FakeRawStore()

        /**
         * README: a sender in no directory has another message that passes the gate stored, already read, so the case's
         * own message confirms it (8.5, "Confirming a new sender").
         */
        private val prior: RawSms? = if (standing != "none" || key == null) null else {
            val at = Instant.parse("2026-01-02T00:00:00Z")
            RawSms(
                RawSmsIds.of(key, at, CONFIRMING), key, key, at, CONFIRMING, ParseStatus.PARSED, ParsedBy.STRUCTURAL, null, null, null,
            ).also { store.raws[it.id] = it }
        }

        /** The messages the test sent that are stored. */
        val kept: List<RawSms> get() = store.raws.values.filter { it.id != prior?.id }
        val learned = FakeLearnedSenders()
        val resolver = RecordingResolver()
        val backend = FakeBackend()
        val consent = FakeConsent(ConsentDecision.ASK_LATER)
        val gateSeen = CountingGate(gate)
        val detectorSeen = CountingDetector(detector)
        val templates = FakeTemplateRepository(if (standing == "template" && key != null) listOf(namingTemplate(key)) else emptyList())
        val pipeline = DefaultParsePipeline(
            scrubRules = { bundledScrubRules }, wording = { bundledWording },
            senderFilter = directory(standing, key),
            templateEngine = engine,
            templateRepository = templates,
            detector = detectorSeen,
            llm = null,
            guard = LiteralExtractionGuard(bundledWording.lexicon),
            scrubber = RuleScrubber(),
            consent = consent,
            backend = backend,
            instrumentResolver = resolver,
            eventFactory = DefaultEventFactory({ bundledWording }) { NO_CATEGORIES },
            store = store,
            clock = Clock.fixed(now, ZoneOffset.UTC),
            admissionGate = gateSeen,
            learnedSenders = learned,
            structural = RuleStructuralExtractor(bundledWording),
        )

        fun receive(header: String, body: String, at: Instant, mode: ParseMode = ParseMode.ON_ARRIVAL): ParseOutcome =
            runBlocking { pipeline.process(IncomingSms(header, body, at), mode) }

        val events: List<Event> get() = store.events.values.flatten()

        /** Nothing of the message is on the phone, and nothing left it. */
        fun keptNothing(): Boolean =
            kept.isEmpty() && store.reviews.isEmpty() && store.events.isEmpty() && store.pendingInserts.isEmpty() &&
                resolver.asked.isEmpty() && backend.requests.isEmpty() && consent.previews.isEmpty()
    }

    private fun Case.phone(standing: String = directory) = Phone(standing, expectedHeader?.key)

    private fun failures(wrong: List<String>, of: Int, what: String) {
        assertEquals(emptyList<String>(), wrong, "${wrong.size} of $of cases: $what")
    }

    // ------------------------------------------------------------------------------------------ the expected block

    @Test
    fun `the matrix is the one G1 generated`() {
        assertTrue(cases.size >= 880, "${cases.size} cases")
        assertEquals(
            setOf("amounts", "bank-alerts", "bills", "declined-types", "endings", "footers", "headers", "negatives", "no-currency-mark", "other-currencies", "other-side", "transactions", "unanswerable"),
            cases.map { it.group }.toSet(),
        )
        assertEquals(cases.size, cases.map { it.id }.toSet().size, "ids are unique")
        assertTrue(cases.all { it.directory in setOf("listed", "template", "learned", "none") })
    }

    @Test
    fun `header - every header parses to the expected key and category`() {
        val wrong = cases.mapNotNull { c ->
            val got = SenderKeys.parse(c.header)
            val viaFilter = DirectorySenderFilter().parse(c.header)
            if (got == c.expectedHeader && viaFilter == c.expectedHeader) null else "${c.id}: '${c.header}' want ${c.expectedHeader} got $got"
        }
        failures(wrong, cases.size, "header")
    }

    @Test
    fun `verdict - the directory classifies every header as expected, from the header alone`() {
        val wrong = cases.mapNotNull { c ->
            val got = directory(c.directory, c.expectedHeader?.key).classify(c.header)
            val name = verdictName(got)
            val detail = when (got) {
                // A listed key takes the catalog's issuer; a template or learned key gets a local one (8.5).
                is SenderVerdict.Known ->
                    got.key == c.expectedHeader?.key && got.issuerKey == (if (c.directory == "listed") ISSUER else "sender:${got.key}")
                is SenderVerdict.Unknown -> got.key == c.expectedHeader?.key && got.category == c.expectedHeader?.category
                is SenderVerdict.Rejected -> true
            }
            if (name == c.verdict && detail) null else "${c.id}: '${c.header}' in ${c.directory}: want ${c.verdict} got $got"
        }
        failures(wrong, cases.size, "verdict")
    }

    @Test
    fun `admitted - the gate answers as expected for every unknown sender`() {
        val asked = cases.filter { it.verdict == "unknown" }
        assertTrue(asked.size > 250, "only ${asked.size} cases reach the gate")
        assertTrue(cases.filter { it.verdict != "unknown" }.all { it.admitted == null }, "the gate is asked for unknown senders only")
        val wrong = asked.mapNotNull { c ->
            val got = gate.admits(engine.canonicalText(c.body))
            if (got == c.admitted) null else "${c.id}: want ${c.admitted} got $got\n  body: ${c.body}"
        }
        failures(wrong, asked.size, "admitted")
    }

    @Test
    fun `likely_event - the detector answers as expected wherever it is reached`() {
        val wrong = cases.mapNotNull { c ->
            val tested = c.directory != "learned" || gate.admitsFromLearned(engine.canonicalText(c.body))
            val reached = c.verdict == "known" && tested || (c.verdict == "unknown" && c.admitted == true)
            val got = reached && detector.detect(c.expectedHeader!!.key, engine.canonicalText(c.body)).likelyEvent
            if (got == c.likelyEvent) null else "${c.id}: want ${c.likelyEvent} got $got (reached=$reached)\n  body: ${c.body}"
        }
        failures(wrong, cases.size, "likely_event")
        assertTrue(cases.all { it.stored == it.likelyEvent }, "no case has a template, so stored equals likely_event (README)")
    }

    @Test
    fun `stored - the pipeline stores exactly the expected messages and says why it dropped the rest`() {
        val wrong = cases.mapNotNull { c ->
            val phone = c.phone()
            val out = phone.receive(c.header, c.body, c.receivedAt)
            val problems = buildList {
                if (phone.kept.isNotEmpty() != c.stored) add("stored=${phone.kept.isNotEmpty()}")
                val learns = c.verdict == "unknown" && c.admitted == true
                if (phone.learned.known != (if (learns) setOf(c.expectedHeader!!.key) else emptySet())) add("learned=${phone.learned.known}")
                if (phone.backend.requests.isNotEmpty()) add("uploaded")
                if (c.stored) {
                    val raw = phone.kept.single()
                    if (raw.senderKey != c.expectedHeader!!.key || raw.body != c.body || raw.senderHeader != c.header) add("stored another message")
                    when {
                        c.structural != null && (out !is ParseOutcome.Parsed || out.by != ParsedBy.STRUCTURAL || out.templateId != null) -> add("not a structural parse: $out")
                        c.structural != null && raw.status != ParseStatus.PARSED -> add("status ${raw.status}")
                        c.structural == null && out !is ParseOutcome.Queued -> add("not queued: $out")
                        c.structural == null && (phone.events.isNotEmpty() || phone.store.reviews.size != 1) -> add("an event from a message nothing could read")
                    }
                } else {
                    val want = when {
                        c.verdict == "rejected_promotional" -> IgnoreReason.PROMOTIONAL_SENDER
                        c.verdict == "rejected_unregistered" || c.verdict == "unknown" && c.admitted == false -> IgnoreReason.UNREGISTERED_SENDER
                        else -> IgnoreReason.NOT_AN_EVENT
                    }
                    if (out != ParseOutcome.Ignored(want)) add("want Ignored($want) got $out")
                    if (!phone.keptNothing()) add("something was kept")
                }
                // A rejected header decides alone: neither the gate nor the detector is shown the text.
                if (c.verdict.startsWith("rejected") && (phone.gateSeen.shown.isNotEmpty() || phone.detectorSeen.shown.isNotEmpty())) add("the body of a rejected sender was read")
                if (c.verdict == "known" && phone.gateSeen.shown.isNotEmpty()) add("the gate was asked about a known sender")
            }
            if (problems.isEmpty()) null else "${c.id} [${c.directory}/${c.verdict}]: $problems\n  body: ${c.body}"
        }
        println("generic fixtures through the pipeline: ${cases.size - wrong.size} of ${cases.size} cases agree; ${cases.count { it.stored }} stored")
        failures(wrong, cases.size, "stored")
    }

    @Test
    fun `stored - the event of a structural parse carries the expected type, amount and digits`() {
        val parsed = cases.filter { it.stored && it.structural != null }
        assertTrue(parsed.size > 400, "only ${parsed.size} structural cases")
        val wrong = parsed.mapNotNull { c ->
            val phone = c.phone()
            phone.receive(c.header, c.body, c.receivedAt)
            val want = c.structural!!
            val fields = want["fields"]!!.jsonObject
            val (issuer, got) = phone.resolver.asked.singleOrNull() ?: return@mapNotNull "${c.id}: the resolver was not asked once"
            val problems = buildList {
                if (got.eventType.name.lowercase() != want["event_type"]!!.jsonPrimitive.content) add("type ${got.eventType}")
                if (got.fundingSource.name.lowercase() != want["funding_source"]!!.jsonPrimitive.content) add("funding ${got.fundingSource}")
                if (got.fields.amount?.value?.toString() != fields["amount"]?.jsonPrimitive?.content) add("amount ${got.fields.amount}")
                if (got.fields.cardLast4 != fields["card_last4"]?.jsonPrimitive?.content) add("card ${got.fields.cardLast4}")
                if (got.fields.accountSuffix != fields["account_suffix"]?.jsonPrimitive?.content) add("account ${got.fields.accountSuffix}")
                if (issuer != (if (c.directory == "listed") ISSUER else "sender:${c.expectedHeader!!.key}")) add("issuer $issuer")
                val event = phone.events.singleOrNull()
                if (event == null) add("${phone.events.size} events") else {
                    val kind = event::class.simpleName!!.replace(Regex("(?<=[a-z])(?=[A-Z])"), "_").lowercase()
                    if (kind != want["event_type"]!!.jsonPrimitive.content) add("event type $kind")
                    val amount = when (event) {
                        is Spend -> event.amount
                        is Refund -> event.amount
                        is PaymentReceived -> event.amount
                        else -> null
                    }
                    // 8.8: an amount in another currency adds no rupees; the event keeps it in `foreign`.
                    val foreign = (event as? MoneyEvent)?.foreign?.takeIf { it.rupees == null }
                    val figure = foreign?.hundredths ?: amount?.value
                    if (amount != null && figure.toString() != fields["amount"]?.jsonPrimitive?.content) add("event amount $amount, $foreign")
                    if (foreign?.currency != fields["currency"]?.jsonPrimitive?.content) add("event currency ${foreign?.currency}")
                    if (foreign != null && amount?.value != 0L) add("rupees $amount for an amount in ${foreign.currency}")
                }
            }
            if (problems.isEmpty()) null else "${c.id}: $problems\n  body: ${c.body}"
        }
        failures(wrong, parsed.size, "event")
    }

    // ------------------------------------------------------------------------------------------ the four properties

    /** Every digit-isolated run of digits (with `,` and `.` inside a number) in [text], a bare `.50` as `0.50`. */
    private fun numbers(text: String): List<String> {
        val shown = text.replace(Regex(" (?=[.][0-9]{2}(?![0-9]))"), " 0")
        return Regex("[0-9][0-9,.]*[0-9]|[0-9]").findAll(shown)
            .filter { FieldConversion.isDigitIsolated(shown, it.range.first, it.range.last + 1) }
            .map { it.value }.toList()
    }

    @Test
    fun `property 1 - every amount and tail the pipeline stored is a literal, digit-isolated part of the message`() {
        var checked = 0
        val wrong = cases.filter { it.stored }.flatMap { c ->
            val phone = c.phone()
            phone.receive(c.header, c.body, c.receivedAt)
            val text = engine.canonicalText(c.body)
            val printed = numbers(text)
            val paise = printed.mapNotNull { FieldConversion.amount(it) }.toSet()
            val abroad = bundledWording.lexicon.foreignMoney(Lexicon.fold(text)).map { it.currency to it.hundredths }
            phone.resolver.asked.flatMap { (_, x) ->
                checked++
                val f = x.fields
                buildList {
                    for ((name, v) in listOf("amount" to f.amount, "available_balance" to f.availableBalance, "available_limit" to f.availableLimit,
                        "total_outstanding" to f.totalOutstanding, "total_due" to f.totalDue, "minimum_due" to f.minimumDue)) {
                        val literal = if (name == "amount" && f.currency != null && f.currency != "INR") (f.currency to v?.value) in abroad else v?.value in paise
                        if (v != null && !literal) add("${c.id}: $name ${v.value} is not a number printed in: ${c.body}")
                    }
                    for ((name, v) in listOf("card_last4" to f.cardLast4, "account_suffix" to f.accountSuffix)) {
                        if (v != null && printed.none { it.all(Char::isDigit) && it.endsWith(v) }) add("${c.id}: $name $v is not the end of a digit run in: ${c.body}")
                    }
                }
            }
        }
        assertTrue(checked > 400, "only $checked parses checked")
        assertEquals(emptyList<String>(), wrong)
    }

    @Test
    fun `property 2 - a P message is never stored, whatever it says and wherever its key is known`() {
        var sent = 0
        val wrong = cases.filter { it.expectedHeader != null && SenderKeys.isBusinessKey(it.expectedHeader.key) }.flatMap { c ->
            val key = c.expectedHeader!!.key
            listOf("listed", "template", "learned", "none").flatMap { standing ->
                listOf("$key-P", "AD-$key-P", "vm-${key.lowercase()}-p").mapNotNull { header ->
                    val phone = Phone(standing, key)
                    val out = phone.receive(header, c.body, c.receivedAt)
                    sent++
                    val unread = phone.gateSeen.shown.isEmpty() && phone.detectorSeen.shown.isEmpty()
                    if (out == ParseOutcome.Ignored(IgnoreReason.PROMOTIONAL_SENDER) && phone.keptNothing() && unread && phone.learned.known.isEmpty()) null
                    else "${c.id} as '$header' ($standing): $out"
                }
            }
        }
        assertTrue(sent > 7000, "only $sent messages sent")
        assertEquals(emptyList<String>(), wrong)
    }

    @Test
    fun `property 3 - a negative never yields an event, in any mode and wherever its key is known`() {
        val negatives = cases.filter { it.group == "negatives" }
        assertEquals(148, negatives.size)
        val wrong = negatives.flatMap { c ->
            // "Not you? Call 90000 00001" refuses a sender nobody knows; a bank already known may write it.
            val standings = if (c.callsToAction()) listOf("none") else listOf("listed", "template", "learned", "none")
            standings.flatMap { standing ->
                listOf(ParseMode.ON_ARRIVAL, ParseMode.BACKFILL).mapNotNull { mode ->
                    val phone = Phone(standing, c.expectedHeader?.key)
                    val out = phone.receive(c.header, c.body, c.receivedAt, mode)
                    val quiet = out !is ParseOutcome.Parsed && phone.events.isEmpty() && phone.resolver.asked.isEmpty() && phone.backend.requests.isEmpty()
                    // In the directory the case names, it is not stored either.
                    val dropped = standing != c.directory || (out is ParseOutcome.Ignored && phone.keptNothing())
                    if (quiet && dropped) null else "${c.id} ($standing, $mode): $out\n  body: ${c.body}"
                }
            }
        }
        failures(wrong, negatives.size * 8, "negative")
    }

    private fun Case.callsToAction() = id.contains("call-a-mobile") || id.contains("follow-a-link")

    /** Every way an operator may write the header of [key] that is neither promotional nor a government notice. */
    private fun headerVariants(key: String): List<String> {
        val hyphenated = if (key.length >= 6) key.substring(0, 3) + "-" + key.substring(3) else null
        return buildList {
            for (prefix in listOf("", "AD-", "JM-", "X9-")) {
                for (body in listOfNotNull(key, hyphenated)) {
                    // "NWB-ANK" with no operator prefix would lose a two-character start to rule 2 of 5.1; keys here have 3 before the hyphen.
                    for (suffix in listOf("", "-S", "-T", "-X", "-A", "-Z")) {
                        add(prefix + body + suffix)
                        add((prefix + body + suffix).lowercase())
                    }
                }
            }
            add("  AD-$key-S ")
        }.filter { SenderKeys.parse(it)?.key == key }
    }

    /** What a phone ends with, without the header as it was written. */
    private fun result(phone: Phone, out: ParseOutcome): String {
        val raws = phone.kept.map { it.copy(senderHeader = "") }
        return "$out | $raws | ${phone.store.events} | ${phone.store.reviews} | ${phone.learned.known} | ${phone.resolver.asked}"
    }

    @Test
    fun `property 4 - the same text under any header variant of one key gives the same result`() {
        val business = cases.filter { it.expectedHeader != null && SenderKeys.isBusinessKey(it.expectedHeader.key) && it.expectedHeader.category !in setOf('P', 'G') }
        assertTrue(business.size > 600, "only ${business.size} cases")
        var sent = 0
        val wrong = business.mapNotNull { c ->
            val key = c.expectedHeader!!.key
            val reference = c.phone().let { result(it, it.receive(c.header, c.body, c.receivedAt)) }
            val variants = headerVariants(key)
            check(variants.size >= 20) { "too few variants of $key" }
            val different = variants.filter { header ->
                sent++
                val phone = c.phone()
                result(phone, phone.receive(header, c.body, c.receivedAt)) != reference
            }
            if (different.isEmpty()) null else "${c.id}: '${c.header}' differs from $different"
        }
        assertTrue(sent > 12_000, "only $sent messages sent")
        failures(wrong, business.size, "header variants")
    }

    @Test
    fun `a learned sender is known from its next message, so its bills are kept too`() {
        // 8.5: bills from a sender in no directory are not admitted (bills.json, directory none) until a transaction
        // has taught the phone the sender. Every such bill, after every admitted transaction of the same key.
        val bills = cases.filter { it.group == "bills" && it.directory == "none" }
        val teachers = cases.filter { it.group == "transactions" && it.directory == "none" && it.admitted == true }
        assertTrue(bills.isNotEmpty() && teachers.isNotEmpty())
        val wrong = bills.mapNotNull { bill ->
            val key = bill.expectedHeader!!.key
            val teacher = teachers.firstOrNull { it.expectedHeader!!.key == key } ?: teachers.first()
            val first = Phone("none", key)
            if (first.receive(bill.header, bill.body, bill.receivedAt) != ParseOutcome.Ignored(IgnoreReason.UNREGISTERED_SENDER)) return@mapNotNull "${bill.id}: admitted with nothing learned"
            first.receive("AD-$key-S", teacher.body, teacher.receivedAt)
            if (first.learned.known != setOf(key)) return@mapNotNull "${bill.id}: ${teacher.id} did not teach $key"
            // The directory is rebuilt with what was learned (immutable, 8.5), then the bill arrives again.
            val second = Phone("learned", key)
            val out = second.receive(bill.header, bill.body, bill.receivedAt)
            if (out is ParseOutcome.Ignored) "${bill.id}: still dropped after $key was learned: $out\n  body: ${bill.body}" else null
        }
        failures(wrong, bills.size, "bills after learning")
    }

    private companion object {
        const val ISSUER = "generic-listed-bank"
        const val CONFIRMING = "Rs.77 spent on credit card XX4321 at BLUE KETTLE CAFE."

        val NO_CATEGORIES = object : MerchantNormaliser {
            override fun key(merchant: String?): String? = merchant?.lowercase()
            override fun category(merchantKey: String?, vpa: String?): String? = null
        }
    }
}
