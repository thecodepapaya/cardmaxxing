package dev.thecodepapaya.cardmaxxing.core.parsing.pipeline

import dev.thecodepapaya.cardmaxxing.core.model.EventType
import dev.thecodepapaya.cardmaxxing.core.model.Instrument
import dev.thecodepapaya.cardmaxxing.core.model.IssuerKeys
import dev.thecodepapaya.cardmaxxing.core.model.ParseStatus
import dev.thecodepapaya.cardmaxxing.core.model.ParsedBy
import dev.thecodepapaya.cardmaxxing.core.model.ParserVersion
import dev.thecodepapaya.cardmaxxing.core.model.RawSms
import dev.thecodepapaya.cardmaxxing.core.model.RawSmsId
import dev.thecodepapaya.cardmaxxing.core.model.ReviewItem
import dev.thecodepapaya.cardmaxxing.core.model.ReviewReason
import dev.thecodepapaya.cardmaxxing.core.model.TemplateLocalState
import dev.thecodepapaya.cardmaxxing.core.model.UnprovenAccount
import dev.thecodepapaya.cardmaxxing.core.model.pack.WalletDirectory
import dev.thecodepapaya.cardmaxxing.core.model.template.TemplateStatus
import dev.thecodepapaya.cardmaxxing.core.parsing.detect.BankNames
import dev.thecodepapaya.cardmaxxing.core.parsing.detect.Lexicon
import dev.thecodepapaya.cardmaxxing.core.parsing.detect.PrintedEnding
import dev.thecodepapaya.cardmaxxing.core.parsing.rules.Wording
import dev.thecodepapaya.cardmaxxing.core.parsing.scrub.ScrubRules
import dev.thecodepapaya.cardmaxxing.core.parsing.wallet.Wallets
import dev.thecodepapaya.cardmaxxing.core.ports.AccountAnswers
import dev.thecodepapaya.cardmaxxing.core.ports.AdmissionGate
import dev.thecodepapaya.cardmaxxing.core.ports.ConsentDecision
import dev.thecodepapaya.cardmaxxing.core.ports.Detection
import dev.thecodepapaya.cardmaxxing.core.ports.EndingProof
import dev.thecodepapaya.cardmaxxing.core.ports.EventDetector
import dev.thecodepapaya.cardmaxxing.core.ports.EventFactory
import dev.thecodepapaya.cardmaxxing.core.ports.ExtractionGuard
import dev.thecodepapaya.cardmaxxing.core.ports.FieldExtraction
import dev.thecodepapaya.cardmaxxing.core.ports.GuardVerdict
import dev.thecodepapaya.cardmaxxing.core.ports.IgnoreReason
import dev.thecodepapaya.cardmaxxing.core.ports.IncomingSms
import dev.thecodepapaya.cardmaxxing.core.ports.InstrumentResolver
import dev.thecodepapaya.cardmaxxing.core.ports.LearnedSenders
import dev.thecodepapaya.cardmaxxing.core.ports.LlmAvailability
import dev.thecodepapaya.cardmaxxing.core.ports.LlmExtraction
import dev.thecodepapaya.cardmaxxing.core.ports.ModelRun
import dev.thecodepapaya.cardmaxxing.core.ports.OnDeviceLlm
import dev.thecodepapaya.cardmaxxing.core.ports.ParseMode
import dev.thecodepapaya.cardmaxxing.core.ports.ParseOutcome
import dev.thecodepapaya.cardmaxxing.core.ports.ParsePipeline
import dev.thecodepapaya.cardmaxxing.core.ports.ScrubResult
import dev.thecodepapaya.cardmaxxing.core.ports.Scrubber
import dev.thecodepapaya.cardmaxxing.core.ports.SenderFilter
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
import dev.thecodepapaya.cardmaxxing.core.ports.instrumentKindOf
import java.time.Clock
import java.time.Duration
import java.time.Instant
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext

/**
 * The parse order of phone-data-model.md 8.1 (D19), local first:
 *
 * 1. Sender admission (8.5, P34), from [SenderFilter.classify]. Rejected (a personal number, a promotional sender) ->
 *    Ignored, nothing stored, body never read. Known -> on, under the verdict's issuer key; a LEARNED or BANK_LIST sender's message
 *    first has to pass [AdmissionGate.admitsFromLearned], else Ignored(NOT_AN_EVENT), nothing stored. Unknown (a
 *    business header in no directory) -> [AdmissionGate.admits] on the canonical text, in memory: fail ->
 *    Ignored(UNREGISTERED_SENDER), nothing stored, logged or counted. Pass, and no other stored message of the sender
 *    with another text passes too -> the message is stored PENDING (once, however often it repeats) and held:
 *    Ignored(SENDER_NOT_CONFIRMED), with no card, no event, no model, no upload. Pass with such a message -> the sender is confirmed: [LearnedSenders.learn],
 *    this message goes on under the issuer key `sender:<KEY>`, and then the held ones do.
 *    A message from a header of the wallet list that names a wallet ([wallets], P95) is the wallet's: [dev.thecodepapaya.cardmaxxing.core.parsing.wallet.WalletMessageReader] reads
 *    it, and it goes straight to [InstrumentResolver.wallet] and the [EventFactory], past every step below. One the reader
 *    cannot read is dropped, and so is whatever else a header writes that is no bank's: not stored, held, queued or sent.
 * 2. Templates (`NEW` for ON_ARRIVAL and BACKFILL, `REPARSE` for REPARSE) -> Parsed(TEMPLATE).
 * 3. Event detector: not a likely event -> Ignored(NOT_AN_EVENT), nothing stored. Money moved in a wallet the list does
 *    not have is none ([dev.thecodepapaya.cardmaxxing.core.parsing.wallet.UnlistedWallet]): no card or account is in it, so nothing could file it. One stored before goes too.
 * 4. Store the RawSms with status PENDING.
 * 5. [StructuralExtractor] (8.6, P35), in every mode, the inbox backfill included, then the same literal-presence
 *    [ExtractionGuard] -> Parsed(STRUCTURAL), no template id. Null, rejected or failing: go on.
 * 6. On-device LLM when [OnDeviceLlm.availability] is AVAILABLE, then the [ExtractionGuard] on every extracted value
 *    -> Parsed(ON_DEVICE_LLM). Rejected output is discarded. A model that has not tried the message yet
 *    ([ModelRun.missed]) queues it with WAITING_FOR_PHONE_MODEL and step 7 is not reached, within the limits of
 *    [MAX_NO_ANSWERS] and [MAX_WAIT] (P30).
 * 7. Not in REPARSE: scrub, refuse to upload if the text fails the scrubbed-text check of the active pack ([scrubRules], docs/specs/scrub-check.md), ask
 *    [UploadConsent], ask the [TemplateBackend], test the returned template against the ORIGINAL message, then store it (D55) and parse.
 * 8. Otherwise the review queue, with the matching reason.
 *
 * Then [InstrumentResolver] (null queues INSTRUMENT_UNKNOWN) and [EventFactory]. A Parsed outcome stores the
 * ParserVersion and parsedBy on the RawSms; template matches update the template's local state.
 *
 * Only [ScrubResult.scrubbedText] ever leaves the phone, and only through [TemplateBackend.requestTemplate], after
 * [UploadConsent] allowed it. Steps 1 to 6 send nothing. A LEARNED or BANK_LIST sender is treated like any other from step 2 on,
 * except that before step 7 a message no step could read is dropped when the sender's word counts on no card, also when
 * nothing was ever read of it ([InstrumentResolver.reportsNoCard]); nothing of its that fails the body test gets that far.
 * A sender whose card the user hid is refused in step 1 ([LearnedSenders.isRefused]).
 *
 * Step 1 is the same for a new message, a re-parse and a retry. A stored message whose sender is now Rejected, or
 * Unknown and not admitted by the gate, is reported as Ignored and left untouched.
 *
 * Template local state: a match records `lastMatchedAt` through [TemplateLocalState.matched], except for a message
 * received before the template was first stored on this phone (backfill). Recording such a date would put the
 * retirement reference (template-format.md section 10) in the past and could retire a template the moment it is
 * stored; `firstSeenAt` stays the reference instead.
 *
 * Backend templates (step 7): a pass stores the template as returned when its id is new or the returned version is
 * newer than the stored one; otherwise only the local state is updated. A `withdrawn` template is never used
 * (template-format.md section 10; the server never hands one out, server-interfaces.md), so it queues with
 * TEMPLATE_TEST_FAILED without a test, as does a returned version older than a stored withdrawn one.
 *
 * @param llm null on phones without an on-device model (D17).
 * @param pipelineVersion version of this parsing code, recorded in every ParserVersion.
 * @param admissionGate the body test for an Unknown sender and, more widely, for a LEARNED or BANK_LIST one. Admission needs both
 *   this and [learnedSenders]; with either null an Unknown sender is ignored, as every unlisted sender was before P34.
 * @param learnedSenders where a confirmed sender is remembered. A failure to remember is thrown, not swallowed: the
 *   message is not stored yet, and the caller tries it again.
 * @param structural step 5; null skips it.
 * @param wallets the active pack's wallets and which of them the user hid, asked for at each message.
 * @param bankNames the active pack's names of banks, for an account printed beside another bank's ([EndingOwner][dev.thecodepapaya.cardmaxxing.core.parsing.detect.EndingOwner]).
 * @param accountAnswers what the user said of accounts no message had proven (8.7, P105): a yes counts as proof.
 * @param scrubRules the active pack's rules, asked for at each upload check. When they cannot be read the text fails the check.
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
    private val admissionGate: AdmissionGate? = null,
    private val learnedSenders: LearnedSenders? = null,
    private val structural: StructuralExtractor? = null,
    private val scrubRules: () -> ScrubRules,
    private val wording: () -> Wording,
    private val wallets: () -> Wallets = { Wallets.NONE },
    private val bankNames: () -> BankNames = { BankNames.NONE },
    private val accountAnswers: AccountAnswers = AccountAnswers { _, _, _ -> false },
) : ParsePipeline {
    override suspend fun process(sms: IncomingSms, mode: ParseMode): ParseOutcome {
        // 1. Sender admission. Nothing is read from the store, and nothing written, for a sender that is not admitted.
        val admission = admit(sms.senderHeader, sms.body, sms.receivedAt, stored = null, reread = mode == ParseMode.REPARSE)
        val key = when (admission) {
            is Admission.Refused -> return ParseOutcome.Ignored(admission.reason)
            is Admission.Admitted -> admission.key
            is Admission.OfWallet -> admission.key
        }
        val id = RawSmsIds.of(key, sms.receivedAt, sms.body)
        val existing = store.find(id)
        if (existing != null && mode != ParseMode.REPARSE) return ParseOutcome.Ignored(IgnoreReason.ALREADY_STORED)
        val raw = existing ?: RawSms(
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
        val sender = when (admission) {
            is Admission.OfWallet -> return saveOfWallet(raw, admission)
            is Admission.Admitted -> admission
            is Admission.Refused -> error("returned above")
        }
        val held = if (sender.confirmed) emptyList() else {
            // Asked before anything is kept, as step 3 does for every other message.
            if (existing == null && !detector.detect(key, templateEngine.canonicalText(sms.body)).likelyEvent) {
                return ParseOutcome.Ignored(IgnoreReason.NOT_AN_EVENT)
            }
            confirm(raw) ?: run {
                // The same text once more confirms nothing, so it is not kept a second time either.
                if (existing == null && !alreadyHeld(raw)) store.insertPending(raw)
                return ParseOutcome.Ignored(IgnoreReason.SENDER_NOT_CONFIRMED)
            }
        }
        return runWithHeld(raw, held, sender, mode, stored = existing != null, openItem = if (existing != null) store.reviewItem(id) else null)
    }

    /**
     * Whether the sender of [raw], a message that passed the gate, is confirmed by another stored message of its own with
     * another text that passes too (8.5): one message, however often it is repeated, never opens a card. When it is, the
     * sender is remembered and the result is its messages that were held until now; null when it is not.
     */
    private suspend fun confirm(raw: RawSms): List<RawSms>? {
        val gate = admissionGate ?: return null
        val text = templateEngine.canonicalText(raw.body)
        val others = store.fromSender(raw.senderKey).filter { it.id != raw.id }
        if (others.none { other -> templateEngine.canonicalText(other.body).let { it != text && gate.admits(it) } }) return null
        // Remembered before the message is stored, so that everything read has a known sender.
        learnedSenders?.learn(raw.senderKey, raw.receivedAt)
        return others.filter { it.status == ParseStatus.PENDING }
    }

    private suspend fun alreadyHeld(raw: RawSms): Boolean {
        val text = templateEngine.canonicalText(raw.body)
        return store.fromSender(raw.senderKey).any { templateEngine.canonicalText(it.body) == text }
    }

    /** Runs [raw], and the messages [held] until it confirmed their sender. */
    private suspend fun runWithHeld(
        raw: RawSms, held: List<RawSms>, sender: Admission.Admitted, mode: ParseMode, stored: Boolean, openItem: ReviewItem?,
    ): ParseOutcome {
        val outcome = run(raw, sender, mode, stored, openItem)
        release(held, sender)
        // Read alone, [raw] said nothing about whose sender this is and was not kept; a held one has shown since that it is
        // a card's own. Then it is kept like any other of that card's messages.
        if (held.isEmpty() || outcome !is ParseOutcome.Ignored || store.find(raw.id) != null || countsNowhere(sender, raw)) return outcome
        return run(raw, sender, mode, stored = false, openItem = null)
    }

    /** Messages held until their sender was confirmed, now read like an import's. One that fails stays PENDING for the batch. */
    private suspend fun release(held: List<RawSms>, sender: Admission.Admitted) {
        val unread = ArrayList<RawSms>()
        for (raw in held) attempt {
            val outcome = run(raw, sender, ParseMode.BACKFILL, stored = true, openItem = store.reviewItem(raw.id))
            if (outcome is ParseOutcome.Ignored && store.find(raw.id) == null) unread += raw
        }
        // The same for one read before another of them showed whose sender it is.
        for (raw in unread) attempt { if (!countsNowhere(sender, raw)) run(raw, sender, ParseMode.BACKFILL, stored = false, openItem = null) }
    }

    /** True for a sender this phone learned, or only the bank-sender list names, whose word counts on no card (8.7, "Own reports"). */
    private suspend fun countsNowhere(sender: Admission.Admitted, raw: RawSms): Boolean =
        sender.tested && attempt { instrumentResolver.reportsNoCard(raw.senderKey) } == true

    /**
     * D54: re-runs stored messages in mode REPARSE. Retired templates are tried too and the backend is never called.
     * Unknown ids, DISMISSED messages and manual parses are skipped, so the result can be shorter than [ids].
     * A message whose sender is no longer admitted (step 1) is reported as Ignored and left untouched.
     *
     * A PARSED message is only re-parsed in full when the template that parsed it is now `withdrawn` (8.1). Any other
     * PARSED message (structural, on-device LLM, or a template still in force) is replaced only when a template
     * matches now; otherwise it keeps its parse and events and is left out of the result, so a correct parse is never
     * lost to the review queue. So a template, where one matches, replaces a STRUCTURAL parse, and a STRUCTURAL message
     * that matches none keeps its parse (8.1).
     */
    override suspend fun reparse(ids: List<RawSmsId>): List<ParseOutcome> {
        val out = mutableListOf<ParseOutcome>()
        for (id in ids) {
            val raw = store.find(id) ?: continue
            val item = store.reviewItem(id)
            if (raw.status == ParseStatus.DISMISSED || raw.parsedBy == ParsedBy.MANUAL) continue
            val sender = when (val admission = admit(raw, reread = true)) {
                is Admission.Refused -> {
                    if (admission.unwanted) store.discard(id)
                    out += ParseOutcome.Ignored(admission.reason)
                    continue
                }
                is Admission.OfWallet -> {
                    // No template can describe a wallet's message, so a parsed one keeps its parse.
                    if (raw.status != ParseStatus.PARSED) out += saveOfWallet(raw, admission)
                    continue
                }
                is Admission.Admitted -> admission
            }
            if (!sender.confirmed) {
                val held = confirm(raw)
                if (held == null) {
                    out += ParseOutcome.Ignored(IgnoreReason.SENDER_NOT_CONFIRMED)
                    continue
                }
                release(held.filter { it.id !in ids }, sender)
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
        val sender = when (val admission = admit(raw, reread = false)) {
            is Admission.Refused -> {
                if (admission.unwanted) store.discard(id)
                return ParseOutcome.Ignored(admission.reason)
            }
            is Admission.OfWallet -> return saveOfWallet(raw, admission)
            is Admission.Admitted -> admission
        }
        val held = if (sender.confirmed) emptyList() else confirm(raw) ?: return ParseOutcome.Ignored(IgnoreReason.SENDER_NOT_CONFIRMED)
        return runWithHeld(raw, held, sender, mode, stored = true, openItem = item)
    }

    // ---------------------------------------------------------------------------------------------- step 1

    /**
     * What step 1 decided from the header and, for a sender no catalog or template names, the text.
     * [Admitted.issuerKey]: the issuer id the catalog or the bank-sender list gives, or `sender:<KEY>`. [Admitted.confirmed] is false for a sender in no
     * directory: the message passed the gate, and [confirm] still has to say whether the sender has shown enough.
     * [Admitted.tested] is true for a sender only this phone learned or only the bank-sender list names: the list says who
     * registered the header, not that it writes about cards, and a bank writes about loans, deposits and KYC from the same ones.
     */
    private sealed interface Admission {
        class Admitted(val key: String, val issuerKey: String, val confirmed: Boolean, val tested: Boolean) : Admission

        /** A message about the wallet of [provider], already read ([extraction]). */
        class OfWallet(val key: String, val provider: WalletDirectory.Provider, val extraction: FieldExtraction) : Admission

        /** [unwanted]: what an older version stored of it and nobody could read is deleted, not left waiting in review. */
        class Refused(val reason: IgnoreReason, val unwanted: Boolean = false) : Admission
    }

    private suspend fun admit(raw: RawSms, reread: Boolean): Admission = admit(raw.senderHeader, raw.body, raw.receivedAt, raw.status, reread)

    /**
     * Step 1 (8.5). The header alone decides for a Rejected sender and for one the catalog or a template names; [body] is
     * read, in memory, for an Unknown one, for a LEARNED one and for a BANK_LIST one. [stored] is the message's status when it is a stored one. Nothing about a message that is refused is kept: not
     * stored, not logged, not counted.
     * [reread]: it was kept before, so a wallet the user has hidden since still gets its events, which count nowhere.
     */
    private suspend fun admit(header: String, body: String, receivedAt: Instant, stored: ParseStatus?, reread: Boolean): Admission {
        // A header that does not normalise is a personal number or a short code; classify is not asked.
        senderFilter.normalise(header) ?: return Admission.Refused(IgnoreReason.UNREGISTERED_SENDER)
        val verdict = senderFilter.classify(header)
        ofWallet(verdict, body, receivedAt, reread)?.let { return it }
        return when (verdict) {
            is SenderVerdict.Rejected -> Admission.Refused(verdict.reason)
            is SenderVerdict.Known -> {
                val tested = verdict.standing == SenderStanding.LEARNED || verdict.standing == SenderStanding.BANK_LIST
                if (tested && admissionGate != null && !admissionGate.admitsFromLearned(templateEngine.canonicalText(body))) {
                    Admission.Refused(IgnoreReason.NOT_AN_EVENT)
                } else {
                    Admission.Admitted(verdict.key, verdict.issuerKey, confirmed = true, tested = tested)
                }
            }
            is SenderVerdict.Unknown -> {
                // The user hid its card: nothing new of its is read, and nobody is asked about what waits in review. The
                // messages behind the hidden card stay readable, for a rebuild.
                val refusable = stored == null || stored == ParseStatus.IN_REVIEW
                if (refusable && learnedSenders?.isRefused(verdict.key) == true) return Admission.Refused(IgnoreReason.UNREGISTERED_SENDER)
                val gate = admissionGate
                if (gate == null || learnedSenders == null || !gate.admits(templateEngine.canonicalText(body))) {
                    Admission.Refused(IgnoreReason.UNREGISTERED_SENDER)
                } else {
                    Admission.Admitted(verdict.key, IssuerKeys.forSender(verdict.key), confirmed = false, tested = true)
                }
            }
        }
    }

    /**
     * The wallet test (8.5, "Wallets"), before the sender's own standing: the message is about the one wallet it names, or null
     * when it goes on as any other of its sender. That is only for a sender that is a bank's too, and of what names a wallet
     * and was not read, only for a message with a card's or an account's ending in it.
     */
    private fun ofWallet(verdict: SenderVerdict, body: String, receivedAt: Instant, reread: Boolean): Admission? {
        val (key, walletOnly) = when (verdict) {
            is SenderVerdict.Rejected -> return null
            is SenderVerdict.Known -> verdict.key to (verdict.standing == SenderStanding.WALLET)
            is SenderVerdict.Unknown -> verdict.key to false
        }
        val known = wallets()
        val dropped = Admission.Refused(IgnoreReason.NOT_AN_EVENT, unwanted = true)
        val provider = known.directory.match(key, body) ?: return dropped.takeIf { walletOnly }
        val canonical = templateEngine.canonicalText(body)
        val extraction = wording().walletReader.read(canonical, receivedAt, provider.phrases)
            ?: return dropped.takeIf { walletOnly || !Wallets.namesCardOrAccount(canonical, wording()) }
        if (provider.id in known.hidden && !reread) return Admission.Refused(IgnoreReason.NOT_AN_EVENT)
        return Admission.OfWallet(key, provider, extraction)
    }

    /** Stores a wallet's message with its event. It never waits, is never queued and never leaves the phone. */
    private suspend fun saveOfWallet(raw: RawSms, of: Admission.OfWallet): ParseOutcome {
        if (RawSmsStore.settledByUser(store.find(raw.id), readAs = raw)) return ParseOutcome.Ignored(IgnoreReason.ALREADY_STORED)
        val wallet = instrumentResolver.wallet(of.provider.id, of.provider.name, raw.receivedAt, raw.id)
        return save(raw, of.extraction, ParsedBy.STRUCTURAL, templateId = null, wallet)
    }

    // ---------------------------------------------------------------------------------------------- the order

    /**
     * [read], and when [raw] is the first of its sender to state a balance in another currency, the sender's earlier messages
     * are read again: what they say must not depend on which message came first (8.8).
     */
    private suspend fun run(raw: RawSms, sender: Admission.Admitted, mode: ParseMode, stored: Boolean, openItem: ReviewItem?): ParseOutcome {
        val first = IssuerKeys.isLocal(sender.issuerKey) && isAbroad(raw) &&
            store.fromSender(raw.senderKey).none { it.status != ParseStatus.PENDING && isAbroad(it) }
        val outcome = read(raw, sender, mode, stored, openItem)
        if (first && store.find(raw.id) != null) {
            for (earlier in store.fromSender(raw.senderKey)) if (earlier.id != raw.id) attempt { takeBackUnmarked(earlier, sender) }
        }
        return outcome
    }

    private fun isAbroad(raw: RawSms): Boolean = wording().lexicon.unmarked.statesForeignBalance(Lexicon.fold(templateEngine.canonicalText(raw.body)))

    /** Reads [raw] again when rules or the model read it and it has a figure with no currency mark. Its row stays, as in a whole re-read (8.1). */
    private suspend fun takeBackUnmarked(raw: RawSms, sender: Admission.Admitted) {
        if (raw.status != ParseStatus.PARSED || (raw.parsedBy != ParsedBy.STRUCTURAL && raw.parsedBy != ParsedBy.ON_DEVICE_LLM)) return
        if (wording().lexicon.unmarked.of(Lexicon.fold(templateEngine.canonicalText(raw.body))).isEmpty()) return
        val outcome = read(raw, sender, ParseMode.REPARSE, stored = true, openItem = store.reviewItem(raw.id))
        if (outcome is ParseOutcome.Ignored && outcome.reason != IgnoreReason.ALREADY_STORED) store.saveParsed(raw, emptyList(), clock.instant(), readAs = raw)
    }

    /** [openItem] is the message's review item as the caller read it, before anything slow ran. */
    private suspend fun read(raw: RawSms, sender: Admission.Admitted, mode: ParseMode, stored: Boolean, openItem: ReviewItem?): ParseOutcome {
        val templates = templateRepository.templates()
        val templateMode = if (mode == ParseMode.REPARSE) TemplateMode.REPARSE else TemplateMode.NEW

        // 2. Templates.
        matchTemplates(raw, sender, templateMode, templates, openItem)?.let { return it }

        // 3. Likely event? A message already stored was judged one before; it is not dropped now.
        val canonical = templateEngine.canonicalText(raw.body)
        val detection = detector.detect(raw.senderKey, canonical)
        if (!detection.likelyEvent && !stored) return ParseOutcome.Ignored(IgnoreReason.NOT_AN_EVENT)
        if (stored && wording().unlistedWallet.moved(canonical)) {
            store.discard(raw.id)
            return ParseOutcome.Ignored(IgnoreReason.NOT_AN_EVENT)
        }

        // 4. Store.
        if (!stored) store.insertPending(raw)

        // 5. Structural extractor, guarded. Deterministic and fast, so it runs in every mode. Its claims pass the same
        // guard as the model's or are discarded, and the message goes on to the model.
        val claims = structural?.let { attempt { it.extract(canonical, raw.receivedAt, detection.type) } }?.let { inKnownCurrency(it, canonical, raw, sender) }
        if (claims != null) {
            val verdict = attempt { guard.check(canonical, raw.receivedAt, claims) }
            if (verdict is GuardVerdict.Accepted) {
                return finish(raw, sender, verdict.extraction, ParsedBy.STRUCTURAL, null, openItem)
            }
        }

        // 6. On-device LLM, guarded.
        var llmRejected = false
        val model = askModel(canonical, detection.type)
        if (model.extraction != null) {
            when (val verdict = attempt { guard.check(canonical, raw.receivedAt, inKnownCurrency(model.extraction, canonical, raw, sender)) }) {
                is GuardVerdict.Accepted ->
                    if (isUnmadeCredit(verdict.extraction, raw)) llmRejected = true
                    else return finish(raw, sender, verdict.extraction, ParsedBy.ON_DEVICE_LLM, null, openItem)
                is GuardVerdict.Rejected, null -> llmRejected = true
            }
        }
        val open = openItem?.takeIf { it.resolvedAt == null }
        // A sender this phone learned, or only the bank-sender list names, whose word counts on no card (a shop, a bank's loan desk, a bill-payment app, or one nothing was ever read
        // of): what cannot be read of its messages is nobody's to ask about. It is not kept, not queued and never offered (8.5).
        if (countsNowhere(sender, raw)) {
            // Nothing was ever read of this sender, and the phone's model has yet to try: it may be a bank only the model
            // can read. The message waits unread and unasked, no longer than a held one does (HeldMessages).
            if (open == null && model.missed && store.fromSender(raw.senderKey).none { it.status == ParseStatus.PARSED }) {
                return ParseOutcome.Ignored(IgnoreReason.SENDER_NOT_CONFIRMED)
            }
            store.discard(raw.id)
            return ParseOutcome.Ignored(IgnoreReason.NOT_AN_EVENT)
        }
        val fallbackReason = if (llmRejected) ReviewReason.LLM_GUARD_REJECTED else ReviewReason.BACKEND_UNAVAILABLE

        // 8 (REPARSE): never calls the backend; the message keeps its place in the queue.
        if (mode == ParseMode.REPARSE) {
            val reason = open?.reason ?: if (model.missed) ReviewReason.WAITING_FOR_PHONE_MODEL else fallbackReason
            // Read by the phone's model before, which may not be there now: what it found to ask about stands.
            return queue(raw, reason, detection.type, openItem, countAttempt = reason != ReviewReason.WAITING_FOR_PHONE_MODEL, account = open?.account)
        }

        // Local first: a message the phone's model has yet to try goes no further.
        if (model.missed && mayWait(open, noAnswer = model.ready)) {
            return queue(raw, ReviewReason.WAITING_FOR_PHONE_MODEL, detection, openItem, countAttempt = model.ready)
        }

        // 7. Backend templating.
        val scrubbed = attempt { scrubber.scrub(canonical) }
        if (scrubbed == null || attempt { scrubRules().check(scrubbed.scrubbedText) == null } != true) return queue(raw, fallbackReason, detection, openItem)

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
        val tested = attempt { templateEngine.test(template, raw.senderHeader, raw.body, raw.receivedAt)?.takeUnless { isUnmadeCredit(it, raw) } }
            ?: return queue(raw, ReviewReason.TEMPLATE_TEST_FAILED, detection, openItem)

        when {
            known == null -> {
                val fresh = TemplateLocalState(templateId = template.id, firstSeenAt = clock.instant(), lastMatchedAt = null)
                templateRepository.saveDirect(template, fresh.afterMatch(raw.receivedAt), raw.senderKey)
            }
            // Spec 8.1 stores the template as returned: a newer version replaces the stored one, so a later reparse
            // runs the version this message was parsed with. firstSeenAt is kept (it is set once).
            template.version > known.template.version ->
                templateRepository.saveDirect(template, known.state.afterMatch(raw.receivedAt), raw.senderKey)
            // The server names an unverified sender only in the answer, for a template the phone may already have
            // without it: kept, or the sender's next message would be asked about again.
            raw.senderKey !in known.template.senders -> {
                val widened = known.template.copy(senders = known.template.senders + raw.senderKey)
                templateRepository.saveDirect(widened, known.state.afterMatch(raw.receivedAt), raw.senderKey)
            }
            else -> recordMatch(known.state, raw.receivedAt)
        }
        return finish(raw, sender, tested, ParsedBy.BACKEND_TEMPLATE, template.id, openItem)
    }

    /**
     * [claims] without the figures that have no currency mark, when the sender is of no bank the catalog or the bank-sender list
     * names and a stored message of its states a balance in another currency (8.8): then nobody can say that they are rupees.
     */
    private suspend fun inKnownCurrency(claims: LlmExtraction, canonical: String, raw: RawSms, sender: Admission.Admitted): LlmExtraction {
        if (!IssuerKeys.isLocal(sender.issuerKey)) return claims
        val text = Lexicon.fold(canonical)
        val unmarked = wording().lexicon.unmarked.of(text).map { text.substring(it.number) }
        if (claims.fields.none { it.raw in unmarked }) return claims
        return if (store.fromSender(raw.senderKey).any(::isAbroad)) claims.copy(fields = claims.fields.filter { it.raw !in unmarked }) else claims
    }

    /** What step 6 got. [ready]: the model was there to be asked. [missed]: it has not tried the message, but may later. */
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
        sender: Admission.Admitted,
        mode: TemplateMode,
        templates: List<StoredTemplate>,
        openItem: ReviewItem?,
    ): ParseOutcome? {
        val matched = templateEngine.match(raw.senderHeader, raw.body, raw.receivedAt, mode, templates) ?: return null
        if (isUnmadeCredit(matched, raw)) return null
        templates.firstOrNull { it.template.id == matched.templateId }?.let { recordMatch(it.state, raw.receivedAt) }
        return finish(raw, sender, matched, ParsedBy.TEMPLATE, matched.templateId, openItem)
    }

    /**
     * A refund or a payment received that the message only promises or puts under a condition (8.5). A template or the model may still
     * read one from it; it is no event, whoever read it.
     */
    private fun isUnmadeCredit(extraction: FieldExtraction, raw: RawSms): Boolean =
        (extraction.eventType == EventType.REFUND || extraction.eventType == EventType.PAYMENT_RECEIVED) &&
            wording().run { negativeRules.isCreditUnmade(ownWording.of(templateEngine.canonicalText(raw.body))) }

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
        sender: Admission.Admitted,
        extraction: FieldExtraction,
        by: ParsedBy,
        templateId: String?,
        openItem: ReviewItem?,
    ): ParseOutcome {
        // The user skipped the message while this run was working on it: that decision stands. Checked before the
        // resolver, which may add a card, and again by the save.
        if (RawSmsStore.settledByUser(store.find(raw.id), readAs = raw)) return ParseOutcome.Ignored(IgnoreReason.ALREADY_STORED)
        val text = templateEngine.canonicalText(raw.body)
        val said = wording().endingOwner.of(text, extraction, sender.issuerKey, bankNames())
        val unproven = if (said != EndingProof.UNPROVEN) null else wording().endingOwner.toAskAbout(text, extraction, sender.issuerKey, bankNames())
        val proof = if (unproven != null && accountAnswers.isMine(raw.senderKey, sender.issuerKey, unproven)) EndingProof.OWN else said
        val instrument = instrumentResolver.resolve(sender.issuerKey, extraction, raw.receivedAt, raw.id, proof)
        if (instrument == null) {
            val printed = instrumentKindOf(extraction.fundingSource, extraction.fields) != null
            if (!printed || !countsNowhere(sender, raw)) {
                return queue(raw, ReviewReason.INSTRUMENT_UNKNOWN, extraction.eventType, openItem, account = unproven?.let { UnprovenAccount(sender.issuerKey, it) })
            }
            // A sender that counts on no card told of an account nobody knows: nobody's to ask about, as what cannot be read of it. It
            // waits unasked for a message that shows whose the account is, no longer than a held one does (HeldMessages).
            if (proof == EndingProof.OTHERS || (openItem != null && openItem.resolvedAt == null)) {
                store.discard(raw.id)
                return ParseOutcome.Ignored(IgnoreReason.NOT_AN_EVENT)
            }
            store.insertPending(raw)
            return ParseOutcome.Ignored(IgnoreReason.SENDER_NOT_CONFIRMED)
        }
        return save(raw, extraction, by, templateId, instrument)
    }

    /**
     * [known] was just found, or its ending grew: the messages that print it and were refused because nobody knew it are read again
     * (8.7, "Founding an account"), so what they say does not depend on which message came first. Nothing is sent.
     */
    private suspend fun fileWaiting(known: Instrument, founder: RawSms) {
        val waiting = store.waitingForInstrument() + store.fromSender(founder.senderKey).filter { it.status == ParseStatus.PENDING }
        for (raw in waiting) attempt {
            if (raw.id == founder.id || PrintedEnding.of(raw.body, known.last4, wording().lexicon) == null) return@attempt
            val sender = admit(raw, reread = true) as? Admission.Admitted ?: return@attempt
            if (sender.confirmed) read(raw, sender, ParseMode.REPARSE, stored = true, openItem = store.reviewItem(raw.id))
        }
    }

    private suspend fun save(raw: RawSms, extraction: FieldExtraction, by: ParsedBy, templateId: String?, instrument: Instrument): ParseOutcome {
        val now = clock.instant()
        val version = ParserVersion(pipeline = pipelineVersion, templateSet = templateRepository.templateSetVersion())
        val parsed = raw.copy(
            status = ParseStatus.PARSED,
            parsedBy = by,
            templateId = templateId,
            parserVersion = version,
            lastParsedAt = now,
        )
        val events = eventFactory.build(parsed, extraction, instrument, version).map { wording().paymentSteps.marked(it, templateEngine.canonicalText(raw.body), instrument.isWallet) }
        if (!store.saveParsed(parsed, events, at = now, readAs = raw)) {
            attempt { instrumentResolver.onRefused(instrument) }
            return ParseOutcome.Ignored(IgnoreReason.ALREADY_STORED)
        }
        if (instrumentResolver.onSaved(instrument) && !instrument.isWallet) fileWaiting(instrument, raw)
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
        account: UnprovenAccount? = null,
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
            account = account,
        )
        // Still waiting for the phone's model: nothing to write.
        if (item == open && raw.status == ParseStatus.IN_REVIEW) return ParseOutcome.Queued(raw.id, item)
        val queued = raw.copy(status = ParseStatus.IN_REVIEW, parsedBy = null, templateId = null, parserVersion = null)
        // While this run was working, another one parsed the message, or the user skipped it or chose not to send it:
        // that result stands.
        if (!store.saveQueued(queued, item, readAs = raw, readItem = previous)) return ParseOutcome.Ignored(IgnoreReason.ALREADY_STORED)
        return ParseOutcome.Queued(raw.id, item)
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
        /**
         * Bump when the behaviour of this pipeline or the template engine changes (ParserVersion.pipeline).
         * 2: the structural extractor and the negative rules (P34, P35). 3: payments told from the other party's side,
         * footers beside a payment, a bare "card" (P41). 4: greetings, dispute lines and run-together sentences (P41).
         * 5: names are not the message's own words, payments told without a plain verb, offers, amounts due (P41).
         * 6: one account under several endings is one, so a message that names none can find the bank's only account (P42).
         * 7: senders of the bank-sender list are known under their bank, so a message that names no card can find the bank's only one (D104).
         * 8: amounts in other currencies (P62). 9: more wordings of payments, balances and bills (P91).
         * 10: payments keep the reference their message prints, a UPI address or mobile number is none (P94).
         * 11: cents with no digit before the point, a bank's book lines in any currency, more bills, refunds and card payments, a transfer's confirmation is marked (P96).
         * 12: messages of the wallets on the pack's list; money moved in any other wallet is not kept (P95).
         * 13: an amount or a balance with no currency mark is rupees where its place is certain (D118).
         * 14: a refund or credit told under a condition is no event, whoever read it (P99).
         * 15: an account is made only by a message that proves it is the user's, and none beside another bank's name (P103).
         * A higher number makes the app read every stored message and the whole inbox again, once (phone-data-model.md 8.1, P93).
         */
        const val PIPELINE_VERSION: Int = 15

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
    }
}
