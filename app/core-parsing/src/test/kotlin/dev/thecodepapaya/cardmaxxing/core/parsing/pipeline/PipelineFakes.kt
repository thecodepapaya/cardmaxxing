package dev.thecodepapaya.cardmaxxing.core.parsing.pipeline

import dev.thecodepapaya.cardmaxxing.core.model.Event
import dev.thecodepapaya.cardmaxxing.core.model.EventId
import dev.thecodepapaya.cardmaxxing.core.model.EventSource
import dev.thecodepapaya.cardmaxxing.core.model.EventType
import dev.thecodepapaya.cardmaxxing.core.model.FundingSource
import dev.thecodepapaya.cardmaxxing.core.model.Instrument
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentId
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentKind
import dev.thecodepapaya.cardmaxxing.core.model.Paise
import dev.thecodepapaya.cardmaxxing.core.model.ParserVersion
import dev.thecodepapaya.cardmaxxing.core.model.Rail
import dev.thecodepapaya.cardmaxxing.core.model.ParseStatus
import dev.thecodepapaya.cardmaxxing.core.model.RawSms
import dev.thecodepapaya.cardmaxxing.core.model.RawSmsId
import dev.thecodepapaya.cardmaxxing.core.model.ReviewItem
import dev.thecodepapaya.cardmaxxing.core.model.ReviewReason
import dev.thecodepapaya.cardmaxxing.core.model.ReviewResolution
import dev.thecodepapaya.cardmaxxing.core.model.Spend
import dev.thecodepapaya.cardmaxxing.core.model.TemplateLocalState
import dev.thecodepapaya.cardmaxxing.core.model.template.FieldSpec
import dev.thecodepapaya.cardmaxxing.core.model.template.SmsTemplate
import dev.thecodepapaya.cardmaxxing.core.model.template.TemplateOriginKind
import dev.thecodepapaya.cardmaxxing.core.model.template.TemplateStatus
import dev.thecodepapaya.cardmaxxing.core.ports.AdmissionGate
import dev.thecodepapaya.cardmaxxing.core.ports.ConsentDecision
import dev.thecodepapaya.cardmaxxing.core.ports.EndingProof
import dev.thecodepapaya.cardmaxxing.core.ports.EventFactory
import dev.thecodepapaya.cardmaxxing.core.ports.ExtractionGuard
import dev.thecodepapaya.cardmaxxing.core.ports.FieldExtraction
import dev.thecodepapaya.cardmaxxing.core.ports.GuardVerdict
import dev.thecodepapaya.cardmaxxing.core.ports.IgnoreReason
import dev.thecodepapaya.cardmaxxing.core.ports.InstrumentResolver
import dev.thecodepapaya.cardmaxxing.core.ports.LearnedSenders
import dev.thecodepapaya.cardmaxxing.core.ports.LlmAvailability
import dev.thecodepapaya.cardmaxxing.core.ports.LlmExtraction
import dev.thecodepapaya.cardmaxxing.core.ports.OnDeviceLlm
import dev.thecodepapaya.cardmaxxing.core.ports.ParseMode
import dev.thecodepapaya.cardmaxxing.core.ports.ParsedFields
import dev.thecodepapaya.cardmaxxing.core.ports.ScrubResult
import dev.thecodepapaya.cardmaxxing.core.ports.SenderFilter
import dev.thecodepapaya.cardmaxxing.core.ports.SenderHeader
import dev.thecodepapaya.cardmaxxing.core.ports.SenderStanding
import dev.thecodepapaya.cardmaxxing.core.ports.SenderVerdict
import dev.thecodepapaya.cardmaxxing.core.ports.StoredTemplate
import dev.thecodepapaya.cardmaxxing.core.ports.StructuralExtractor
import dev.thecodepapaya.cardmaxxing.core.ports.TemplateBackend
import dev.thecodepapaya.cardmaxxing.core.ports.TemplateBackendResult
import dev.thecodepapaya.cardmaxxing.core.ports.TemplateEngine
import dev.thecodepapaya.cardmaxxing.core.ports.TemplateMode
import dev.thecodepapaya.cardmaxxing.core.ports.TemplateRequest
import dev.thecodepapaya.cardmaxxing.core.ports.UploadConsent
import java.time.Instant

// Test doubles for the pipeline's collaborators. Everything is in memory; nothing leaves the test.

fun spendExtraction(templateId: String?, amount: Long = 25000, card: String = "4821") = FieldExtraction(
    templateId = templateId,
    templateVersion = templateId?.let { 1L },
    eventType = EventType.SPEND,
    rail = Rail.CARD,
    fundingSource = FundingSource.CREDIT_CARD,
    fields = ParsedFields(amount = Paise(amount), cardLast4 = card),
)

fun template(id: String, status: TemplateStatus = TemplateStatus.CANDIDATE) = SmsTemplate(
    formatVersion = 1,
    id = id,
    version = 7,
    senders = listOf("SMPLBK"),
    eventType = EventType.SPEND,
    rail = Rail.CARD,
    fundingSource = FundingSource.CREDIT_CARD,
    pattern = "^Spent Rs\\.(?<amt>[0-9,]+(?:\\.[0-9]{1,2})?) on card (?<card>[0-9]{4})",
    fields = mapOf("amount" to FieldSpec("amt"), "card_last4" to FieldSpec("card")),
    priority = 100,
    status = status,
    origin = TemplateOriginKind.GENERATED,
)

/** Matches when [matcher] says so; records the modes it was called with. */
class FakeEngine(
    var matcher: (TemplateMode, List<StoredTemplate>) -> FieldExtraction? = { _, _ -> null },
    var tester: (SmsTemplate, String) -> FieldExtraction? = { _, _ -> null },
) : TemplateEngine {
    val matchModes = mutableListOf<TemplateMode>()
    val testedBodies = mutableListOf<String>()

    override fun match(senderHeader: String, body: String, receivedAt: Instant, mode: TemplateMode, templates: List<StoredTemplate>): FieldExtraction? {
        matchModes += mode
        return matcher(mode, templates)
    }

    override fun test(template: SmsTemplate, senderHeader: String, body: String, receivedAt: Instant): FieldExtraction? {
        testedBodies += body
        return tester(template, body)
    }

    override fun canonicalText(body: String): String = body.replace(Regex("\\s+"), " ").trim()
}

class FakeTemplateRepository(initial: List<StoredTemplate> = emptyList(), var setVersion: Long = 1042) : TemplateRepository {
    val stored = initial.associateBy { it.template.id }.toMutableMap()
    val direct = mutableListOf<SmsTemplate>()

    /** Runs while the pipeline loads the templates: what the user does in that moment. */
    var onTemplates: () -> Unit = {}

    override suspend fun templates(): List<StoredTemplate> {
        onTemplates()
        return stored.values.toList()
    }
    override suspend fun templateSetVersion(): Long = setVersion
    override suspend fun saveState(state: TemplateLocalState) {
        val t = stored.getValue(state.templateId)
        stored[state.templateId] = t.copy(state = state)
    }

    override suspend fun saveDirect(template: SmsTemplate, state: TemplateLocalState, askedBy: String) {
        direct += template
        stored[template.id] = StoredTemplate(template, state)
    }
}

class FakeRawStore : RawSmsStore {
    val raws = linkedMapOf<RawSmsId, RawSms>()
    val reviews = linkedMapOf<RawSmsId, ReviewItem>()
    val events = linkedMapOf<RawSmsId, List<Event>>()
    val pendingInserts = mutableListOf<RawSmsId>()

    override suspend fun find(id: RawSmsId): RawSms? = raws[id]
    override suspend fun fromSender(senderKey: String): List<RawSms> = raws.values.filter { it.senderKey == senderKey }.sortedBy { it.receivedAt }
    override suspend fun waitingForInstrument(): List<RawSms> =
        reviews.values.filter { it.resolvedAt == null && it.reason == ReviewReason.INSTRUMENT_UNKNOWN }.mapNotNull { raws[it.rawSmsId] }

    override suspend fun insertPending(sms: RawSms) {
        pendingInserts += sms.id
        raws[sms.id] = sms
    }

    override suspend fun discard(id: RawSmsId) {
        if (raws[id]?.status in setOf(ParseStatus.PENDING, ParseStatus.IN_REVIEW)) {
            raws.remove(id)
            reviews.remove(id)
        }
    }

    override suspend fun reviewItem(id: RawSmsId): ReviewItem? = reviews[id]
    override suspend fun saveParsed(sms: RawSms, events: List<Event>, at: Instant, readAs: RawSms): Boolean {
        if (RawSmsStore.settledByUser(raws[sms.id], readAs)) return false
        raws[sms.id] = sms
        this.events[sms.id] = events
        reviews[sms.id]?.takeIf { it.resolvedAt == null }?.let {
            reviews[sms.id] = it.copy(resolvedAt = at, resolution = ReviewResolution.PARSED_BY_NEW_TEMPLATE)
        }
        return true
    }

    override suspend fun saveQueued(sms: RawSms, item: ReviewItem, readAs: RawSms, readItem: ReviewItem?): Boolean {
        if (RawSmsStore.supersedes(raws[sms.id], readAs) || RawSmsStore.declinedSince(reviews[sms.id], readItem)) return false
        raws[sms.id] = sms
        events.remove(sms.id)
        reviews[sms.id] = item
        return true
    }
}

class FakeLlm(
    var availability: LlmAvailability = LlmAvailability.AVAILABLE,
    var result: LlmExtraction? = null,
    var throwOnExtract: Boolean = false,
) : OnDeviceLlm {
    var extractCalls = 0
    override suspend fun availability(): LlmAvailability = availability
    override suspend fun extract(canonicalText: String, hint: EventType?): LlmExtraction? {
        extractCalls++
        if (throwOnExtract) error("model crashed")
        return result
    }
}

class FakeGuard(var verdict: (LlmExtraction) -> GuardVerdict) : ExtractionGuard {
    override fun check(canonicalText: String, receivedAt: Instant, extraction: LlmExtraction): GuardVerdict = verdict(extraction)
}

class FakeConsent(var decision: ConsentDecision = ConsentDecision.ALLOW) : UploadConsent {
    val previews = mutableListOf<ScrubResult>()
    val modes = mutableListOf<ParseMode>()
    override suspend fun decide(id: RawSmsId, preview: ScrubResult, senderKey: String, mode: ParseMode): ConsentDecision {
        previews += preview
        modes += mode
        return decision
    }
}

class FakeBackend(var answer: (TemplateRequest) -> TemplateBackendResult = { TemplateBackendResult.Unavailable(null) }) : TemplateBackend {
    val requests = mutableListOf<TemplateRequest>()
    override suspend fun requestTemplate(request: TemplateRequest): TemplateBackendResult {
        requests += request
        return answer(request)
    }
}

class FakeResolver(var known: Boolean = true) : InstrumentResolver {
    override suspend fun wallet(providerId: String, providerName: String, seenAt: Instant, from: RawSmsId): Instrument = Instrument(
        InstrumentId("wallet:$providerId"), InstrumentKind.WALLET, providerId, "", null, null, seenAt, from, null, null, false, providerName = providerName,
    )

    var calls = 0
    val proofs = mutableListOf<EndingProof>()

    /** Senders whose reports count on no card. */
    val thirdParties = HashSet<String>()

    /** Asked at each call when set: a sender can turn out to be a card's own while its messages are read. */
    var noCard: ((String) -> Boolean)? = null

    override suspend fun reportsNoCard(senderKey: String): Boolean = noCard?.invoke(senderKey) ?: (senderKey in thirdParties)

    override suspend fun resolve(issuerId: String, extraction: FieldExtraction, seenAt: Instant, from: RawSmsId, proof: EndingProof): Instrument? {
        proofs += proof
        calls++
        return if (!known) null else Instrument(
            id = InstrumentId("inst-$issuerId-${extraction.fields.cardLast4}"),
            kind = InstrumentKind.CREDIT_CARD,
            issuerId = issuerId,
            last4 = extraction.fields.cardLast4 ?: "0000",
            productId = null,
            nickname = null,
            discoveredAt = seenAt,
            discoveredFrom = from,
            cardSince = null,
            statementDayOverride = null,
            archived = false,
        )
    }
}

class FakeEventFactory : EventFactory {
    override fun build(sms: RawSms, extraction: FieldExtraction, instrument: Instrument, parserVersion: ParserVersion): List<Event> =
        listOf(
            Spend(
                id = EventId("sms:${sms.id.value}:0"),
                instrumentId = instrument.id,
                occurredAt = sms.receivedAt,
                source = EventSource.Sms(sms.id, parserVersion),
                amount = extraction.fields.amount ?: Paise.ZERO,
                rail = extraction.rail ?: Rail.OTHER,
                merchantRaw = extraction.fields.merchant,
                merchantKey = null,
                category = null,
                upiRef = extraction.fields.upiRef,
                balanceAfter = null,
            ),
        )
}

/**
 * A sender directory for the pipeline tests (the real one is in `detect`). Headers are `XX-KEY-S`; a header with no
 * letter does not normalise. [listed] maps a key to its catalog issuer; [learned] may be a [FakeLearnedSenders]' set,
 * so a sender the pipeline learns is Known from the next message on, or a set of its own, for a directory that has
 * not caught up.
 */
class FakeDirectory(
    val listed: Map<String, String> = emptyMap(),
    val templateKeys: Set<String> = emptySet(),
    val learned: Set<String> = emptySet(),
) : SenderFilter {
    val classified = mutableListOf<String>()

    override fun parse(header: String): SenderHeader? {
        if (header.none { it.isLetter() }) return null
        val parts = header.uppercase().split('-')
        return when (parts.size) {
            1 -> SenderHeader(parts[0], null)
            2 -> SenderHeader(parts[1], null)
            else -> SenderHeader(parts[1], parts[2].singleOrNull())
        }
    }

    override fun classify(header: String): SenderVerdict {
        classified += header
        val parsed = parse(header) ?: return SenderVerdict.Rejected(IgnoreReason.UNREGISTERED_SENDER)
        val key = parsed.key
        return when {
            parsed.category == 'P' -> SenderVerdict.Rejected(IgnoreReason.PROMOTIONAL_SENDER)
            key in listed -> SenderVerdict.Known(key, SenderStanding.LISTED, listed.getValue(key))
            key in templateKeys -> SenderVerdict.Known(key, SenderStanding.TEMPLATE, "sender:$key")
            key in learned -> SenderVerdict.Known(key, SenderStanding.LEARNED, "sender:$key")
            parsed.category == 'G' -> SenderVerdict.Rejected(IgnoreReason.UNREGISTERED_SENDER)
            else -> SenderVerdict.Unknown(key, parsed.category)
        }
    }
}

/** Admits what [admits] says, and from a learned sender what [fromLearned] says; records every text it was shown for each. */
class FakeGate(var admits: (String) -> Boolean = { true }, var fromLearned: (String) -> Boolean = { true }) : AdmissionGate {
    val seen = mutableListOf<String>()
    val seenFromLearned = mutableListOf<String>()
    override fun admitsFromLearned(canonicalText: String): Boolean {
        seenFromLearned += canonicalText
        return fromLearned.invoke(canonicalText)
    }
    override fun admits(canonicalText: String): Boolean {
        seen += canonicalText
        return admits.invoke(canonicalText)
    }
}

class FakeLearnedSenders : LearnedSenders {
    val known = linkedSetOf<String>()
    val calls = mutableListOf<Pair<String, Instant>>()
    var fail = false

    /** Senders whose card the user hid. */
    val refused = HashSet<String>()

    override suspend fun keys(): Set<String> = known
    override suspend fun isRefused(key: String): Boolean = key in refused
    override suspend fun learn(key: String, seenAt: Instant): Boolean {
        if (fail) error("database closed")
        calls += key to seenAt
        return known.add(key)
    }
}

/** Returns [result]; records the hints it was called with. */
class FakeStructural(var result: LlmExtraction? = null, var throws: Boolean = false) : StructuralExtractor {
    val hints = mutableListOf<EventType?>()
    override fun extract(canonicalText: String, receivedAt: Instant, hint: EventType?): LlmExtraction? {
        hints += hint
        if (throws) error("extractor bug")
        return result
    }
}
