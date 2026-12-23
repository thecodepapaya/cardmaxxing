package app.cccompare.android.sms

import app.cccompare.core.model.EventType
import app.cccompare.core.model.ParseStatus
import app.cccompare.core.model.ParsedBy
import app.cccompare.core.model.ParserVersion
import app.cccompare.core.model.RawSms
import app.cccompare.core.model.RawSmsId
import app.cccompare.core.model.ReviewItem
import app.cccompare.core.model.ReviewReason
import app.cccompare.core.model.ReviewResolution
import app.cccompare.core.ports.ConsentDecision
import app.cccompare.core.ports.EventDetector
import app.cccompare.core.ports.EventFactory
import app.cccompare.core.ports.ExtractionGuard
import app.cccompare.core.ports.FieldExtraction
import app.cccompare.core.ports.GuardVerdict
import app.cccompare.core.ports.IgnoreReason
import app.cccompare.core.ports.IncomingSms
import app.cccompare.core.ports.InstrumentResolver
import app.cccompare.core.ports.LlmAvailability
import app.cccompare.core.ports.OnDeviceLlm
import app.cccompare.core.ports.ParseMode
import app.cccompare.core.ports.ParseOutcome
import app.cccompare.core.ports.ParsePipeline
import app.cccompare.core.ports.Scrubber
import app.cccompare.core.ports.SenderFilter
import app.cccompare.core.ports.TemplateBackend
import app.cccompare.core.ports.TemplateBackendResult
import app.cccompare.core.ports.TemplateEngine
import app.cccompare.core.ports.TemplateMode
import app.cccompare.core.ports.TemplateRequest
import app.cccompare.core.ports.UploadConsent
import java.time.Clock
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** What [SmsParsePipeline.ingest] did with a message. */
sealed interface IngestResult {
    data class Done(val outcome: ParseOutcome) : IngestResult

    /**
     * No template matched and the detector judged it a likely event: the message is stored PENDING and the slow
     * stages (on-device LLM, backend templating) run later in [SmsBatchWorker].
     */
    data class Deferred(val rawSmsId: RawSmsId) : IngestResult
}

/**
 * The phone's [ParsePipeline] (phone-data-model.md 8.1, D19), local first:
 * sender filter, templates, likely-event detection, store, on-device LLM behind the literal guard (D20), backend
 * templating of the scrubbed text (D32, D41 to D43), review queue. Parsed messages go through [InstrumentResolver]
 * and [EventFactory]; their events replace whatever the message produced before, and the raw SMS records
 * [ParserVersion] and who parsed it (D21).
 *
 * Nothing is stored for an unregistered or promotional sender, or for a message that is not a likely event.
 * The only text that can leave the phone is [Scrubber] output, after [UploadConsent] allows it, and only if no run of
 * 4 or more ASCII digits survived scrubbing.
 */
class SmsParsePipeline(
    private val senderFilter: () -> SenderFilter,
    private val engine: TemplateEngine,
    private val detector: EventDetector,
    private val llm: OnDeviceLlm?,
    private val guard: ExtractionGuard,
    private val scrubber: Scrubber,
    private val consent: UploadConsent,
    private val backend: TemplateBackend?,
    private val resolver: InstrumentResolver,
    private val factory: EventFactory,
    private val store: SmsStore,
    private val templates: SmsTemplateStore,
    private val clock: Clock = Clock.systemUTC(),
) : ParsePipeline {

    private val locks = Array(LOCK_STRIPES) { Mutex() }

    override suspend fun process(sms: IncomingSms, mode: ParseMode): ParseOutcome =
        when (val r = ingest(sms, mode, deferSlowStages = false)) {
            is IngestResult.Done -> r.outcome
            is IngestResult.Deferred -> error("not deferred")
        }

    override suspend fun reparse(ids: List<RawSmsId>): List<ParseOutcome> = ids.map { id ->
        withLock(id) {
            val raw = store.raw(id)
            if (raw == null || raw.status == ParseStatus.DISMISSED || raw.parsedBy == ParsedBy.MANUAL) {
                ParseOutcome.Ignored(IgnoreReason.ALREADY_STORED)
            } else {
                runStored(raw, ParseMode.REPARSE)
            }
        }
    }

    /**
     * Steps 1 to 4 for a new message, then the slow stages unless [deferSlowStages] is set. A message already stored
     * (same RawSmsId) is [IgnoreReason.ALREADY_STORED] and left alone.
     */
    suspend fun ingest(sms: IncomingSms, mode: ParseMode, deferSlowStages: Boolean): IngestResult {
        val sender = when (val d = senderFilter().decide(sms.senderHeader)) {
            is SenderDecision.Rejected -> return IngestResult.Done(ParseOutcome.Ignored(d.reason))
            is SenderDecision.Accepted -> d.sender
        }
        val id = RawSmsIds.of(sender.key, sms.receivedAt, sms.body)
        return withLock(id) {
            if (store.raw(id) != null) return@withLock IngestResult.Done(ParseOutcome.Ignored(IgnoreReason.ALREADY_STORED))
            val pending = RawSms(
                id = id,
                senderHeader = sms.senderHeader,
                senderKey = sender.key,
                receivedAt = sms.receivedAt,
                body = sms.body,
                status = ParseStatus.PENDING,
                parsedBy = null,
                templateId = null,
                parserVersion = null,
                lastParsedAt = null,
            )
            val match = engine.match(sms.senderHeader, sms.body, sms.receivedAt, templateMode(mode), templates.forSender(sender.key))
            if (match != null) {
                store.insertRawIfAbsent(pending)
                return@withLock IngestResult.Done(finish(pending, sender.issuerId, match, ParsedBy.TEMPLATE))
            }
            val canonical = engine.canonicalText(sms.body)
            val detection = detector.detect(sender.key, canonical)
            if (!detection.likelyEvent) return@withLock IngestResult.Done(ParseOutcome.Ignored(IgnoreReason.NOT_AN_EVENT))
            if (!store.insertRawIfAbsent(pending)) {
                return@withLock IngestResult.Done(ParseOutcome.Ignored(IgnoreReason.ALREADY_STORED))
            }
            if (deferSlowStages) return@withLock IngestResult.Deferred(id)
            IngestResult.Done(slowStages(pending, sender.issuerId, canonical, detection.type, mode))
        }
    }

    /**
     * Runs a stored PENDING or IN_REVIEW message through the whole order again in [mode] (templates, LLM, and the
     * backend unless [mode] is REPARSE). Used by the batch worker for deferred messages and backend retries, and by
     * the review screen after the user approves an upload ([consentGiven], D42; never set it for REPARSE).
     */
    suspend fun retryStored(id: RawSmsId, mode: ParseMode, consentGiven: Boolean = false): ParseOutcome = withLock(id) {
        val raw = store.raw(id)
        if (raw == null || raw.status == ParseStatus.PARSED || raw.status == ParseStatus.DISMISSED) {
            ParseOutcome.Ignored(IgnoreReason.ALREADY_STORED)
        } else {
            runStored(raw, mode, consentGiven)
        }
    }

    private suspend fun runStored(raw: RawSms, mode: ParseMode, consentGiven: Boolean = false): ParseOutcome {
        val issuerId = senderFilter().accept(raw.senderHeader)?.issuerId
        val match = engine.match(raw.senderHeader, raw.body, raw.receivedAt, templateMode(mode), templates.forSender(raw.senderKey))
        if (match != null) return finish(raw, issuerId, match, ParsedBy.TEMPLATE)
        val canonical = engine.canonicalText(raw.body)
        val detectedType = detector.detect(raw.senderKey, canonical).type
        return slowStages(raw, issuerId, canonical, detectedType, mode, consentGiven)
    }

    /** Steps 5 to 7: on-device LLM, backend templating (not in REPARSE), review queue. */
    private suspend fun slowStages(
        raw: RawSms,
        issuerId: String?,
        canonical: String,
        detectedType: EventType?,
        mode: ParseMode,
        consentGiven: Boolean = false,
    ): ParseOutcome {
        var llmRejected = false
        if (llm != null && llmAvailability(llm) == LlmAvailability.AVAILABLE) {
            val extraction = nonFatal { llm.extract(canonical, detectedType) }
            if (extraction != null) {
                when (val verdict = guard.check(canonical, raw.receivedAt, extraction)) {
                    is GuardVerdict.Accepted -> return finish(raw, issuerId, verdict.extraction, ParsedBy.ON_DEVICE_LLM)
                    is GuardVerdict.Rejected -> llmRejected = true
                }
            }
        }

        if (mode == ParseMode.REPARSE) return unchangedAfterReparse(raw, detectedType, llmRejected)

        val scrub = scrubber.scrub(canonical)
        if (UNSAFE_DIGITS.containsMatchIn(scrub.scrubbedText)) {
            // The scrubber left a long digit run: refuse to upload (phone-data-model.md 8.1).
            return queue(raw, if (llmRejected) ReviewReason.LLM_GUARD_REJECTED else ReviewReason.UPLOAD_DECLINED, detectedType)
        }
        // consentGiven: the user approved exactly this scrubbed preview on the review screen (D42).
        when (if (consentGiven) ConsentDecision.ALLOW else consent.decide(scrub, raw.senderKey, mode)) {
            ConsentDecision.DENY -> return queue(raw, ReviewReason.UPLOAD_DECLINED, detectedType)
            ConsentDecision.ASK_LATER -> return queue(raw, ReviewReason.AWAITING_UPLOAD_CONSENT, detectedType)
            ConsentDecision.ALLOW -> Unit
        }
        val api = backend ?: return queue(raw, ReviewReason.BACKEND_UNAVAILABLE, detectedType)
        val result = try {
            api.requestTemplate(TemplateRequest(raw.senderKey, scrub.scrubbedText, detectedType))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            TemplateBackendResult.Unavailable(e)
        }
        return when (result) {
            is TemplateBackendResult.Success -> {
                // D43: the returned template must match the original message on the phone before it is trusted.
                val extraction = engine.test(result.template, raw.senderHeader, raw.body, raw.receivedAt)
                if (extraction == null) {
                    queue(raw, ReviewReason.TEMPLATE_TEST_FAILED, detectedType)
                } else {
                    templates.storeCandidate(result.template, clock.instant())
                    finish(raw, issuerId, extraction, ParsedBy.BACKEND_TEMPLATE)
                }
            }
            is TemplateBackendResult.RateLimited,
            is TemplateBackendResult.Refused,
            is TemplateBackendResult.Unavailable,
            -> queue(raw, ReviewReason.BACKEND_UNAVAILABLE, detectedType)
        }
    }

    /** Re-parse found nothing better: an open review item stays as it is; anything else waits as PENDING. */
    private suspend fun unchangedAfterReparse(raw: RawSms, detectedType: EventType?, llmRejected: Boolean): ParseOutcome {
        if (raw.status == ParseStatus.IN_REVIEW) {
            val item = store.reviewItem(raw.id)
            if (item != null && item.resolvedAt == null) return ParseOutcome.Queued(raw.id, item)
        }
        if (llmRejected) return queue(raw, ReviewReason.LLM_GUARD_REJECTED, detectedType)
        if (raw.status != ParseStatus.PENDING || raw.parsedBy != null) {
            // Parsed by a template that has since been withdrawn: its events no longer stand (D54).
            store.replaceEvents(raw.id, emptyList())
            store.updateRaw(raw.copy(status = ParseStatus.PENDING, parsedBy = null, templateId = null, parserVersion = null))
        }
        return ParseOutcome.Ignored(IgnoreReason.ALREADY_STORED)
    }

    private suspend fun finish(raw: RawSms, issuerId: String?, extraction: FieldExtraction, by: ParsedBy): ParseOutcome {
        val now = clock.instant()
        val templateId = if (by == ParsedBy.ON_DEVICE_LLM) null else extraction.templateId
        if (templateId != null) templates.recordMatch(templateId, raw.receivedAt)

        val instrument = issuerId?.let { resolver.resolve(it, extraction, raw.receivedAt, raw.id) }
            ?: return queue(raw, ReviewReason.INSTRUMENT_UNKNOWN, extraction.eventType)

        val version = ParserVersion(PIPELINE_VERSION, templates.templateSetVersion())
        val parsed = raw.copy(
            status = ParseStatus.PARSED,
            parsedBy = by,
            templateId = templateId,
            parserVersion = version,
            lastParsedAt = now,
        )
        val events = factory.build(parsed, extraction, instrument, version)
        store.replaceEvents(raw.id, events)
        store.updateRaw(parsed)
        val open = store.reviewItem(raw.id)
        if (open != null && open.resolvedAt == null) store.resolveReview(raw.id, ReviewResolution.PARSED_BY_NEW_TEMPLATE, now)
        return ParseOutcome.Parsed(raw.id, by, templateId, events)
    }

    private suspend fun queue(raw: RawSms, reason: ReviewReason, detectedType: EventType?): ParseOutcome {
        val now = clock.instant()
        store.replaceEvents(raw.id, emptyList())
        val item = store.enqueueReview(
            ReviewItem(
                rawSmsId = raw.id,
                reason = reason,
                detectedType = detectedType,
                createdAt = now,
                attempts = 1,
                resolvedAt = null,
                resolution = null,
            ),
        )
        store.updateRaw(
            raw.copy(status = ParseStatus.IN_REVIEW, parsedBy = null, templateId = null, parserVersion = null, lastParsedAt = now),
        )
        return ParseOutcome.Queued(raw.id, item)
    }

    private suspend fun llmAvailability(model: OnDeviceLlm): LlmAvailability =
        nonFatal { model.availability() } ?: LlmAvailability.UNAVAILABLE

    private suspend inline fun <T> withLock(id: RawSmsId, block: () -> T): T =
        locks[Math.floorMod(id.value.hashCode(), LOCK_STRIPES)].withLock { block() }

    companion object {
        /** Version of this parsing code (ParserVersion.pipeline). Bump when the pipeline's behaviour changes. */
        const val PIPELINE_VERSION = 1

        private const val LOCK_STRIPES = 32

        /** The API rejects scrubbed text that still holds a run of 4 or more ASCII digits. */
        private val UNSAFE_DIGITS = Regex("[0-9]{4,}")

        private fun templateMode(mode: ParseMode): TemplateMode =
            if (mode == ParseMode.REPARSE) TemplateMode.REPARSE else TemplateMode.NEW

        /** Runs [block]; any failure other than cancellation becomes null (the LLM is optional, D17). */
        private suspend inline fun <T> nonFatal(block: () -> T?): T? = try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
    }
}
