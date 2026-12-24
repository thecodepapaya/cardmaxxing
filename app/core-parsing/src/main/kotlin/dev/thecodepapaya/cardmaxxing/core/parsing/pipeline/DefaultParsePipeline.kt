package dev.thecodepapaya.cardmaxxing.core.parsing.pipeline

import dev.thecodepapaya.cardmaxxing.core.model.EventType
import dev.thecodepapaya.cardmaxxing.core.model.ParseStatus
import dev.thecodepapaya.cardmaxxing.core.model.ParsedBy
import dev.thecodepapaya.cardmaxxing.core.model.ParserVersion
import dev.thecodepapaya.cardmaxxing.core.model.RawSms
import dev.thecodepapaya.cardmaxxing.core.model.RawSmsId
import dev.thecodepapaya.cardmaxxing.core.model.ReviewItem
import dev.thecodepapaya.cardmaxxing.core.model.ReviewReason
import dev.thecodepapaya.cardmaxxing.core.model.TemplateLocalState
import dev.thecodepapaya.cardmaxxing.core.model.catalog.Sender
import dev.thecodepapaya.cardmaxxing.core.model.catalog.SenderKind
import dev.thecodepapaya.cardmaxxing.core.model.template.TemplateStatus
import dev.thecodepapaya.cardmaxxing.core.parsing.detect.SenderLookup
import dev.thecodepapaya.cardmaxxing.core.ports.ConsentDecision
import dev.thecodepapaya.cardmaxxing.core.ports.Detection
import dev.thecodepapaya.cardmaxxing.core.ports.EventDetector
import dev.thecodepapaya.cardmaxxing.core.ports.EventFactory
import dev.thecodepapaya.cardmaxxing.core.ports.ExtractionGuard
import dev.thecodepapaya.cardmaxxing.core.ports.FieldExtraction
import dev.thecodepapaya.cardmaxxing.core.ports.GuardVerdict
import dev.thecodepapaya.cardmaxxing.core.ports.IgnoreReason
import dev.thecodepapaya.cardmaxxing.core.ports.IncomingSms
import dev.thecodepapaya.cardmaxxing.core.ports.InstrumentResolver
import dev.thecodepapaya.cardmaxxing.core.ports.LlmAvailability
import dev.thecodepapaya.cardmaxxing.core.ports.LlmExtraction
import dev.thecodepapaya.cardmaxxing.core.ports.ModelRun
import dev.thecodepapaya.cardmaxxing.core.ports.OnDeviceLlm
import dev.thecodepapaya.cardmaxxing.core.ports.ParseMode
import dev.thecodepapaya.cardmaxxing.core.ports.ParseOutcome
import dev.thecodepapaya.cardmaxxing.core.ports.ParsePipeline
import dev.thecodepapaya.cardmaxxing.core.parsing.scrub.ScrubRules
import dev.thecodepapaya.cardmaxxing.core.ports.ScrubResult
import dev.thecodepapaya.cardmaxxing.core.ports.Scrubber
import dev.thecodepapaya.cardmaxxing.core.ports.SenderFilter
import dev.thecodepapaya.cardmaxxing.core.ports.StoredTemplate
import dev.thecodepapaya.cardmaxxing.core.ports.TemplateBackend
import dev.thecodepapaya.cardmaxxing.core.ports.TemplateBackendResult
import dev.thecodepapaya.cardmaxxing.core.ports.TemplateEngine
import dev.thecodepapaya.cardmaxxing.core.ports.TemplateMode
import dev.thecodepapaya.cardmaxxing.core.ports.TemplateRequest
import dev.thecodepapaya.cardmaxxing.core.ports.UploadConsent
import java.time.Clock
import java.time.Duration
import java.time.Instant
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext

/**
 * The parse order of phone-data-model.md 8.1 (D19), local first:
 *
 * 1. Sender filter: unregistered or promotional -> Ignored, nothing stored.
 * 2. Templates (`NEW` for ON_ARRIVAL and BACKFILL, `REPARSE` for REPARSE) -> Parsed(TEMPLATE).
 * 3. Event detector: not a likely event -> Ignored(NOT_AN_EVENT), nothing stored.
 * 4. Store the RawSms with status PENDING.
 * 5. On-device LLM when [OnDeviceLlm.availability] is AVAILABLE, then the literal-presence [ExtractionGuard] on every
 *    extracted value -> Parsed(ON_DEVICE_LLM). Rejected output is discarded. A model that has not tried the message
 *    yet ([ModelRun.missed]) queues it with WAITING_FOR_PHONE_MODEL and step 6 is not reached, within the limits of
 *    [MAX_NO_ANSWERS] and [MAX_WAIT] (P30).
 * 6. Not in REPARSE: scrub, refuse to upload if the text fails the shared scrubbed-text check ([safeToUpload]), ask
 *    [UploadConsent], ask the [TemplateBackend], test the returned template against the ORIGINAL message, then store it (D55) and parse.
 * 7. Otherwise the review queue, with the matching reason.
 *
 * Then [InstrumentResolver] (null queues INSTRUMENT_UNKNOWN) and [EventFactory]. A Parsed outcome stores the
 * ParserVersion and parsedBy on the RawSms; template matches update the template's local state.
 *
 * Only [ScrubResult.scrubbedText] ever leaves the phone, and only through [TemplateBackend.requestTemplate].
 *
 * Template local state: a match records `lastMatchedAt` through [TemplateLocalState.matched], except for a message
 * received before the template was first stored on this phone (backfill). Recording such a date would put the
 * retirement reference (template-format.md section 10) in the past and could retire a template the moment it is
 * stored; `firstSeenAt` stays the reference instead.
 *
 * Backend templates (step 6): a pass stores the template as returned when its id is new or the returned version is
 * newer than the stored one; otherwise only the local state is updated. A `withdrawn` template is never used
 * (template-format.md section 10; the server never hands one out, server-interfaces.md), so it queues with
 * TEMPLATE_TEST_FAILED without a test, as does a returned version older than a stored withdrawn one.
 *
 * @param llm null on phones without an on-device model (D17).
 * @param pipelineVersion version of this parsing code, recorded in every ParserVersion.
 * @param senderLookup tells a promotional sender from an unregistered one for [IgnoreReason]; without it every
 *   rejected sender is reported as UNREGISTERED_SENDER. Defaults to [senderFilter] when it implements [SenderLookup].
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
    private val senderLookup: SenderLookup? = senderFilter as? SenderLookup,
) : ParsePipeline {

    override suspend fun process(sms: IncomingSms, mode: ParseMode): ParseOutcome {
        val key = senderFilter.normalise(sms.senderHeader)
            ?: return ParseOutcome.Ignored(IgnoreReason.UNREGISTERED_SENDER)
        val sender = senderFilter.accept(sms.senderHeader) ?: return ParseOutcome.Ignored(rejectionReason(key))
        val id = RawSmsIds.of(key, sms.receivedAt, sms.body)
        val existing = store.find(id)
        if (existing != null) {
            if (mode != ParseMode.REPARSE) return ParseOutcome.Ignored(IgnoreReason.ALREADY_STORED)
            return run(existing, sender, mode, stored = true, openItem = store.reviewItem(id))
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
        return run(raw, sender, mode, stored = false, openItem = null)
    }

    /**
     * D54: re-runs stored messages in mode REPARSE. Retired templates are tried too and the backend is never called.
     * Unknown ids, DISMISSED messages and manual parses are skipped, so the result can be shorter than [ids].
     * A message whose sender left the registry is reported as Ignored and left untouched.
     *
     * A PARSED message is only re-parsed in full when the template that parsed it is now `withdrawn` (8.1). Any other
     * PARSED message (on-device LLM, or a template still in force) is replaced only when a template matches now;
     * otherwise it keeps its parse and events and is left out of the result, so a correct parse is never lost to
     * the review queue.
     */
    override suspend fun reparse(ids: List<RawSmsId>): List<ParseOutcome> {
        val out = mutableListOf<ParseOutcome>()
        for (id in ids) {
            val raw = store.find(id) ?: continue
            val item = store.reviewItem(id)
            if (raw.status == ParseStatus.DISMISSED || raw.parsedBy == ParsedBy.MANUAL) continue
            val sender = senderFilter.accept(raw.senderHeader)
            if (sender == null) {
                out += ParseOutcome.Ignored(rejectionReason(raw.senderKey))
                continue
            }
            if (raw.status == ParseStatus.PARSED) {
                val templates = templateRepository.templates()
                if (!parsedByWithdrawnTemplate(raw, templates)) {
                    matchTemplates(raw, sender, TemplateMode.REPARSE, templates, item)?.let { out += it }
                    continue
                }
            }
            out += run(raw, sender, ParseMode.REPARSE, stored = true, openItem = item)
        }
        return out
    }

    /**
     * Runs a stored, unparsed message through the whole order again, backend included: the daily retry of
     * BACKEND_UNAVAILABLE items (mode BACKFILL, never prompts) and the retry after the user approved an upload
     * (mode ON_ARRIVAL). Returns null when the id is unknown or the message is already PARSED or DISMISSED, and, for
     * the daily retry, when the user has said "Not now" to sending it since the batch listed it.
     *
     * Not part of the [ParsePipeline] port in phone-data-model.md section 8 yet; the Android SMS module calls it on
     * this class directly.
     */
    suspend fun retry(id: RawSmsId, mode: ParseMode): ParseOutcome? {
        val raw = store.find(id) ?: return null
        if (raw.status == ParseStatus.PARSED || raw.status == ParseStatus.DISMISSED) return null
        // Read once: a "Not now" after this is seen by the save, which compares with the item this run started from.
        val item = store.reviewItem(id)
        if (mode == ParseMode.BACKFILL && RawSmsStore.declinedSince(item, readItem = null)) return null
        val sender = senderFilter.accept(raw.senderHeader) ?: return ParseOutcome.Ignored(rejectionReason(raw.senderKey))
        return run(raw, sender, mode, stored = true, openItem = item)
    }

    // ---------------------------------------------------------------------------------------------- the order

    /** [openItem] is the message's review item as the caller read it, before anything slow ran. */
    private suspend fun run(raw: RawSms, sender: Sender, mode: ParseMode, stored: Boolean, openItem: ReviewItem?): ParseOutcome {
        val templates = templateRepository.templates()
        val templateMode = if (mode == ParseMode.REPARSE) TemplateMode.REPARSE else TemplateMode.NEW

        // 2. Templates.
        matchTemplates(raw, sender, templateMode, templates, openItem)?.let { return it }

        // 3. Likely event? A message already stored was judged one before; it is not dropped now.
        val canonical = templateEngine.canonicalText(raw.body)
        val detection = detector.detect(raw.senderKey, canonical)
        if (!detection.likelyEvent && !stored) return ParseOutcome.Ignored(IgnoreReason.NOT_AN_EVENT)

        // 4. Store.
        if (!stored) store.insertPending(raw)

        // 5. On-device LLM, guarded.
        var llmRejected = false
        val model = askModel(canonical, detection.type)
        if (model.extraction != null) {
            when (val verdict = attempt { guard.check(canonical, raw.receivedAt, model.extraction) }) {
                is GuardVerdict.Accepted ->
                    return finish(raw, sender, verdict.extraction, ParsedBy.ON_DEVICE_LLM, null, openItem)
                is GuardVerdict.Rejected, null -> llmRejected = true
            }
        }
        val fallbackReason = if (llmRejected) ReviewReason.LLM_GUARD_REJECTED else ReviewReason.BACKEND_UNAVAILABLE
        val open = openItem?.takeIf { it.resolvedAt == null }

        // 7 (REPARSE): never calls the backend; the message keeps its place in the queue.
        if (mode == ParseMode.REPARSE) {
            val reason = open?.reason ?: if (model.missed) ReviewReason.WAITING_FOR_PHONE_MODEL else fallbackReason
            return queue(raw, reason, detection, openItem, countAttempt = reason != ReviewReason.WAITING_FOR_PHONE_MODEL)
        }

        // Local first: a message the phone's model has yet to try goes no further.
        if (model.missed && mayWait(open, noAnswer = model.ready)) {
            return queue(raw, ReviewReason.WAITING_FOR_PHONE_MODEL, detection, openItem, countAttempt = model.ready)
        }

        // 6. Backend templating.
        val scrubbed = attempt { scrubber.scrub(canonical) }
        if (scrubbed == null || !safeToUpload(scrubbed)) return queue(raw, fallbackReason, detection, openItem)

        // A message that was waiting was never offered for sending, so no approval for it can count: now it is offered.
        if (open?.reason == ReviewReason.WAITING_FOR_PHONE_MODEL) {
            return queue(raw, ReviewReason.AWAITING_UPLOAD_CONSENT, detection, openItem)
        }

        when (attempt { consent.decide(raw.id, scrubbed, raw.senderKey, mode) } ?: ConsentDecision.ASK_LATER) {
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
        val known = templates.firstOrNull { it.template.id == template.id }
        val knownWithdrawn = known != null && known.template.status == TemplateStatus.WITHDRAWN &&
            known.template.version >= template.version
        if (template.status == TemplateStatus.WITHDRAWN || knownWithdrawn) {
            return queue(raw, ReviewReason.TEMPLATE_TEST_FAILED, detection, openItem)
        }

        // D43: the template must parse the original message, on the phone, before it is trusted.
        val tested = attempt { templateEngine.test(template, raw.senderHeader, raw.body, raw.receivedAt) }
            ?: return queue(raw, ReviewReason.TEMPLATE_TEST_FAILED, detection, openItem)

        when {
            known == null -> {
                val fresh = TemplateLocalState(templateId = template.id, firstSeenAt = clock.instant(), lastMatchedAt = null)
                templateRepository.saveDirect(template, fresh.afterMatch(raw.receivedAt))
            }
            // Spec 8.1 stores the template as returned: a newer version replaces the stored one, so a later reparse
            // runs the version this message was parsed with. firstSeenAt is kept (it is set once).
            template.version > known.template.version ->
                templateRepository.saveDirect(template, known.state.afterMatch(raw.receivedAt))
            else -> recordMatch(known.state, raw.receivedAt)
        }
        return finish(raw, sender, tested, ParsedBy.BACKEND_TEMPLATE, template.id, openItem)
    }

    /** What step 5 got. [ready]: the model was there to be asked. [missed]: it has not tried the message, but may later. */
    private class ModelResult(val extraction: LlmExtraction?, val ready: Boolean, val missed: Boolean)

    private suspend fun askModel(canonical: String, hint: EventType?): ModelResult {
        val model = llm ?: return ModelResult(null, ready = false, missed = false)
        val run = currentCoroutineContext()[ModelRun] ?: ModelRun()
        return withContext(run) {
            val availability = attempt { model.availability() }
            if (availability == null || availability == LlmAvailability.DOWNLOADABLE) run.missed = true
            val ready = availability == LlmAvailability.AVAILABLE
            val extraction = if (!ready) null else try {
                model.extract(canonical, hint)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                run.missed = true
                null
            }
            ModelResult(extraction, ready, run.missed)
        }
    }

    /**
     * Whether a message the model has not tried waits for it. Only a new message, or one already waiting: one that has
     * moved on does not go back. [noAnswer]: the model was there in this run and gave no answer.
     */
    private fun mayWait(open: ReviewItem?, noAnswer: Boolean): Boolean = when {
        open == null -> true
        open.reason != ReviewReason.WAITING_FOR_PHONE_MODEL -> false
        noAnswer && open.attempts + 1 >= MAX_NO_ANSWERS -> false
        else -> clock.instant().isBefore(open.createdAt.plus(MAX_WAIT))
    }

    /** Step 2: a template match parses the message and records the match in the template's local state. */
    private suspend fun matchTemplates(
        raw: RawSms,
        sender: Sender,
        mode: TemplateMode,
        templates: List<StoredTemplate>,
        openItem: ReviewItem?,
    ): ParseOutcome? {
        val matched = templateEngine.match(raw.senderHeader, raw.body, raw.receivedAt, mode, templates) ?: return null
        templates.firstOrNull { it.template.id == matched.templateId }?.let { recordMatch(it.state, raw.receivedAt) }
        return finish(raw, sender, matched, ParsedBy.TEMPLATE, matched.templateId, openItem)
    }

    private suspend fun recordMatch(state: TemplateLocalState, receivedAt: Instant) {
        val next = state.afterMatch(receivedAt)
        if (next != state) templateRepository.saveState(next)
    }

    private fun parsedByWithdrawnTemplate(raw: RawSms, templates: List<StoredTemplate>): Boolean {
        if (raw.parsedBy != ParsedBy.TEMPLATE && raw.parsedBy != ParsedBy.BACKEND_TEMPLATE) return false
        val id = raw.templateId ?: return false
        return templates.firstOrNull { it.template.id == id }?.template?.status == TemplateStatus.WITHDRAWN
    }

    private suspend fun finish(
        raw: RawSms,
        sender: Sender,
        extraction: FieldExtraction,
        by: ParsedBy,
        templateId: String?,
        openItem: ReviewItem?,
    ): ParseOutcome {
        // The user skipped the message while this run was working on it: that decision stands. Checked before the
        // resolver, which may add a card, and again by the save.
        if (RawSmsStore.settledByUser(store.find(raw.id), readAs = raw)) return ParseOutcome.Ignored(IgnoreReason.ALREADY_STORED)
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
        if (!store.saveParsed(parsed, events, at = now, readAs = raw)) {
            attempt { instrumentResolver.onRefused(instrument) }
            return ParseOutcome.Ignored(IgnoreReason.ALREADY_STORED)
        }
        instrumentResolver.onSaved(instrument)
        return ParseOutcome.Parsed(raw.id, by, templateId, events)
    }

    private suspend fun queue(
        raw: RawSms,
        reason: ReviewReason,
        detection: Detection,
        openItem: ReviewItem?,
        countAttempt: Boolean = true,
    ): ParseOutcome = queue(raw, reason, detection.type, openItem, countAttempt)

    private suspend fun queue(
        raw: RawSms,
        reason: ReviewReason,
        detected: EventType?,
        previous: ReviewItem?,
        countAttempt: Boolean = true,
    ): ParseOutcome {
        val open = previous?.takeIf { it.resolvedAt == null }
        val item = ReviewItem(
            rawSmsId = raw.id,
            reason = reason,
            detectedType = detected ?: open?.detectedType,
            createdAt = open?.createdAt ?: clock.instant(),
            attempts = (open?.attempts ?: 0) + if (countAttempt) 1 else 0,
            resolvedAt = null,
            resolution = null,
        )
        // Still waiting for the phone's model: nothing to write.
        if (item == open && raw.status == ParseStatus.IN_REVIEW) return ParseOutcome.Queued(raw.id, item)
        val queued = raw.copy(status = ParseStatus.IN_REVIEW, parsedBy = null, templateId = null, parserVersion = null)
        // While this run was working, another one parsed the message, or the user skipped it or chose not to send it:
        // that result stands.
        if (!store.saveQueued(queued, item, readAs = raw, readItem = previous)) return ParseOutcome.Ignored(IgnoreReason.ALREADY_STORED)
        return ParseOutcome.Queued(raw.id, item)
    }

    private fun rejectionReason(key: String): IgnoreReason =
        if (senderLookup?.lookup(key)?.kind == SenderKind.PROMOTIONAL) {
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

        /** Runs in which the phone's model was there but gave no answer, after which the message is offered for sending. */
        const val MAX_NO_ANSWERS: Int = 3

        /** How long a message waits for the phone's model before it is offered for sending anyway. */
        val MAX_WAIT: Duration = Duration.ofDays(7)

        /**
         * [TemplateLocalState.matched], except that a message received before the template was first stored leaves the
         * state as it is, so a backfilled match never moves the retirement reference before `firstSeenAt`.
         */
        internal fun TemplateLocalState.afterMatch(receivedAt: Instant): TemplateLocalState =
            if (receivedAt.isBefore(firstSeenAt)) this else matched(receivedAt)

        /**
         * The shared scrubbed-text check (docs/specs/scrub-check.md, D68), the same rules the app's last check before
         * upload and the server apply. Text that fails it is queued for review and never offered for consent.
         */
        fun safeToUpload(result: ScrubResult): Boolean = ScrubRules.shared.check(result.scrubbedText) == null
    }
}
