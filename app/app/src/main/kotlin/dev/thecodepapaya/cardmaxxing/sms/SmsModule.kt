package dev.thecodepapaya.cardmaxxing.sms

import android.content.Context
import android.util.Log
import dev.thecodepapaya.cardmaxxing.core.domain.DefaultBalanceTracker
import dev.thecodepapaya.cardmaxxing.core.domain.DefaultCrossSenderDeduplicator
import dev.thecodepapaya.cardmaxxing.core.domain.DefaultUpiDeduplicator
import dev.thecodepapaya.cardmaxxing.core.domain.ForeignEstimator
import dev.thecodepapaya.cardmaxxing.core.domain.MaskedEndings
import dev.thecodepapaya.cardmaxxing.core.model.EventSource
import dev.thecodepapaya.cardmaxxing.core.model.ParseStatus
import dev.thecodepapaya.cardmaxxing.core.model.ParserVersion
import dev.thecodepapaya.cardmaxxing.core.model.RawSms
import dev.thecodepapaya.cardmaxxing.core.model.RawSmsId
import dev.thecodepapaya.cardmaxxing.core.model.ReviewReason
import dev.thecodepapaya.cardmaxxing.core.model.UnprovenAccount
import dev.thecodepapaya.cardmaxxing.core.model.template.SmsTemplate
import dev.thecodepapaya.cardmaxxing.core.model.template.TemplateStatus
import dev.thecodepapaya.cardmaxxing.core.parsing.pipeline.DefaultParsePipeline
import dev.thecodepapaya.cardmaxxing.core.parsing.pipeline.RawSmsStore
import dev.thecodepapaya.cardmaxxing.core.ports.AdmissionGate
import dev.thecodepapaya.cardmaxxing.core.ports.EventDetector
import dev.thecodepapaya.cardmaxxing.core.ports.EventFactory
import dev.thecodepapaya.cardmaxxing.core.ports.ExtractionGuard
import dev.thecodepapaya.cardmaxxing.core.ports.IncomingSms
import dev.thecodepapaya.cardmaxxing.core.ports.InstrumentResolver
import dev.thecodepapaya.cardmaxxing.core.ports.OnDeviceLlm
import dev.thecodepapaya.cardmaxxing.core.ports.Scrubber
import dev.thecodepapaya.cardmaxxing.core.ports.TemplateBackend
import dev.thecodepapaya.cardmaxxing.core.ports.TemplateEngine
import dev.thecodepapaya.cardmaxxing.core.ports.UploadConsent
import dev.thecodepapaya.cardmaxxing.data.DataModule
import dev.thecodepapaya.cardmaxxing.pack.Pack
import dev.thecodepapaya.cardmaxxing.pack.PackPart
import java.time.Clock
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * The sms package's object graph, built once by the app container. It wires core-parsing's [DefaultParsePipeline]
 * to the data package and adds the Android side: receiver entry point, inbox backfill, the charging batch, new-card
 * prompts and the derived-view refresh. Every entry point brings the sender directory up to date first
 * ([SenderRegistry.refresh]), so it always reflects the active pack, the stored templates and the learned senders.
 *
 * The parsing ports come from the pure modules and the llm, net and ui packages; this module only wires them.
 */
class SmsModule(
    context: Context,
    private val data: DataModule,
    engine: TemplateEngine,
    detector: EventDetector,
    llm: OnDeviceLlm?,
    guard: ExtractionGuard,
    scrubber: Scrubber,
    consent: UploadConsent,
    backend: TemplateBackend,
    factory: EventFactory,
    /** The active data pack: senders, header classes, scrub rules, exchange rates and the cards' foreign currency fees. */
    private val pack: () -> Pack,
    private val clock: Clock = Clock.systemUTC(),
    /**
     * D54 on the direct path: a template the backend wrote for one message was stored. The app wiring enqueues the
     * same re-parse of unparsed and queued messages that a new pack's templates start.
     */
    onDirectTemplateStored: suspend (SmsTemplate) -> Unit = {},
    /**
     * Runs before any message is handled: the active pack is chosen, and what must be in memory before the pipeline
     * categorises a payment is. Must be cheap when called again. When it throws, no message is handled.
     */
    private val beforeMessages: suspend () -> Unit = {},
    /** The sender directory knows a key it did not: the app wiring schedules a run that reads the inbox once more (8.1), later when it only `learned` the key. */
    onDirectoryGrew: (learned: Boolean) -> Unit = {},
    /** Where inbox reads show how far they are; the app's screens read [ImportLive.shared]. */
    live: ImportLive = ImportLive.shared,
    inbox: InboxReader = ContentResolverInboxReader(context.applicationContext.contentResolver),
    /** The version of the parsing code. Only tests give another. */
    private val pipelineVersion: Int = DefaultParsePipeline.PIPELINE_VERSION,
    notifier: NewInstrumentNotifier = NotificationInstrumentNotifier(context.applicationContext),
) : ImportSource {
    private val appContext: Context = context.applicationContext

    /**
     * The phone's sender directory: the pack's catalog and bank list, template senders and learned senders (8.5). Another
     * pack also moves cards found under `sender:<KEY>` to the issuer it names for KEY (8.7), and the stored views follow.
     */
    val senders: SenderRegistry = SenderRegistry(
        pack = pack,
        templateSetVersion = { data.syncState.packVersion() },
        loadTemplateKeys = {
            data.templates.all().filter { it.template.status != TemplateStatus.WITHDRAWN }.flatMapTo(HashSet()) { it.template.senders }
        },
        learnedStore = data.learnedSenders,
        loadRefused = { derived.refusedSenders() },
        loadHiddenWallets = { data.instruments.getAll().filter { it.isWallet && it.archived }.mapNotNullTo(HashSet()) { it.issuerId } },
        onListed = { of, banks -> if (rekeyForCatalog(data, of.catalog.senders, banks, of.bankSenders.issuers)) derived.refresh() },
        // Only when the inbox was read under fewer keys: every process start loads the directory from nothing.
        onGrew = { learned -> if (cursor.senderKeys()?.containsAll(senders.knownKeys()) == false) onDirectoryGrew(learned) },
    )
    val gatedConsent = GatedConsent(consent)
    val instruments: InstrumentStore = RepositoryInstrumentStore(data)
    private val notifier = AnnounceWhenKnown(notifier)
    val resolver = StoreInstrumentResolver(instruments, this.notifier, countsNowhere = { key -> derived.reportsNoCard(key) }, headersOf = { issuer -> bankHeaders().filterValues { it == issuer }.keys })
    val cursor = PrefsBackfillCursorStore(appContext)
    val queries: BacklogQueries = RepositoryBacklogQueries(data)

    /** Messages the receiver, a consent retry, the backfill or the charging batch is working on: one run per message at a time. */
    val inFlight = InFlightIds()

    private val gatedLlm = GatedLlm(llm)

    /** The pipeline over [store], which every reading of a message goes through, the rebuild's included. */
    private val pipelineOver = { store: RawSmsStore, instruments: InstrumentResolver -> DefaultParsePipeline(
        senderFilter = senders.filter,
        templateEngine = engine,
        templateRepository = DirectTemplateReparseTrigger(RepositoryPipelineTemplateStore(data)) { template ->
            // Its senders are in the directory from the next message on.
            senders.templatesChanged()
            onDirectTemplateStored(template)
        },
        detector = detector,
        llm = gatedLlm,
        guard = guard,
        scrubber = scrubber,
        consent = gatedConsent,
        backend = backend,
        instrumentResolver = instruments,
        eventFactory = factory,
        store = store,
        clock = clock,
        pipelineVersion = pipelineVersion,
        admissionGate = object : AdmissionGate {
            override fun admits(canonicalText: String) = pack().wording.admissionGate.admits(canonicalText)
            override fun admitsFromLearned(canonicalText: String) = pack().wording.admissionGate.admitsFromLearned(canonicalText)
        },
        learnedSenders = senders.learned,
        structural = { text, receivedAt, hint -> pack().wording.structural.extract(text, receivedAt, hint) },
        scrubRules = { pack().scrubRules },
        wording = { pack().wording },
        wallets = senders::wallets,
        bankNames = { pack().bankNames },
        accountAnswers = data.accountAnswers,
    ) }
    private val stored = RepositoryRawSmsStore(data)
    val corePipeline = pipelineOver(stored, resolver)
    val pipeline: SmsPipeline = CoreSmsPipeline(corePipeline)

    /** Stored duplicate marks and balance anchors. Also run after two cards became one (AndroidUiHooks.refreshDerivedViews). */
    val derived: DerivedViewsRefresher = DerivedViewsRefresher(
        RepositoryDerivedStore(data),
        DefaultUpiDeduplicator(),
        DefaultBalanceTracker(),
        crossSender = DefaultCrossSenderDeduplicator(),
        estimator = ForeignEstimator({ pack().fxRates }, { pack().catalog.products.mapNotNull { p -> p.forexMarkupBp?.let { p.id to it } }.toMap() }),
        listedSenders = { data.syncState.listedSenders() },
        accountKinds = { pack().wording.accountKinds },
        lexicon = { pack().wording.lexicon },
        bankOf = ::bankHeaders,
        onRefreshed = this.notifier::announce,
    )

    val ingestion = SmsIngestion(
        senderFilter = senders.filter,
        pipeline = pipeline,
        derived = derived,
        consent = gatedConsent,
        scrubbedPreview = { id -> queries.raw(id)?.let { scrubber.scrub(engine.canonicalText(it.body)).scrubbedText } },
        inFlight = inFlight,
    )

    val backfill = InboxBackfill(
        inbox,
        senders.filter,
        pipeline,
        cursor,
        derived,
        knownKeys = senders::knownKeys,
        storageWorks = {
            data.syncState.checkWritable()
            true
        },
        inFlight = inFlight,
        clock = clock,
        modelAtStart = gatedLlm::atStart,
        live = live,
        isLearned = senders::isLearned,
        isStored = data.rawSms::hasText,
    )
    private val held = HeldMessages(
        queries, senders.filter, inFlight, delete = data.rawSms::deleteUnread, clock,
        countsNowhere = { key -> senders.isTested(key) && derived.reportsNoCard(key) },
    )
    private val asNew = AsNewStore(stored)
    private val rebuild = Rebuild(
        pipelineOver(asNew, NamedInstrumentsOnly(resolver)), asNew, pipeline, queries, senders.filter, derived, inFlight,
        removeUnused = resolver::removeUnused,
        version = { ParserVersion(pipelineVersion, data.syncState.packVersion()) },
        clock = clock,
    )
    val backlog = SmsBacklogProcessor(pipeline, queries, backfill, derived, inFlight = inFlight, modelAtStart = gatedLlm::atStart, isHeld = held::isHeld)

    /** The issuer id of each header the active pack lists. */
    private fun bankHeaders(): Map<String, String> = pack().let { p -> p.bankSenders.under(p.catalog.senders) + p.catalog.senders.associate { it.key to it.issuerId } }

    private val settling = Mutex()
    private var settled = false
    private var settledUnseen = false

    /**
     * Accounts an older version stored twice, once per ending its bank prints, become one (8.7, P42). Done once per
     * process, before any message is read. A failure is tried again next time and never stops a message.
     */
    suspend fun settleAccounts() = settling.withLock {
        if (settled) return@withLock
        try {
            // The merge is stored before the views are: a refresh that fails is owed until one works.
            if (data.instrumentMerger.settleEndings()) settledUnseen = true
            if (settledUnseen) derived.refresh()
            settled = true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "accounts not settled: ${e.javaClass.simpleName}")
        }
    }

    /** Before any message: what must be in memory, the stored accounts, then the directory as it is now. */
    private suspend fun prepare() {
        beforeMessages()
        settleAccounts()
        senders.refresh()
    }

    /**
     * Another pack is active: the directory is rebuilt now and not at the next message, so cards found before their bank
     * was listed move to it at once and the inbox is read again for any new sender.
     */
    suspend fun directoryChanged() {
        settleAccounts()
        senders.templatesChanged()
        senders.refresh()
    }

    /** Messages the receiver just got. [ArrivalResult.needsBatch] means a batch run should follow. */
    suspend fun onArrival(messages: List<IncomingSms>): ArrivalResult {
        prepare()
        return ingestion.onArrival(messages)
    }

    /** Inbox backfill (fast stages only; the slow ones are deferred). Needs READ_SMS. */
    override suspend fun runBackfill(
        shouldStop: () -> Boolean,
        onProgress: suspend (ImportProgress?) -> Unit,
        onBatch: suspend (BackfillStats) -> Unit,
    ): BackfillStats {
        prepare()
        val rules = rules()
        var rebuilt = true
        if (data.syncState.readBy() != rules) {
            backfill.startOver(rules)
            if (cursor.rereading()) onProgress(null)
            rebuilt = withContext(DeferSlowStages) { rebuild.run(shouldStop) }
        }
        val run = backfill.run(shouldStop, onProgress = onProgress, onBatch = onBatch)
        if (run.finished) {
            // After the read, not before: an old message may be what confirms the sender of the next one. A read that did
            // not finish may still find it, so then nothing is deleted.
            held.expire()
        }
        // Not only when finished: rows that failed wait on the cursor's list and are tried again from there. Left open for
        // them, everything would be read again at every start and every message until the last of them is given up.
        if (rebuilt && !cursor.rereading()) data.syncState.setReadBy(rules)
        return run
    }

    /**
     * What decides how a message is read, as one value to compare: the parsing code's version, the pack's templates and
     * parse rules, the catalog's senders and the wallet list (P95: what it did not name before was dropped). Not the bank-sender list and the
     * header classes, which change with the operators' list, about weekly: no stored message is read otherwise for them, a
     * bank header that is new gets its own read of the inbox ([InboxBackfill], "Reading again for new senders"), and its
     * bank's cards move to it ([rekeyForCatalog]).
     */
    private fun rules(): String = pack().let { p ->
        val senders = p.catalog.senders.map { "${it.key}:${it.issuerId}:${it.kind}" }.sorted().joinToString(",")
        "$pipelineVersion " + Pack.sha256("${p.sha256(PackPart.TEMPLATES)}\n${p.sha256(PackPart.PARSE_RULES)}\n${p.sha256(PackPart.WALLETS)}\n$senders".toByteArray())
    }

    /**
     * Messages were read by other rules than today's: the import's job has to run ([runBackfill]). It reads every stored
     * message and the whole inbox again. False before the first import, which reads everything by today's rules anyway.
     */
    suspend fun mustReadAgain(): Boolean = cursor.everStarted() && data.syncState.readBy() != rules()

    /**
     * The app was opened: reads the messages that came since the inbox was last read and that the receiver may have missed.
     * One count query when there is none. True when a batch should follow for what only the slow stages can read.
     */
    suspend fun catchUp(): Boolean {
        if (!backfill.hasNewRows()) return false
        prepare()
        return backfill.run(newRowsOnly = true).let { it.queued > 0 || it.failed > 0 }
    }

    /**
     * The charging batch: catch-up, the D54 re-parse when [reparse] (structural parses from [reparseSenders] included;
     * null: from any sender), slow stages for the backlog.
     */
    suspend fun runBacklog(
        reparse: Boolean,
        canReadInbox: Boolean,
        shouldStop: () -> Boolean,
        reparseSenders: Set<String>? = null,
    ): BacklogReport {
        prepare()
        return held.expiringAfter {
            backlog.run(reparse, canReadInbox, shouldStop, reparseSenders)
        }
    }

    /** The user approved the scrubbed preview of a stored message (UiHooks.retryWithConsent). */
    suspend fun retryWithConsent(id: RawSmsId, previewedText: String): ConsentRetry {
        prepare()
        return ingestion.retryWithConsent(id, previewedText)
    }

    /**
     * "Is this your account?" in Review (8.7, P105). [mine] true: every message that waits for [account] is read again, and the
     * first one makes the account as a message that proves it would. False: the answer is kept and nobody is asked again; the
     * messages stay as they are, and count once a message proves the account. Null takes the answer back, and with a yes what it made.
     */
    suspend fun answerAccount(account: UnprovenAccount, mine: Boolean?) {
        prepare()
        val before = data.accountAnswers.set(account, mine, clock.instant())
        when {
            mine == true -> {
                val waiting = queries.openReviewItems(ReviewReason.INSTRUMENT_UNKNOWN).filter { it.account?.ending == account.ending && it.account?.issuerId == account.issuerId }
                try {
                    for (item in waiting) {
                        inFlight.acquire(item.rawSmsId) { false }
                        try {
                            // The first one may have brought the others along.
                            if (queries.raw(item.rawSmsId)?.status == ParseStatus.IN_REVIEW) pipeline.reparse(listOf(item.rawSmsId))
                        } finally {
                            inFlight.release(item.rawSmsId)
                        }
                    }
                } finally {
                    derived.refresh()
                }
                // Only the phone's model could read them, and it is not there now: the answer holds, and the question stays to be tried again.
                check(waiting.isEmpty() || waiting.any { queries.raw(it.rawSmsId)?.status != ParseStatus.IN_REVIEW }) { "nothing that waits for the account could be read" }
            }
            mine == null && before == true -> {
                check(rebuild.again(messagesOn(account))) { "no message could be read again" }
                // The account may have stood between an ending and the account it is: they are one again (MaskedEndings).
                if (data.instrumentMerger.settleEndings()) derived.refresh()
            }
        }
    }

    /** The messages filed on the account the user had said [account] is. */
    private suspend fun messagesOn(account: UnprovenAccount): List<RawSms> {
        val ids = data.instruments.getAll()
            .filter { it.isAccount && it.answersTo(account.issuerId) && MaskedEndings.agree(it.last4, account.ending) }.mapTo(HashSet()) { it.id }
        return data.events.getAll().filter { it.instrumentId in ids }.mapNotNull { (it.source as? EventSource.Sms)?.rawSmsId }.distinct().mapNotNull { queries.raw(it) }
    }

    private companion object {
        const val TAG = "SmsModule"
    }
}
