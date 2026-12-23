package app.cccompare.core.parsing.pipeline

import app.cccompare.core.model.Event
import app.cccompare.core.model.EventId
import app.cccompare.core.model.EventSource
import app.cccompare.core.model.EventType
import app.cccompare.core.model.FundingSource
import app.cccompare.core.model.Instrument
import app.cccompare.core.model.InstrumentId
import app.cccompare.core.model.InstrumentKind
import app.cccompare.core.model.Paise
import app.cccompare.core.model.ParserVersion
import app.cccompare.core.model.Rail
import app.cccompare.core.model.RawSms
import app.cccompare.core.model.RawSmsId
import app.cccompare.core.model.ReviewItem
import app.cccompare.core.model.Spend
import app.cccompare.core.model.TemplateLocalState
import app.cccompare.core.model.template.FieldSpec
import app.cccompare.core.model.template.SmsTemplate
import app.cccompare.core.model.template.TemplateOriginKind
import app.cccompare.core.model.template.TemplateStatus
import app.cccompare.core.ports.ConsentDecision
import app.cccompare.core.ports.EventFactory
import app.cccompare.core.ports.ExtractionGuard
import app.cccompare.core.ports.FieldExtraction
import app.cccompare.core.ports.GuardVerdict
import app.cccompare.core.ports.InstrumentResolver
import app.cccompare.core.ports.LlmAvailability
import app.cccompare.core.ports.LlmExtraction
import app.cccompare.core.ports.OnDeviceLlm
import app.cccompare.core.ports.ParseMode
import app.cccompare.core.ports.ParsedFields
import app.cccompare.core.ports.ScrubResult
import app.cccompare.core.ports.StoredTemplate
import app.cccompare.core.ports.TemplateBackend
import app.cccompare.core.ports.TemplateBackendResult
import app.cccompare.core.ports.TemplateEngine
import app.cccompare.core.ports.TemplateMode
import app.cccompare.core.ports.TemplateRequest
import app.cccompare.core.ports.TemplateSync
import app.cccompare.core.ports.UploadConsent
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

    override suspend fun templates(): List<StoredTemplate> = stored.values.toList()
    override suspend fun templateSetVersion(): Long = setVersion
    override suspend fun saveState(state: TemplateLocalState) {
        val t = stored.getValue(state.templateId)
        stored[state.templateId] = t.copy(state = state)
    }

    override suspend fun saveDirect(template: SmsTemplate, state: TemplateLocalState) {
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
    override suspend fun insertPending(sms: RawSms) {
        pendingInserts += sms.id
        raws[sms.id] = sms
    }

    override suspend fun reviewItem(id: RawSmsId): ReviewItem? = reviews[id]
    override suspend fun saveParsed(sms: RawSms, events: List<Event>, resolvedReview: ReviewItem?) {
        raws[sms.id] = sms
        this.events[sms.id] = events
        if (resolvedReview != null) reviews[sms.id] = resolvedReview
    }

    override suspend fun saveQueued(sms: RawSms, item: ReviewItem) {
        raws[sms.id] = sms
        events.remove(sms.id)
        reviews[sms.id] = item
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
    override suspend fun decide(preview: ScrubResult, senderKey: String, mode: ParseMode): ConsentDecision {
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

    override suspend fun fetchTemplates(sinceVersion: Long): TemplateSync = TemplateSync(sinceVersion, emptyList())
}

class FakeResolver(var known: Boolean = true) : InstrumentResolver {
    override suspend fun resolve(issuerId: String, extraction: FieldExtraction, seenAt: Instant, from: RawSmsId): Instrument? =
        if (!known) null else Instrument(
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
