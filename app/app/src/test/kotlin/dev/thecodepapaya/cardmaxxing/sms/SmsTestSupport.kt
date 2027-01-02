package dev.thecodepapaya.cardmaxxing.sms

import dev.thecodepapaya.cardmaxxing.core.model.BalanceAnchor
import dev.thecodepapaya.cardmaxxing.core.model.Event
import dev.thecodepapaya.cardmaxxing.core.model.EventId
import dev.thecodepapaya.cardmaxxing.core.model.EventSource
import dev.thecodepapaya.cardmaxxing.core.model.EventType
import dev.thecodepapaya.cardmaxxing.core.model.FundingSource
import dev.thecodepapaya.cardmaxxing.core.model.Instrument
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentId
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentKind
import dev.thecodepapaya.cardmaxxing.core.model.IssuerKeys
import dev.thecodepapaya.cardmaxxing.core.model.Paise
import dev.thecodepapaya.cardmaxxing.core.model.ParseStatus
import dev.thecodepapaya.cardmaxxing.core.model.ParsedBy
import dev.thecodepapaya.cardmaxxing.core.model.Rail
import dev.thecodepapaya.cardmaxxing.core.model.RawSms
import dev.thecodepapaya.cardmaxxing.core.model.RawSmsId
import dev.thecodepapaya.cardmaxxing.core.model.ReviewItem
import dev.thecodepapaya.cardmaxxing.core.model.ReviewReason
import dev.thecodepapaya.cardmaxxing.core.model.ReviewResolution
import dev.thecodepapaya.cardmaxxing.core.model.Spend
import dev.thecodepapaya.cardmaxxing.core.model.TemplateLocalState
import dev.thecodepapaya.cardmaxxing.core.model.catalog.Sender
import dev.thecodepapaya.cardmaxxing.core.model.catalog.SenderKind
import dev.thecodepapaya.cardmaxxing.core.model.template.FieldSpec
import dev.thecodepapaya.cardmaxxing.core.model.template.SmsTemplate
import dev.thecodepapaya.cardmaxxing.core.model.template.TemplateOriginKind
import dev.thecodepapaya.cardmaxxing.core.model.template.TemplateStatus
import dev.thecodepapaya.cardmaxxing.core.parsing.detect.DirectorySenderFilter
import dev.thecodepapaya.cardmaxxing.core.parsing.pipeline.RawSmsStore
import dev.thecodepapaya.cardmaxxing.core.parsing.pipeline.TemplateRepository
import dev.thecodepapaya.cardmaxxing.core.ports.EndingProof
import dev.thecodepapaya.cardmaxxing.core.ports.EventFactory
import dev.thecodepapaya.cardmaxxing.core.ports.FieldExtraction
import dev.thecodepapaya.cardmaxxing.core.ports.IncomingSms
import dev.thecodepapaya.cardmaxxing.core.ports.InstrumentResolver
import dev.thecodepapaya.cardmaxxing.core.ports.ParseMode
import dev.thecodepapaya.cardmaxxing.core.ports.ParseOutcome
import dev.thecodepapaya.cardmaxxing.core.ports.ParsedFields
import dev.thecodepapaya.cardmaxxing.core.ports.StoredTemplate
import java.time.Instant
import kotlinx.coroutines.currentCoroutineContext

// Shared fakes for the sms package tests. Every message, card number and merchant here is invented.

const val ISSUER = "newbank"
const val SENDER_HEADER = "AD-NWBANK-S"
const val SENDER_KEY = "NWBANK"

val SENDERS = listOf(
    Sender(SENDER_KEY, ISSUER, SenderKind.TRANSACTIONAL),
    Sender("NWBOFR", ISSUER, SenderKind.PROMOTIONAL),
)

/** The directory of a phone whose catalog lists [SENDERS] and that has no template or learned sender. */
fun senderFilter() = DirectorySenderFilter.of(SENDERS)

/** Keys [senderFilter] knows, as SenderRegistry.knownKeys reports them. */
val ACCEPTED_KEYS: Set<String> = setOf(SENDER_KEY)

val T0: Instant = Instant.parse("2026-12-20T09:15:00Z")

/** Matches "Spent Rs.<amt> on Newbank Credit Card XX<card> at <merchant>." */
fun spendTemplate(id: String = "nwbank-cc-spend-v1", status: TemplateStatus = TemplateStatus.ACTIVE) = SmsTemplate(
    formatVersion = 1,
    id = id,
    version = 11,
    senders = listOf(SENDER_KEY),
    eventType = EventType.SPEND,
    rail = Rail.CARD,
    fundingSource = FundingSource.CREDIT_CARD,
    pattern = "^Spent Rs\\.(?<amt>[0-9,]+(?:\\.[0-9]{1,2})?) on Newbank Credit Card XX(?<card>[0-9]{4}) at (?<merchant>.+?)\\.",
    fields = mapOf("amount" to FieldSpec("amt"), "card_last4" to FieldSpec("card"), "merchant" to FieldSpec("merchant")),
    priority = 100,
    status = status,
    origin = TemplateOriginKind.CURATED,
)

/** Matches "Rs <amt> debited from Newbank Card ending <card> for <merchant> ref <ref>". */
fun generatedTemplate() = SmsTemplate(
    formatVersion = 1,
    id = "gen-nwbank-debit-1",
    version = 900,
    senders = listOf(SENDER_KEY),
    eventType = EventType.SPEND,
    rail = Rail.CARD,
    fundingSource = FundingSource.CREDIT_CARD,
    pattern = "^Rs (?<amt>[0-9,]+(?:\\.[0-9]{1,2})?) debited from Newbank Card ending (?<card>[0-9]{4}) for (?<merchant>.+?) ref",
    fields = mapOf("amount" to FieldSpec("amt"), "card_last4" to FieldSpec("card"), "merchant" to FieldSpec("merchant")),
    priority = 50,
    status = TemplateStatus.CANDIDATE,
    origin = TemplateOriginKind.GENERATED,
)

const val MATCHING_BODY = "Spent Rs.1,250.00 on Newbank Credit Card XX4821 at SAMPLE STORE. Avl lmt Rs.50,000.00"
const val UNMATCHED_BODY = "Rs 640.50 debited from Newbank Card ending 4821 for BLUE KETTLE CAFE ref 600112345678"

fun incoming(body: String, header: String = SENDER_HEADER, at: Instant = T0) = IncomingSms(header, body, at)

fun rawSms(id: String, status: ParseStatus, templateId: String? = null, parsedBy: ParsedBy? = null) = RawSms(
    id = RawSmsId(id),
    senderHeader = SENDER_HEADER,
    senderKey = SENDER_KEY,
    receivedAt = T0,
    body = MATCHING_BODY,
    status = status,
    parsedBy = parsedBy,
    templateId = templateId,
    parserVersion = null,
    lastParsedAt = null,
)

fun reviewItem(id: String, reason: ReviewReason, attempts: Int = 1) =
    ReviewItem(RawSmsId(id), reason, EventType.SPEND, T0, attempts, null, null)

fun card(last4: String = "4821", kind: InstrumentKind = InstrumentKind.CREDIT_CARD, issuer: String = ISSUER) = Instrument(
    id = StoreInstrumentResolver.idFor(issuer, kind, last4),
    kind = kind,
    issuerId = issuer,
    last4 = last4,
    productId = null,
    nickname = null,
    discoveredAt = T0,
    discoveredFrom = RawSmsId("seed"),
    cardSince = null,
    statementDayOverride = null,
    archived = false,
)

fun extraction(
    funding: FundingSource = FundingSource.CREDIT_CARD,
    fields: ParsedFields = ParsedFields(amount = Paise(125000), cardLast4 = "4821"),
    type: EventType = EventType.SPEND,
) = FieldExtraction(null, null, type, Rail.CARD, funding, fields)

/** Spend events, as a real factory would build them for a test. */
val spendFactory = EventFactory { sms, ext, instrument, version ->
    val amount = ext.fields.amount ?: return@EventFactory emptyList()
    listOf(
        Spend(
            id = EventId("sms:${sms.id.value}:0"),
            instrumentId = instrument.id,
            occurredAt = sms.receivedAt,
            source = EventSource.Sms(sms.id, version),
            amount = amount,
            rail = ext.rail ?: Rail.OTHER,
            merchantRaw = ext.fields.merchant,
            merchantKey = ext.fields.merchant?.lowercase(),
            category = null,
            upiRef = ext.fields.upiRef,
            balanceAfter = null,
        ),
    )
}

class MemoryInstrumentStore : InstrumentStore {
    val items = LinkedHashMap<String, Instrument>()
    var failNextInsertWith: Instrument? = null

    /** Ids of instruments that have events from messages, and from how many. */
    val messages = HashMap<InstrumentId, Int>()

    override suspend fun all(): List<Instrument> = items.values.toList()

    override suspend fun get(id: InstrumentId): Instrument? = items[id.value]

    override suspend fun find(issuerId: String, kind: InstrumentKind, last4: String): Instrument? =
        items.values.firstOrNull { it.issuerId == issuerId && it.kind == kind && it.last4 == last4 }

    override suspend fun smsMessageCount(id: InstrumentId): Int = messages[id] ?: 0

    override suspend fun rekey(id: InstrumentId, issuerId: String): Instrument? {
        val moving = items[id.value] ?: return null
        check(find(issuerId, moving.kind, moving.last4) == null) { "the fake does not merge" }
        return moving.copy(issuerId = issuerId).also { items[id.value] = it }
    }

    override suspend fun lengthen(id: InstrumentId, ending: String): Instrument? =
        items[id.value]?.copy(last4 = ending)?.also { items[id.value] = it }

    /** The fake holds no messages; AccountEndingsWiringTest runs this on the database. */
    override suspend fun separateEndings(issuerId: String) {}

    override suspend fun insert(instrument: Instrument) {
        failNextInsertWith?.let {
            // Simulates another writer winning the race on the unique (issuer, kind, last4) index.
            failNextInsertWith = null
            items[it.id.value] = it
            throw IllegalStateException("UNIQUE constraint failed")
        }
        check(find(instrument.issuerId!!, instrument.kind, instrument.last4) == null) { "duplicate" }
        check(instrument.id.value !in items) { "duplicate id" }
        items[instrument.id.value] = instrument
    }

    override suspend fun update(id: InstrumentId, change: (Instrument) -> Instrument): Instrument? =
        items[id.value]?.let(change)?.also { items[id.value] = it }

    override suspend fun deleteIfUnused(id: InstrumentId) {
        if (items[id.value]?.productId == null) items.remove(id.value)
    }
}

class RecordingNotifier : NewInstrumentNotifier {
    val seen = mutableListOf<Instrument>()
    override fun onDiscovered(instrument: Instrument) {
        seen += instrument
    }
}

class MemoryDerivedStore(
    var instruments: List<Instrument> = emptyList(),
    var events: List<Event> = emptyList(),
) : DerivedStore {
    var duplicates: Map<EventId, EventId> = emptyMap()
    var anchors: List<BalanceAnchor> = emptyList()
    var refreshes = 0

    override suspend fun instruments(): List<Instrument> = instruments

    override suspend fun allEvents(): List<Event> = events

    var arrivals: Map<RawSmsId, Arrival> = emptyMap()
    override suspend fun arrivals(ids: List<RawSmsId>): Map<RawSmsId, Arrival> = arrivals.filterKeys { it in ids }

    override suspend fun markDuplicates(duplicateOf: Map<EventId, EventId>) {
        duplicates = duplicateOf
    }

    override suspend fun replaceAnchors(anchors: List<BalanceAnchor>) {
        refreshes++
        this.anchors = anchors
    }
}

/** A pipeline double that records calls and whether slow stages were deferred at the time. */
class FakePipeline(
    var onProcess: (IncomingSms, ParseMode) -> ParseOutcome = { _, _ -> ParseOutcome.Ignored(dev.thecodepapaya.cardmaxxing.core.ports.IgnoreReason.NOT_AN_EVENT) },
) : SmsPipeline {
    val processed = mutableListOf<Triple<IncomingSms, ParseMode, Boolean>>()
    val reparsed = mutableListOf<List<RawSmsId>>()
    val retried = mutableListOf<Pair<RawSmsId, ParseMode>>()
    var onRetry: suspend (RawSmsId, ParseMode) -> ParseOutcome? = { id, _ -> parsed(id) }

    override suspend fun process(sms: IncomingSms, mode: ParseMode): ParseOutcome {
        processed += Triple(sms, mode, currentCoroutineContext()[DeferSlowStages] != null)
        return onProcess(sms, mode)
    }

    override suspend fun reparse(ids: List<RawSmsId>): List<ParseOutcome> {
        reparsed += ids
        return ids.map { parsed(it) }
    }

    override suspend fun retry(id: RawSmsId, mode: ParseMode): ParseOutcome? {
        retried += id to mode
        return onRetry(id, mode)
    }

    companion object {
        fun parsed(id: RawSmsId) = ParseOutcome.Parsed(id, ParsedBy.TEMPLATE, "t", emptyList())
    }
}

class MemoryBacklogQueries(
    val raws: MutableList<RawSms> = mutableListOf(),
    val reviews: MutableList<ReviewItem> = mutableListOf(),
    val withdrawn: List<String> = emptyList(),
) : BacklogQueries {
    override suspend fun rawWithStatus(vararg statuses: ParseStatus): List<RawSms> = raws.filter { it.status in statuses }

    override suspend fun rawParsedByTemplates(templateIds: Collection<String>): List<RawSms> =
        raws.filter { it.templateId in templateIds }

    override suspend fun openReviewItems(vararg reasons: ReviewReason): List<ReviewItem> =
        reviews.filter { it.resolvedAt == null && (reasons.isEmpty() || it.reason in reasons) }

    override suspend fun withdrawnTemplateIds(): List<String> = withdrawn

    override suspend fun rawParsedStructurally(senderKeys: Set<String>?): List<RawSms> =
        raws.filter { it.status == ParseStatus.PARSED && it.parsedBy == ParsedBy.STRUCTURAL && (senderKeys == null || it.senderKey in senderKeys) }

    override suspend fun raw(id: RawSmsId): RawSms? = raws.firstOrNull { it.id == id }
}

class MemoryCursor : BackfillCursorStore {
    var row = 0L
    var saved = BackfillStats()
    var keys: Set<String>? = null
    var failed: List<FailedRow> = emptyList()
    override fun failedRows() = failed
    override fun setFailedRows(rows: List<FailedRow>) {
        failed = rows
    }
    var savedProgress: ImportProgress? = null
    override fun progress() = savedProgress
    override fun setProgress(progress: ImportProgress?) {
        savedProgress = progress
    }
    var reread = false
    override fun rereading() = reread
    override fun setRereading(rereading: Boolean) {
        reread = rereading
    }
    var readUnder: String? = null
    override fun rules() = readUnder
    override fun setRules(rules: String) {
        readUnder = rules
    }
    var rereadAt: Instant? = null
    override fun lastRereadAt() = rereadAt
    override fun setLastRereadAt(at: Instant) {
        rereadAt = at
    }
    override fun senderKeys() = keys
    override fun setSenderKeys(keys: Set<String>) {
        this.keys = keys
    }
    override fun lastRowId() = row
    override fun setLastRowId(rowId: Long) {
        row = rowId
    }
    override fun stats() = saved
    override fun setStats(stats: BackfillStats) {
        saved = stats
    }
}

/** Inbox rows by `_id`, read in ascending order like the content provider. */
class FakeInbox(var rows: List<InboxMessage>) : InboxReader {
    val calls = mutableListOf<Pair<Long, Int>>()
    override fun readBatch(afterRowId: Long, limit: Int): List<InboxMessage> {
        calls += afterRowId to limit
        return rows.filter { it.rowId > afterRowId }.sortedBy { it.rowId }.take(limit)
    }

    var counts = 0
    override fun count(afterRowId: Long): Int {
        counts++
        return rows.count { it.rowId > afterRowId }
    }

    override fun firstRowFrom(upToRowId: Long, matches: (header: String) -> Boolean): Long? =
        rows.filter { it.rowId <= upToRowId && matches(it.sms.senderHeader) }.minOfOrNull { it.rowId }
}

/** A message that proves the ending is the user's (8.7, "Founding an account"), which is what most tests are about. */
suspend fun InstrumentResolver.resolve(issuerId: String, extraction: FieldExtraction, seenAt: Instant, from: RawSmsId): Instrument? =
    resolve(issuerId, extraction, seenAt, from, EndingProof.OWN)

/** RawSmsStore of core-parsing, in memory, with the same semantics as the Room-backed one. */
class MemoryRawSmsStore : RawSmsStore {
    val raws = LinkedHashMap<RawSmsId, RawSms>()
    val events = LinkedHashMap<RawSmsId, List<Event>>()
    val reviews = LinkedHashMap<RawSmsId, ReviewItem>()

    override suspend fun find(id: RawSmsId): RawSms? = raws[id]
    override suspend fun fromSender(senderKey: String): List<RawSms> = raws.values.filter { it.senderKey == senderKey }.sortedBy { it.receivedAt }

    override suspend fun waitingForInstrument(): List<RawSms> =
        reviews.values.filter { it.resolvedAt == null && it.reason == ReviewReason.INSTRUMENT_UNKNOWN }.mapNotNull { raws[it.rawSmsId] }.sortedBy { it.receivedAt }

    override suspend fun insertPending(sms: RawSms) {
        raws.putIfAbsent(sms.id, sms)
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
        events[sms.id] = emptyList()
        reviews[sms.id] = item
        return true
    }
}

class MemoryTemplateRepository(templates: List<SmsTemplate>) : TemplateRepository {
    val stored = LinkedHashMap<String, StoredTemplate>().apply {
        templates.forEach { put(it.id, StoredTemplate(it, TemplateLocalState(it.id, T0.minusSeconds(86_400), null))) }
    }

    override suspend fun templates(): List<StoredTemplate> = stored.values.toList()

    override suspend fun templateSetVersion(): Long = 11

    override suspend fun saveState(state: TemplateLocalState) {
        stored[state.templateId]?.let { stored[state.templateId] = it.copy(state = state) }
    }

    override suspend fun saveDirect(template: SmsTemplate, state: TemplateLocalState, askedBy: String) {
        stored[template.id] = StoredTemplate(template, state)
    }
}
