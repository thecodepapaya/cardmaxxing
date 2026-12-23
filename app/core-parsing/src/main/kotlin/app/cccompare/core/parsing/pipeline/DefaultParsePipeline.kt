package app.cccompare.core.parsing.pipeline

import app.cccompare.core.model.EventType
import app.cccompare.core.model.ParseStatus
import app.cccompare.core.model.ParsedBy
import app.cccompare.core.model.ParserVersion
import app.cccompare.core.model.RawSms
import app.cccompare.core.model.RawSmsId
import app.cccompare.core.model.ReviewItem
import app.cccompare.core.model.ReviewReason
import app.cccompare.core.model.ReviewResolution
import app.cccompare.core.model.TemplateLocalState
import app.cccompare.core.model.catalog.Sender
import app.cccompare.core.model.catalog.SenderKind
import app.cccompare.core.model.template.TemplateStatus
import app.cccompare.core.parsing.detect.SenderLookup
import app.cccompare.core.ports.ConsentDecision
import app.cccompare.core.ports.Detection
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
import app.cccompare.core.ports.ScrubResult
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

/**
 * The parse order of phone-data-model.md 8.1 (D19), local first:
 *
 * 1. Sender filter: unregistered or promotional -> Ignored, nothing stored.
 * 2. Templates (`NEW` for ON_ARRIVAL and BACKFILL, `REPARSE` for REPARSE) -> Parsed(TEMPLATE).
 * 3. Event detector: not a likely event -> Ignored(NOT_AN_EVENT), nothing stored.
 * 4. Store the RawSms with status PENDING.
 * 5. On-device LLM when [OnDeviceLlm.availability] is AVAILABLE, then the literal-presence [ExtractionGuard] on every
 *    extracted value -> Parsed(ON_DEVICE_LLM). Rejected or failed output is discarded.
 * 6. Not in REPARSE: scrub, refuse to upload if a run of 4 or more ASCII digits survives, ask [UploadConsent], ask the
 *    [TemplateBackend], test the returned template against the ORIGINAL message, then store it (D55) and parse.
 * 7. Otherwise the review queue, with the matching reason.
 *
 * Then [InstrumentResolver] (null queues INSTRUMENT_UNKNOWN) and [EventFactory]. A Parsed outcome stores the
 * ParserVersion and parsedBy on the RawSms; template matches update the template's local state.
 *
 * Only [ScrubResult.scrubbedText] ever leaves the phone, and only through [TemplateBackend.requestTemplate].
 *
 * @param llm null on phones without an on-device model (D17).
 * @param pipelineVersion version of this parsing code, recorded in every ParserVersion.
 */
class DefaultParsePipeline(
    private val senderFilter: SenderFilter,
    private val templateEngine: TemplateEngine,
    private val templateRepository: TemplateRepository,
    private val detector: EventDetector,
    private val llm: OnDeviceLlm?,
    private val guard: ExtractionGuard,
    private val scrubber: Scrubber,
    private val consent: UploadConsent,
    private val backend: TemplateBackend,
    private val instrumentResolver: InstrumentResolver,
    private val eventFactory: EventFactory,
    private val store: RawSmsStore,
    private val clock: Clock,
    private val pipelineVersion: Int = PIPELINE_VERSION,
) : ParsePipeline {

    override suspend fun process(sms: IncomingSms, mode: ParseMode): ParseOutcome {
        val key = senderFilter.normalise(sms.senderHeader)
            ?: return ParseOutcome.Ignored(IgnoreReason.UNREGISTERED_SENDER)
        val sender = senderFilter.accept(sms.senderHeader) ?: return ParseOutcome.Ignored(rejectionReason(key))
        val id = RawSmsIds.of(key, sms.receivedAt, sms.body)
        val existing = store.find(id)
        if (existing != null) {
            if (mode != ParseMode.REPARSE) return ParseOutcome.Ignored(IgnoreReason.ALREADY_STORED)
            return run(existing, sender, mode, stored = true)
        }
        val raw = RawSms(
            id = id,
            senderHeader = sms.senderHeader,
            senderKey = key,
            receivedAt = sms.receivedAt,
            body = sms.body,
            status = ParseStatus.PENDING,
            parsedBy = null,
            templateId = null,
            parserVersion = null,
            lastParsedAt = null,
        )
        return run(raw, sender, mode, stored = false)
    }

    /**
     * D54: re-runs stored messages in mode REPARSE. Retired templates are tried too and the backend is never called.
     * Unknown ids, DISMISSED messages and manual parses are skipped, so the result can be shorter than [ids].
     * A message whose sender left the registry is reported as Ignored and left untouched.
     */
    override suspend fun reparse(ids: List<RawSmsId>): List<ParseOutcome> {
        val out = mutableListOf<ParseOutcome>()
        for (id in ids) {
            val raw = store.find(id) ?: continue
            if (raw.status == ParseStatus.DISMISSED || raw.parsedBy == ParsedBy.MANUAL) continue
            val sender = senderFilter.accept(raw.senderHeader)
            if (sender == null) {
                out += ParseOutcome.Ignored(rejectionReason(raw.senderKey))
                continue
            }
            out += run(raw, sender, ParseMode.REPARSE, stored = true)
        }
        return out
    }

    /**
     * Runs a stored, unparsed message through the whole order again, backend included: the daily retry of
     * BACKEND_UNAVAILABLE items (mode BACKFILL, never prompts) and the retry after the user approved an upload
     * (mode ON_ARRIVAL). Returns null when the id is unknown or the message is already PARSED or DISMISSED.
     */
    suspend fun retry(id: RawSmsId, mode: ParseMode): ParseOutcome? {
        val raw = store.find(id) ?: return null
        if (raw.status == ParseStatus.PARSED || raw.status == ParseStatus.DISMISSED) return null
        val sender = senderFilter.accept(raw.senderHeader) ?: return ParseOutcome.Ignored(rejectionReason(raw.senderKey))
        return run(raw, sender, mode, stored = true)
    }

    // ---------------------------------------------------------------------------------------------- the order

    private suspend fun run(raw: RawSms, sender: Sender, mode: ParseMode, stored: Boolean): ParseOutcome {
        val templates = templateRepository.templates()
        val templateMode = if (mode == ParseMode.REPARSE) TemplateMode.REPARSE else TemplateMode.NEW
        val openItem = if (stored) store.reviewItem(raw.id) else null

        // 2. Templates.
        val matched = templateEngine.match(raw.senderHeader, raw.body, raw.receivedAt, templateMode, templates)
        if (matched != null) {
            templates.firstOrNull { it.template.id == matched.templateId }?.let {
                templateRepository.saveState(it.state.matched(raw.receivedAt))
            }
            return finish(raw, sender, matched, ParsedBy.TEMPLATE, matched.templateId, openItem)
        }

        // 3. Likely event? A message already stored was judged one before; it is not dropped now.
        val canonical = templateEngine.canonicalText(raw.body)
        val detection = detector.detect(raw.senderKey, canonical)
        if (!detection.likelyEvent && !stored) return ParseOutcome.Ignored(IgnoreReason.NOT_AN_EVENT)

        // 4. Store.
        if (!stored) store.insertPending(raw)

        // 5. On-device LLM, guarded.
        var llmRejected = false
        val model = llm
        if (model != null && attempt { model.availability() } == LlmAvailability.AVAILABLE) {
            val extraction = attempt { model.extract(canonical, detection.type) }
            if (extraction != null) {
                when (val verdict = attempt { guard.check(canonical, raw.receivedAt, extraction) }) {
                    is GuardVerdict.Accepted ->
                        return finish(raw, sender, verdict.extraction, ParsedBy.ON_DEVICE_LLM, null, openItem)
                    is GuardVerdict.Rejected, null -> llmRejected = true
                }
            }
        }
        val fallbackReason = if (llmRejected) ReviewReason.LLM_GUARD_REJECTED else ReviewReason.BACKEND_UNAVAILABLE

        // 7 (REPARSE): never calls the backend; the message keeps its place in the queue.
        if (mode == ParseMode.REPARSE) {
            return queue(raw, openItem?.takeIf { it.resolvedAt == null }?.reason ?: fallbackReason, detection, openItem)
        }

        // 6. Backend templating.
        val scrubbed = attempt { scrubber.scrub(canonical) }
        if (scrubbed == null || !safeToUpload(scrubbed)) return queue(raw, fallbackReason, detection, openItem)

        when (attempt { consent.decide(scrubbed, raw.senderKey, mode) } ?: ConsentDecision.ASK_LATER) {
            ConsentDecision.DENY -> return queue(raw, ReviewReason.UPLOAD_DECLINED, detection, openItem)
            ConsentDecision.ASK_LATER -> return queue(raw, ReviewReason.AWAITING_UPLOAD_CONSENT, detection, openItem)
            ConsentDecision.ALLOW -> Unit
        }

        val request = TemplateRequest(senderKey = raw.senderKey, scrubbedText = scrubbed.scrubbedText, detectedType = detection.type)
        val result = try {
            backend.requestTemplate(request)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            TemplateBackendResult.Unavailable(e)
        }
        val template = (result as? TemplateBackendResult.Success)?.template
            ?: return queue(raw, ReviewReason.BACKEND_UNAVAILABLE, detection, openItem)
        if (template.status == TemplateStatus.WITHDRAWN) {
            return queue(raw, ReviewReason.TEMPLATE_TEST_FAILED, detection, openItem)
        }

        // D43: the template must parse the original message, on the phone, before it is trusted.
        val tested = attempt { templateEngine.test(template, raw.senderHeader, raw.body, raw.receivedAt) }
            ?: return queue(raw, ReviewReason.TEMPLATE_TEST_FAILED, detection, openItem)

        val known = templates.firstOrNull { it.template.id == template.id }
        if (known == null) {
            val fresh = TemplateLocalState(templateId = template.id, firstSeenAt = clock.instant(), lastMatchedAt = null)
            templateRepository.saveDirect(template, fresh.matched(raw.receivedAt))
        } else {
            // Upserts of a known id belong to template sync, which keeps the stored record on conflicts (section 11).
            templateRepository.saveState(known.state.matched(raw.receivedAt))
        }
        return finish(raw, sender, tested, ParsedBy.BACKEND_TEMPLATE, template.id, openItem)
    }

    private suspend fun finish(
        raw: RawSms,
        sender: Sender,
        extraction: FieldExtraction,
        by: ParsedBy,
        templateId: String?,
        openItem: ReviewItem?,
    ): ParseOutcome {
        val instrument = instrumentResolver.resolve(sender.issuerId, extraction, raw.receivedAt, raw.id)
            ?: return queue(raw, ReviewReason.INSTRUMENT_UNKNOWN, extraction.eventType, openItem)
        val now = clock.instant()
        val version = ParserVersion(pipeline = pipelineVersion, templateSet = templateRepository.templateSetVersion())
        val parsed = raw.copy(
            status = ParseStatus.PARSED,
            parsedBy = by,
            templateId = templateId,
            parserVersion = version,
            lastParsedAt = now,
        )
        val events = eventFactory.build(parsed, extraction, instrument, version)
        val resolved = openItem?.takeIf { it.resolvedAt == null }
            ?.copy(resolvedAt = now, resolution = ReviewResolution.PARSED_BY_NEW_TEMPLATE)
        store.saveParsed(parsed, events, resolved)
        return ParseOutcome.Parsed(raw.id, by, templateId, events)
    }

    private suspend fun queue(raw: RawSms, reason: ReviewReason, detection: Detection, openItem: ReviewItem?): ParseOutcome =
        queue(raw, reason, detection.type, openItem)

    private suspend fun queue(raw: RawSms, reason: ReviewReason, detected: EventType?, previous: ReviewItem?): ParseOutcome {
        val open = previous?.takeIf { it.resolvedAt == null }
        val item = ReviewItem(
            rawSmsId = raw.id,
            reason = reason,
            detectedType = detected ?: open?.detectedType,
            createdAt = open?.createdAt ?: clock.instant(),
            attempts = (open?.attempts ?: 0) + 1,
            resolvedAt = null,
            resolution = null,
        )
        val queued = raw.copy(status = ParseStatus.IN_REVIEW, parsedBy = null, templateId = null, parserVersion = null)
        store.saveQueued(queued, item)
        return ParseOutcome.Queued(raw.id, item)
    }

    private fun rejectionReason(key: String): IgnoreReason =
        if ((senderFilter as? SenderLookup)?.lookup(key)?.kind == SenderKind.PROMOTIONAL) {
            IgnoreReason.PROMOTIONAL_SENDER
        } else {
            IgnoreReason.UNREGISTERED_SENDER
        }

    /** A failing optional collaborator (model, guard, consent prompt) must not lose the message: treat it as "no". */
    private suspend fun <T> attempt(block: suspend () -> T): T? =
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }

    companion object {
        /** Bump when the behaviour of this pipeline or the template engine changes (ParserVersion.pipeline). */
        const val PIPELINE_VERSION: Int = 1

        private val FOUR_DIGITS = Regex("[0-9]{4}")

        /** The API rejects scrubbed text with a run of 4 or more ASCII digits; the phone refuses to send it at all. */
        fun safeToUpload(result: ScrubResult): Boolean = !FOUR_DIGITS.containsMatchIn(result.scrubbedText)
    }
}
