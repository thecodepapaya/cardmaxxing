package dev.thecodepapaya.cardmaxxing.core.ports

import dev.thecodepapaya.cardmaxxing.core.model.BalanceEstimate
import dev.thecodepapaya.cardmaxxing.core.model.BalanceKind
import dev.thecodepapaya.cardmaxxing.core.model.BillingCycleEstimate
import dev.thecodepapaya.cardmaxxing.core.model.DateWindow
import dev.thecodepapaya.cardmaxxing.core.model.EntitlementState
import dev.thecodepapaya.cardmaxxing.core.model.Event
import dev.thecodepapaya.cardmaxxing.core.model.EventId
import dev.thecodepapaya.cardmaxxing.core.model.EventType
import dev.thecodepapaya.cardmaxxing.core.model.FundingSource
import dev.thecodepapaya.cardmaxxing.core.model.Instrument
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentId
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentKind
import dev.thecodepapaya.cardmaxxing.core.model.Paise
import dev.thecodepapaya.cardmaxxing.core.model.ParsedBy
import dev.thecodepapaya.cardmaxxing.core.model.ParserVersion
import dev.thecodepapaya.cardmaxxing.core.model.Rail
import dev.thecodepapaya.cardmaxxing.core.model.RawSms
import dev.thecodepapaya.cardmaxxing.core.model.RawSmsId
import dev.thecodepapaya.cardmaxxing.core.model.ReviewItem
import dev.thecodepapaya.cardmaxxing.core.model.TemplateLocalState
import dev.thecodepapaya.cardmaxxing.core.model.catalog.CatalogSnapshot
import dev.thecodepapaya.cardmaxxing.core.model.catalog.Issuer
import dev.thecodepapaya.cardmaxxing.core.model.catalog.Sender
import dev.thecodepapaya.cardmaxxing.core.model.catalog.SignatureEnvelope
import dev.thecodepapaya.cardmaxxing.core.model.template.SmsTemplate
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlin.time.Duration

// ---------------------------------------------------------------- sender filter

/** Sender registry lookup (D18). Normalisation rules: catalog-schema.md, Sender. */
interface SenderFilter {
    /** Registry key for a raw header, or null if it does not normalise. */
    fun normalise(header: String): String?

    /** The registry entry if the sender is registered and not promotional; null means ignore and never store. */
    fun accept(header: String): Sender?
}

// ---------------------------------------------------------------- parsed fields

/**
 * Typed field values, named and converted exactly as template-format.md section 7 says
 * (amounts in hundredths of the currency unit, dates "YYYY-MM-DD" parsed to LocalDate, times "HH:MM:SS").
 * Absent fields are null. Produced by a template match or by the on-device LLM.
 */
data class ParsedFields(
    val amount: Paise? = null,
    /** "INR" when absent from the SMS. */
    val currency: String? = null,
    val cardLast4: String? = null,
    val accountSuffix: String? = null,
    val upiRef: String? = null,
    val txnRef: String? = null,
    val vpa: String? = null,
    val merchant: String? = null,
    val txnDate: LocalDate? = null,
    val txnTime: LocalTime? = null,
    val availableBalance: Paise? = null,
    val availableLimit: Paise? = null,
    val totalOutstanding: Paise? = null,
    val totalDue: Paise? = null,
    val minimumDue: Paise? = null,
    val dueDate: LocalDate? = null,
    val statementDate: LocalDate? = null,
    val feeDescription: String? = null,
    val emiTenureMonths: Long? = null,
    val emiAmount: Paise? = null,
    val points: Long? = null,
    val pointsBalance: Long? = null,
    val voucherCode: String? = null,
    val voucherCount: Long? = null,
    val validUntil: LocalDate? = null,
    val effectiveDate: LocalDate? = null,
    val productName: String? = null,
)

/** template-format.md 8.3, typed. Also what the on-device LLM path produces (templateId null then). */
data class FieldExtraction(
    val templateId: String?,
    val templateVersion: Long?,
    val eventType: EventType,
    val rail: Rail?,
    val fundingSource: FundingSource,
    val fields: ParsedFields,
)

// ---------------------------------------------------------------- scrubbing and detection

/** The placeholder vocabulary of template-format.md 9.1. token() gives the text written into the scrubbed message. */
enum class Placeholder(val token: String) {
    AMT("AMT"), BAL("BAL"), CARD4("CARD4"), ACCT("ACCT"), REF("REF"), DATE("DATE"), TIME("TIME"),
    NAME("NAME"), VPA("VPA"), MERCHANT("MERCHANT"), NUM("NUM"), PHONE("PHONE"), EMAIL("EMAIL"), URL("URL"),
}

/**
 * One replaced span. start and end (exclusive) index the canonical text of the ORIGINAL message;
 * text is what was written in its place, "{AMT}" or "{DATE:dd-MMM-yy}".
 */
data class ScrubSpan(val placeholder: Placeholder, val start: Int, val end: Int, val text: String)

/** scrubbedText is the only thing that may leave the phone. spans never leave it. */
data class ScrubResult(val scrubbedText: String, val spans: List<ScrubSpan>)

/**
 * Replaces amounts, card and account digits, reference numbers, dates, balances, names, UPI ids and merchant names
 * with placeholders (D41), working on the canonical text (template-format.md 5.2).
 * Rule-based now; a small on-device model may replace or assist it later (D51). Pure, on-device, never throws.
 * Postcondition the pipeline checks before upload: no run of 4 or more ASCII digits remains (the API rejects those).
 */
fun interface Scrubber {
    fun scrub(canonicalText: String): ScrubResult
}

data class Detection(
    /** True when the message should go to the LLM or backend steps (D22). */
    val likelyEvent: Boolean,
    val type: EventType?,
    /** 0.0..1.0. Rules return 1.0 or 0.0. */
    val score: Float,
)

/** Likely-event detection. Sender and keyword rules now; a bundled classifier may replace it later (D34, D51). Pure. */
fun interface EventDetector {
    fun detect(senderKey: String, canonicalText: String): Detection
}

// ---------------------------------------------------------------- templates

/** template-format.md 8.1 modes. ParseMode ON_ARRIVAL and BACKFILL map to NEW; REPARSE to REPARSE. */
enum class TemplateMode { NEW, REPARSE }

data class StoredTemplate(val template: SmsTemplate, val state: TemplateLocalState)

/** Per-template outcome names of template-format.md 8.2, for diagnostics and the conformance fixtures. */
enum class TrialOutcome { SKIPPED_WITHDRAWN, SKIPPED_RETIRED, NO_PATTERN_MATCH, CONVERSION_FAILED, REQUIRED_MISSING, MATCHED }

/** Runs templates exactly as template-format.md sections 5 to 8 say. Pure, no I/O, no clock. */
interface TemplateEngine {
    /** Order of trial and retirement per template-format.md 8.2 and 10. Null when nothing matched. */
    fun match(senderHeader: String, body: String, receivedAt: Instant, mode: TemplateMode, templates: List<StoredTemplate>): FieldExtraction?

    /** Runs one template in mode NEW, ignoring retirement: the D43 test of a backend-written template. */
    fun test(template: SmsTemplate, senderHeader: String, body: String, receivedAt: Instant): FieldExtraction?

    /** Canonical text of template-format.md 5.2. */
    fun canonicalText(body: String): String
}

// ---------------------------------------------------------------- on-device LLM

enum class LlmAvailability { AVAILABLE, DOWNLOADABLE, UNAVAILABLE }

/** One value the LLM claims, with the raw substring it read it from (template-format.md 8.4). */
data class LlmField(val name: String, val raw: String, val value: String)

data class LlmExtraction(
    val eventType: EventType,
    val rail: Rail?,
    val fundingSource: FundingSource,
    /** Field names from template-format.md section 7; value is the converted value as a string. */
    val fields: List<LlmField>,
)

/**
 * The phone's own model (Gemini Nano on the reference Pixel), behind an interface so phones without one work (D17).
 * Implementations must not send anything off the device. Output is untrusted until ExtractionGuard accepts it.
 */
interface OnDeviceLlm {
    suspend fun availability(): LlmAvailability

    suspend fun extract(canonicalText: String, hint: EventType?): LlmExtraction?
}

/**
 * In the coroutine context while the model is asked about one message. The model sets [missed] when it has not tried the
 * message but may later: put off, not downloaded yet, no answer in time, or a failed call. It stays false when the model
 * answered, also when it found nothing, and when the phone has no model.
 */
class ModelRun : AbstractCoroutineContextElement(ModelRun) {
    @Volatile
    var missed = false

    companion object Key : CoroutineContext.Key<ModelRun>
}

sealed interface GuardVerdict {
    data class Accepted(val extraction: FieldExtraction, val droppedFields: List<String>) : GuardVerdict

    /** amount or card_last4 failed, so the whole extraction fails. */
    data class Rejected(val field: String) : GuardVerdict
}

/**
 * D20 and template-format.md 8.4: each value must come from a raw substring present in the canonical text
 * (digit-isolated for numeric types) that converts to exactly the claimed value, using the template engine's
 * conversion functions. A failing amount or card_last4 rejects everything; other failing fields are dropped.
 */
fun interface ExtractionGuard {
    fun check(canonicalText: String, receivedAt: Instant, extraction: LlmExtraction): GuardVerdict
}

// ---------------------------------------------------------------- backend templating

data class TemplateRequest(
    val senderKey: String,
    /** ScrubResult.text, after the user's preview where required (D42). Nothing else about the message is sent. */
    val scrubbedText: String,
    val detectedType: EventType?,
)

sealed interface TemplateBackendResult {
    data class Success(val template: SmsTemplate) : TemplateBackendResult
    data class RateLimited(val retryAfter: Duration?) : TemplateBackendResult
    data class Refused(val reason: String) : TemplateBackendResult
    data class Unavailable(val cause: Throwable?) : TemplateBackendResult
}

data class TemplateSync(val templateSetVersion: Long, val templates: List<SmsTemplate>)

/** The Go API's template endpoints. Wire format: the API spec and template-format.md. */
interface TemplateBackend {
    /** D32: get a template for a scrubbed, unmatched message. */
    suspend fun requestTemplate(request: TemplateRequest): TemplateBackendResult

    /** D49, D52: templates newer than sinceVersion (0 on first launch). */
    suspend fun fetchTemplates(sinceVersion: Long): TemplateSync
}

// ---------------------------------------------------------------- parse pipeline

data class IncomingSms(val senderHeader: String, val body: String, val receivedAt: Instant)

enum class ParseMode {
    /** A new SMS; the user may be prompted. */
    ON_ARRIVAL,

    /** Inbox import or background batch; never prompts. */
    BACKFILL,

    /** Re-running stored messages after new templates arrive (D54); never prompts, never calls the backend. */
    REPARSE,
}

enum class ConsentDecision { ALLOW, DENY, ASK_LATER }

/**
 * D42: decides whether the scrubbed preview of message [id] may be sent. ASK_LATER queues the message with
 * AWAITING_UPLOAD_CONSENT. An approval is for one message and one exact text, never for another message that happens
 * to scrub to the same text.
 */
fun interface UploadConsent {
    suspend fun decide(id: RawSmsId, preview: ScrubResult, senderKey: String, mode: ParseMode): ConsentDecision
}

/**
 * Finds or creates the instrument a parsed message is about (D37), by the rules in the Instrument KDoc.
 * Returns null when the message names no instrument and the issuer has no single obvious one; the message then goes to
 * review (INSTRUMENT_UNKNOWN).
 */
interface InstrumentResolver {
    suspend fun resolve(issuerId: String, extraction: FieldExtraction, seenAt: Instant, from: RawSmsId): Instrument?

    /** The parse that [resolve] gave [instrument] for was saved: a newly created card now prompts the user to map it. */
    fun onSaved(instrument: Instrument) = Unit

    /** The parse that [resolve] gave [instrument] for was refused at the save: a card created for it alone goes again. */
    suspend fun onRefused(instrument: Instrument) = Unit
}

/**
 * FieldExtraction plus instrument to Events. Deterministic, so a rebuild gives the same ids:
 * EventId = "sms:<rawSmsId>:0". occurredAt = txn_date + txn_time in India time when both are present, txn_date at
 * 12:00 India time when only the date is, else receivedAt. Merchant key and category come from MerchantNormaliser.
 * A lounge voucher's benefit type: "international" in the text -> INTERNATIONAL_AIRPORT_LOUNGE, else "rail" ->
 * RAILWAY_LOUNGE, else DOMESTIC_AIRPORT_LOUNGE (case-insensitive); count = voucher_count or 1.
 */
fun interface EventFactory {
    fun build(sms: RawSms, extraction: FieldExtraction, instrument: Instrument, parserVersion: ParserVersion): List<Event>
}

/** Merchant name to merchant key and catalog category (product-scope: categories are inferred from the merchant). */
interface MerchantNormaliser {
    /** Lower case, runs of non-alphanumerics to one space, trimmed. Null for a blank name. */
    fun key(merchant: String?): String?

    /** A key from the catalog's spend_categories, or null when unknown. */
    fun category(merchantKey: String?, vpa: String?): String?
}

enum class IgnoreReason { UNREGISTERED_SENDER, PROMOTIONAL_SENDER, NOT_AN_EVENT, ALREADY_STORED }

sealed interface ParseOutcome {
    /** Nothing stored. */
    data class Ignored(val reason: IgnoreReason) : ParseOutcome

    data class Parsed(
        val rawSmsId: RawSmsId,
        val by: ParsedBy,
        val templateId: String?,
        val events: List<Event>,
    ) : ParseOutcome

    data class Queued(val rawSmsId: RawSmsId, val item: ReviewItem) : ParseOutcome
}

/**
 * D19 order, local first:
 * 1. SenderFilter: unregistered or promotional key -> Ignored, nothing stored.
 * 2. TemplateEngine.match (mode per ParseMode) -> Parsed(TEMPLATE).
 * 3. EventDetector: not a likely event -> Ignored(NOT_AN_EVENT), nothing stored.
 * 4. Store RawSms (status PENDING).
 * 5. OnDeviceLlm when AVAILABLE, then ExtractionGuard -> Parsed(ON_DEVICE_LLM). A model that has not tried the message
 *    yet -> Queued(WAITING_FOR_PHONE_MODEL), and step 6 is not reached.
 * 6. Not in REPARSE mode: Scrubber, UploadConsent, TemplateBackend.requestTemplate, then TemplateEngine.test on the
 *    original -> Parsed(BACKEND_TEMPLATE), and the template is stored as returned, normally status candidate (D55).
 *    A failed test -> Queued(TEMPLATE_TEST_FAILED).
 * 7. Otherwise Queued with the matching ReviewReason.
 * Then InstrumentResolver and EventFactory. Every Parsed outcome stores ParserVersion on the RawSms and, for template
 * matches, updates TemplateLocalState.lastMatchedAt.
 */
interface ParsePipeline {
    suspend fun process(sms: IncomingSms, mode: ParseMode): ParseOutcome

    /** D54: re-run stored messages in mode REPARSE (retired templates tried too, backend never called). */
    suspend fun reparse(ids: List<RawSmsId>): List<ParseOutcome>
}

// ---------------------------------------------------------------- derived views

data class SpendFilter(
    val excludedCategories: Set<String> = emptySet(),
    val eligibleCategories: Set<String> = emptySet(),
    val eligibleMerchants: Set<String> = emptySet(),
    val upiSpendCounts: Boolean = true,
) {
    companion object {
        val ALL = SpendFilter()
    }
}

data class SpendSummary(
    val instrumentId: InstrumentId,
    val window: DateWindow,
    val gross: Paise,
    val refunds: Paise,
    /** max(0, gross - refunds). */
    val net: Paise,
    val spendCount: Int,
    val byRail: Map<Rail, Paise>,
    /** Key null = uncategorised. */
    val byCategory: Map<String?, Paise>,
)

/** Pure. Eligibility rules: catalog-schema.md 4.4. The benefits engine uses netEligibleSpend for gates. */
interface SpendAggregator {
    fun netEligibleSpend(
        events: List<Event>,
        instrumentId: InstrumentId,
        window: DateWindow,
        filter: SpendFilter,
        asOf: LocalDate,
    ): Paise

    fun summarize(events: List<Event>, instrumentId: InstrumentId, window: DateWindow, asOf: LocalDate): SpendSummary
}

/**
 * D46, D47. Pure. Anchor = the latest reading of that kind for the instrument (BalanceUpdate.reading or a
 * balanceAfter on Spend, Refund, PaymentReceived), ordered by (occurredAt, id). Running total = anchor plus the
 * deltas of later events on the same instrument. A later reading simply becomes the new anchor: disagreement is
 * never surfaced to the user.
 */
interface BalanceTracker {
    /** Null when no reading of that kind was ever seen. */
    fun estimate(instrumentId: InstrumentId, kind: BalanceKind, events: List<Event>): BalanceEstimate?

    /** One estimate per (instrument, kind) that has an anchor. */
    fun estimateAll(instruments: List<Instrument>, events: List<Event>): List<BalanceEstimate>
}

/** Statement day as the most common day of month, tolerating drift and month-end clamping; fallback due date minus grace. Pure. */
interface BillingCycleEstimator {
    fun estimate(instrument: Instrument, events: List<Event>, issuer: Issuer?, today: LocalDate): BillingCycleEstimate
}

data class DedupResult(
    /** Input order preserved, duplicates removed. */
    val kept: List<Event>,
    /** Removed event id to the kept event id it duplicates. */
    val duplicateOf: Map<EventId, EventId>,
    /** Balance readings carried by removed events, re-emitted so BalanceTracker still sees them. */
    val readingsFromRemoved: List<Event>,
)

/**
 * D35: one UPI payment can produce several SMS. Pure. Groups Spend, Refund and PaymentReceived events that share
 * (upiRef, event type, amount), upiRef non-null. Keeps one per group: an event on a CREDIT_CARD instrument if there is
 * one (UPI on a RuPay credit card is card spend), else the earliest by (occurredAt, id). Events on archived (hidden)
 * instruments are kept only when the whole group is on archived ones: hidden instruments are left out of every total,
 * so keeping the hidden copy would lose a payment that a visible account also reported.
 * Each removed event that carried balanceAfter is re-emitted as a BalanceUpdate with id "<removed id>#balance".
 */
fun interface UpiDeduplicator {
    fun dedupe(events: List<Event>, instruments: List<Instrument>): DedupResult
}

/** D24: deterministic, no LLM, no clock, no I/O. Semantics and explanation templates: catalog-schema.md section 4. */
fun interface BenefitsEngine {
    fun evaluate(
        catalog: CatalogSnapshot,
        instruments: List<Instrument>,
        /** Statement day per instrument, from BillingCycleEstimator or the user's override. */
        statementDays: Map<InstrumentId, Int>,
        /** Already deduplicated. */
        events: List<Event>,
        asOf: LocalDate,
    ): EntitlementState
}

// ---------------------------------------------------------------- catalog verification

sealed interface SnapshotVerification {
    data class Valid(val snapshot: CatalogSnapshot) : SnapshotVerification
    data class Invalid(val reason: String) : SnapshotVerification
}

/** catalog-schema.md section 6, steps 1 to 7, in order. Holds the app's public keys by key id. */
fun interface SnapshotVerifier {
    fun verify(bytes: ByteArray, envelope: SignatureEnvelope, installedVersion: Long?): SnapshotVerification
}

/** Instrument kind for a template's funding source and captured fields (template-format.md section 4). Null: no instrument field. */
fun instrumentKindOf(fundingSource: FundingSource, fields: ParsedFields): InstrumentKind? = when {
    fundingSource == FundingSource.CREDIT_CARD && fields.cardLast4 != null -> InstrumentKind.CREDIT_CARD
    fundingSource == FundingSource.BANK_ACCOUNT && fields.cardLast4 != null -> InstrumentKind.DEBIT_CARD
    fundingSource == FundingSource.BANK_ACCOUNT && fields.accountSuffix != null -> InstrumentKind.BANK_ACCOUNT
    else -> null
}
