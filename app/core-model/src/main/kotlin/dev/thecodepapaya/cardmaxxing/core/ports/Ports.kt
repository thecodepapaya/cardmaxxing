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
import dev.thecodepapaya.cardmaxxing.core.model.catalog.SenderKind
import dev.thecodepapaya.cardmaxxing.core.model.template.SmsTemplate
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlin.time.Duration

// ---------------------------------------------------------------- sender filter

/**
 * A raw header split by template-format.md 5.1. [key] is the normalised sender id. [category] is the DLT suffix
 * letter the operator added ('S', 'T', 'P', 'G' or any other single letter), upper case, or null when there was none.
 */
data class SenderHeader(val key: String, val category: Char?)

/** How the phone knows a sender (8.5). */
enum class SenderStanding {
    /** In the installed catalog's sender registry, kind transactional or service. */
    LISTED,

    /** Not in the catalog, but named by a template the phone holds that is not withdrawn. */
    TEMPLATE,

    /** Two of its messages passed the admission gate; remembered on this phone. */
    LEARNED,

    /** In neither the catalog, a template nor the bank-sender list, but the pack's wallet list has it (P95). Only a message that names the wallet is read; every other one is dropped in memory. */
    WALLET,

    /** In none of these, but the operators' header list registers the header to a bank (the bank-sender list, D104), or the catalog lists it as promotional (P89). Read from its first message; each is tested as a learned sender's is. */
    BANK_LIST,
}

sealed interface SenderVerdict {
    /**
     * In the phone's directory. [issuerKey] is the catalog issuer id for LISTED; for any other standing the issuer id the
     * bank-sender list gives the header, else IssuerKeys.forSender(key).
     */
    data class Known(val key: String, val standing: SenderStanding, val issuerKey: String) : SenderVerdict

    /** A business header in no directory. The body decides (AdmissionGate); nothing is stored unless it passes. */
    data class Unknown(val key: String, val category: Char?) : SenderVerdict

    /** Never read further and never stored. */
    data class Rejected(val reason: IgnoreReason) : SenderVerdict
}

/**
 * The phone's sender directory (D18 as revised by P34): catalog registry, template senders, learned senders and the bank-sender list.
 * Decides from the header alone; it never sees a message body. Rules: 8.5.
 */
interface SenderFilter {
    /**
     * template-format.md 5.1 with the suffix letter kept, or null when the header does not normalise.
     *
     * Transitional default (removed with [accept]): the key from [normalise], with no suffix letter. An implementation
     * must override [parse] or [normalise]; each default calls the other.
     */
    fun parse(header: String): SenderHeader? = normalise(header)?.let { SenderHeader(it, null) }

    /** Normalised key for a raw header, or null if it does not normalise. */
    fun normalise(header: String): String? = parse(header)?.key

    /**
     * Transitional default (removed with [accept]): the behaviour before P34, a sender [accept] returns is
     * Known(LISTED) under its catalog issuer and every other header is Rejected(UNREGISTERED_SENDER). An implementation
     * must override [classify] or [accept]; each default calls the other.
     */
    @Suppress("DEPRECATION")
    fun classify(header: String): SenderVerdict =
        accept(header)?.let { SenderVerdict.Known(it.key, SenderStanding.LISTED, it.issuerId) }
            ?: SenderVerdict.Rejected(IgnoreReason.UNREGISTERED_SENDER)

    /**
     * The registry entry if the sender is registered and not promotional; null means ignore and never store.
     *
     * Kept only until every caller has moved to [classify]. The default answers from [classify]: a Known sender gives an
     * entry with its key and issuer key (kind TRANSACTIONAL, whatever the catalog says), anything else null.
     */
    @Deprecated("Use classify(header); accept goes when the SMS wiring has moved (P34).", ReplaceWith("classify(header)"))
    fun accept(header: String): Sender? =
        (classify(header) as? SenderVerdict.Known)?.let { Sender(it.key, it.issuerKey, SenderKind.TRANSACTIONAL) }
}

/**
 * The body test for a sender in no directory (8.5): a money figure, a completed-transaction verb and a masked
 * instrument tail, and none of the OTP, promotional, failed or not-yet-happened shapes. Pure, in memory, no I/O.
 */
fun interface AdmissionGate {
    fun admits(canonicalText: String): Boolean

    /**
     * The test every message of a LEARNED or BANK_LIST sender passes, or it is not kept: what [admits] asks for, or a
     * bill or balance of a card or account. A learned sender may be a shop, and a bank also writes about loans and
     * deposits, so being known opens nothing by itself.
     */
    fun admitsFromLearned(canonicalText: String): Boolean = admits(canonicalText)
}

/** Remembers senders two admitted messages have confirmed (table learned_senders). Phone-only; never synced or sent. */
interface LearnedSenders {
    /** The senders the phone reads. One that is refused ([isRefused]) is not among them. */
    suspend fun keys(): Set<String>

    /**
     * True for a sender whose card the user has hidden (8.5, "Refused senders"): nothing new it sends is read or kept, for
     * as long as the card is hidden.
     */
    suspend fun isRefused(key: String): Boolean = false

    /** Adds [key] or counts one more message for it. Returns true when the key is new. */
    suspend fun learn(key: String, seenAt: Instant): Boolean
}

// ---------------------------------------------------------------- parsed fields

/**
 * Typed field values, named and converted exactly as template-format.md section 7 says
 * (amounts in hundredths of the currency unit, dates "YYYY-MM-DD" parsed to LocalDate, times "HH:MM:SS").
 * Absent fields are null. Produced by a template match, the structural extractor or the on-device LLM.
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
    /** Wallets only: the message says that the provider gave this money ([PaymentReceived.promotional]). */
    val promotional: Boolean = false,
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
 * Postcondition the pipeline checks before upload: the text passes the shared scrubbed-text check (scrub-check.md), the
 * same rules the API applies.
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

/**
 * Deterministic field extraction with no bank names and no model (8.6, P35). Returns claims in the on-device LLM's
 * shape, each with the raw substring it was read from, so the same ExtractionGuard enforces literal presence (D20).
 * Null when the message is not one of its types or is not unambiguous; the pipeline then goes on to the model.
 * Pure, no I/O, no clock other than [receivedAt].
 */
fun interface StructuralExtractor {
    fun extract(canonicalText: String, receivedAt: Instant, hint: EventType?): LlmExtraction?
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

/** The Go API's template endpoint (D32): a template for a scrubbed, unmatched message. Wire format: the API spec and template-format.md. */
fun interface TemplateBackend {
    suspend fun requestTemplate(request: TemplateRequest): TemplateBackendResult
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

/** What a message proves about the card or account it prints, for the bank of its sender (8.7, "Founding an account", P103). Strongest first. */
enum class EndingProof {
    /** It is the user's there: the message may found it. */
    OWN,

    /** It may be the user's or whoever was paid: filed on one that is known, never founding one. */
    UNPROVEN,

    /** It is the other party's, or at another bank: nothing is filed on it. */
    OTHERS,
}

/** What the user answered to "Is this your account?" (8.7, P105). */
fun interface AccountAnswers {
    /**
     * True when the user said that the account printed as [ending] in messages of [senderKey], under issuer key [issuerId], is theirs:
     * then an [EndingProof.UNPROVEN] message about it counts as [EndingProof.OWN].
     */
    suspend fun isMine(senderKey: String, issuerId: String, ending: String): Boolean
}

/**
 * Finds or creates the instrument a parsed message is about (D37), by the rules in the Instrument KDoc.
 * Returns null when the message names no instrument and the issuer has no single obvious one; the message then goes to
 * review (INSTRUMENT_UNKNOWN). [issuerId] is the issuer key of SenderVerdict.Known: a catalog id or "sender:<KEY>".
 * Which existing card a message joins, and when a new one is made: 8.7. [EndingProof] says whether the message may make one;
 * null too when it may not and the ending is not known.
 */
interface InstrumentResolver {
    suspend fun resolve(issuerId: String, extraction: FieldExtraction, seenAt: Instant, from: RawSmsId, proof: EndingProof): Instrument?

    /**
     * Finds or creates the one wallet of a provider on the wallet list (P95), hidden or not, for a message that is about it.
     * It takes [providerName] when the list has renamed the provider. [onSaved] and [onRefused] follow it as they follow [resolve].
     */
    suspend fun wallet(providerId: String, providerName: String, seenAt: Instant, from: RawSmsId): Instrument

    /**
     * The parse that [resolve] gave [instrument] for was saved: a newly created card now prompts the user to map it. True when it is
     * new, or known by a longer ending since: messages that were refused for want of it can be read again.
     */
    fun onSaved(instrument: Instrument): Boolean = false

    /** The parse that [resolve] gave [instrument] for was refused at the save: a card created for it alone goes again. */
    suspend fun onRefused(instrument: Instrument) = Unit

    /**
     * True when nothing [senderKey] wrote counts on a card here (8.7, "Own reports"): it is not the bank of any of them, as
     * far as the phone can tell. True for a sender with no event, unless a card is known by it.
     */
    suspend fun reportsNoCard(senderKey: String): Boolean = false
}

/**
 * FieldExtraction plus instrument to Events. Deterministic, so a rebuild gives the same ids:
 * EventId = "sms:<rawSmsId>:0". occurredAt = txn_date + txn_time in India time, the end of txn_date
 * when there is no time, and never later than receivedAt, which it is when there is no date. Merchant key and category come from MerchantNormaliser.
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

/**
 * UNREGISTERED_SENDER: a header that does not normalise or has no letter (a personal number), or a business header in
 * no directory whose message failed the admission gate. PROMOTIONAL_SENDER: suffix P.
 * SENDER_NOT_CONFIRMED: the first message of a new sender to pass the gate; the message is stored
 * once and nothing is read from it until a second, different one passes too; it is deleted after 45 days (8.5).
 */
enum class IgnoreReason { UNREGISTERED_SENDER, PROMOTIONAL_SENDER, NOT_AN_EVENT, ALREADY_STORED, SENDER_NOT_CONFIRMED }

sealed interface ParseOutcome {
    /** Nothing stored, except for SENDER_NOT_CONFIRMED. */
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
 * 1. SenderFilter.classify: Rejected -> Ignored, nothing stored. Unknown -> AdmissionGate on the canonical text:
 *    fail -> Ignored(UNREGISTERED_SENDER), nothing stored; pass -> LearnedSenders.learn, and the sender is Known
 *    (LEARNED) from here on.
 * 2. TemplateEngine.match (mode per ParseMode) -> Parsed(TEMPLATE).
 * 3. EventDetector: not a likely event -> Ignored(NOT_AN_EVENT), nothing stored.
 * 4. Store RawSms (status PENDING).
 * 5. StructuralExtractor, then ExtractionGuard -> Parsed(STRUCTURAL). Null or rejected: go on.
 * 6. OnDeviceLlm when AVAILABLE, then ExtractionGuard -> Parsed(ON_DEVICE_LLM). A model that has not tried the message
 *    yet -> Queued(WAITING_FOR_PHONE_MODEL), and step 7 is not reached.
 * 7. Not in REPARSE mode: Scrubber, UploadConsent, TemplateBackend.requestTemplate, then TemplateEngine.test on the
 *    original -> Parsed(BACKEND_TEMPLATE), and the template is stored as returned, normally status candidate (D55).
 *    A failed test -> Queued(TEMPLATE_TEST_FAILED).
 * 8. Otherwise Queued with the matching ReviewReason.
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
 * balanceAfter on Spend, Refund, PaymentReceived), ordered by (occurredAt, the message's arrival, id). Running total = anchor plus the
 * deltas of later events on the same instrument. A later reading simply becomes the new anchor: disagreement is
 * never surfaced to the user.
 */
interface BalanceTracker {
    /**
     * Null when no reading of that kind was ever seen. Credits that ran out before [today] are taken off (8.2, "Money that
     * runs out"); with none given nothing has run out, which is enough for a caller that wants the anchor or a limit.
     */
    fun estimate(instrumentId: InstrumentId, kind: BalanceKind, events: List<Event>, today: LocalDate? = null): BalanceEstimate?

    /** One estimate per (instrument, kind) that has an anchor. */
    fun estimateAll(instruments: List<Instrument>, events: List<Event>, today: LocalDate? = null): List<BalanceEstimate>
}

/** Statement day as the most common day of month, tolerating drift and month-end clamping; fallback due date minus grace. Pure. */
interface BillingCycleEstimator {
    fun estimate(instrument: Instrument, events: List<Event>, issuer: Issuer?, today: LocalDate): BillingCycleEstimate
}

data class DedupResult(
    /** Input order preserved, duplicates removed. From CountedEvents, a debit that is an own transfer is an OwnTransfer, and a card payment into the user's own wallet has Spend.loadedTo (8.2). */
    val kept: List<Event>,
    /** Removed event id to the kept event id it duplicates. */
    val duplicateOf: Map<EventId, EventId>,
    /** Balance readings carried by removed events, re-emitted so BalanceTracker still sees them. */
    val readingsFromRemoved: List<Event>,
)

/**
 * D35: one UPI payment can produce several SMS. Pure. Groups Spend, Refund and PaymentReceived events that share
 * (upiRef, event type, amount), upiRef non-null. Keeps one per group: an event on a CREDIT_CARD instrument if there is
 * one (UPI on a RuPay credit card is card spend), else the earliest by (occurredAt, arrival, id). Events on
 * instruments that are in no rupee total (`Instrument.leftOut`: hidden, or of another country) are kept only when the whole
 * group is on such ones: keeping that copy would lose a payment that a counted account also reported.
 * Each removed event that carried balanceAfter is re-emitted as a BalanceUpdate with id "<removed id>#balance".
 */
fun interface UpiDeduplicator {
    fun dedupe(events: List<Event>, instruments: List<Instrument>): DedupResult
}

/**
 * Where an SMS-derived event came from. [listed]: a catalog installed on this phone lists, or once listed, the sender; false
 * for a TEMPLATE or LEARNED one (8.5).
 */
data class EventOrigin(val senderKey: String, val listed: Boolean, val receivedAt: Instant)

/**
 * P34: once any business sender can be admitted, a shop or payment app may report a payment the bank also reports.
 * Pure. Runs after UpiDeduplicator, on what it kept. Groups Spend, Refund and PaymentReceived events with an origin
 * that share (instrumentId, event type, amount), come from different sender keys of which at least one is not listed,
 * and whose messages arrived within 10 minutes of each other (chained: each within 10 minutes of the one before, by
 * receivedAt). Keeps one per group: an event from a listed sender if there is one, else the earliest by
 * (receivedAt, id). Two listed senders are never grouped, so curated banks behave as before. Two events that both
 * carry a upiRef and disagree are never grouped. Removed events' balanceAfter is re-emitted as in UpiDeduplicator.
 */
fun interface CrossSenderDeduplicator {
    fun dedupe(events: List<Event>, originOf: (EventId) -> EventOrigin?): DedupResult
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

/** Instrument kind for a template's funding source and captured fields (template-format.md section 4). Null: no instrument field. */
fun instrumentKindOf(fundingSource: FundingSource, fields: ParsedFields): InstrumentKind? = when {
    fundingSource == FundingSource.CREDIT_CARD && fields.cardLast4 != null -> InstrumentKind.CREDIT_CARD
    fundingSource == FundingSource.BANK_ACCOUNT && fields.cardLast4 != null -> InstrumentKind.DEBIT_CARD
    fundingSource == FundingSource.BANK_ACCOUNT && fields.accountSuffix != null -> InstrumentKind.BANK_ACCOUNT
    else -> null
}

/** A reference rate: [micros] millionths of a rupee for one unit, of the day [on]. */
data class FxRate(val micros: Long, val on: LocalDate)

/** Daily reference rates to the rupee, from a public table held on the phone (data-pack.md section 15). */
interface FxRates {
    /** The rate of [currency] (ISO 4217) on that day or the last one shortly before it, or null when there is none. */
    fun latest(currency: String, onOrBefore: LocalDate): FxRate?
}
