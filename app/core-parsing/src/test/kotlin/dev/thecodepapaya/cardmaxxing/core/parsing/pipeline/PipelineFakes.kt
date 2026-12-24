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
import dev.thecodepapaya.cardmaxxing.core.model.RawSms
import dev.thecodepapaya.cardmaxxing.core.model.RawSmsId
import dev.thecodepapaya.cardmaxxing.core.model.ReviewItem
import dev.thecodepapaya.cardmaxxing.core.model.ReviewResolution
import dev.thecodepapaya.cardmaxxing.core.model.Spend
import dev.thecodepapaya.cardmaxxing.core.model.TemplateLocalState
import dev.thecodepapaya.cardmaxxing.core.model.template.FieldSpec
import dev.thecodepapaya.cardmaxxing.core.model.template.SmsTemplate
import dev.thecodepapaya.cardmaxxing.core.model.template.TemplateOriginKind
import dev.thecodepapaya.cardmaxxing.core.model.template.TemplateStatus
import dev.thecodepapaya.cardmaxxing.core.ports.ConsentDecision
import dev.thecodepapaya.cardmaxxing.core.ports.EventFactory
import dev.thecodepapaya.cardmaxxing.core.ports.ExtractionGuard
import dev.thecodepapaya.cardmaxxing.core.ports.FieldExtraction
import dev.thecodepapaya.cardmaxxing.core.ports.GuardVerdict
import dev.thecodepapaya.cardmaxxing.core.ports.InstrumentResolver
import dev.thecodepapaya.cardmaxxing.core.ports.LlmAvailability
import dev.thecodepapaya.cardmaxxing.core.ports.LlmExtraction
import dev.thecodepapaya.cardmaxxing.core.ports.OnDeviceLlm
import dev.thecodepapaya.cardmaxxing.core.ports.ParseMode
import dev.thecodepapaya.cardmaxxing.core.ports.ParsedFields
import dev.thecodepapaya.cardmaxxing.core.ports.ScrubResult
import dev.thecodepapaya.cardmaxxing.core.ports.StoredTemplate
import dev.thecodepapaya.cardmaxxing.core.ports.TemplateBackend
import dev.thecodepapaya.cardmaxxing.core.ports.TemplateBackendResult
import dev.thecodepapaya.cardmaxxing.core.ports.TemplateEngine
import dev.thecodepapaya.cardmaxxing.core.ports.TemplateMode
import dev.thecodepapaya.cardmaxxing.core.ports.TemplateRequest
import dev.thecodepapaya.cardmaxxing.core.ports.TemplateSync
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

    override suspend fun fetchTemplates(sinceVersion: Long): TemplateSync = TemplateSync(sinceVersion, emptyList())
}

class FakeResolver(var known: Boolean = true) : InstrumentResolver {
    var calls = 0

    override suspend fun resolve(issuerId: String, extraction: FieldExtraction, seenAt: Instant, from: RawSmsId): Instrument? {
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
