package dev.thecodepapaya.cardmaxxing.sms

import android.content.Context
import android.util.Log
import dev.thecodepapaya.cardmaxxing.data.DataModule
import dev.thecodepapaya.cardmaxxing.core.domain.DefaultBalanceTracker
import dev.thecodepapaya.cardmaxxing.core.domain.DefaultCrossSenderDeduplicator
import dev.thecodepapaya.cardmaxxing.core.domain.DefaultUpiDeduplicator
import dev.thecodepapaya.cardmaxxing.core.model.RawSmsId
import dev.thecodepapaya.cardmaxxing.core.model.catalog.Sender
import dev.thecodepapaya.cardmaxxing.core.model.template.SmsTemplate
import dev.thecodepapaya.cardmaxxing.core.model.template.TemplateStatus
import dev.thecodepapaya.cardmaxxing.core.parsing.detect.BankSenderList
import dev.thecodepapaya.cardmaxxing.core.parsing.detect.CurrentBankSenders
import dev.thecodepapaya.cardmaxxing.core.parsing.detect.CurrentHeaderClasses
import dev.thecodepapaya.cardmaxxing.core.parsing.detect.HeaderClasses
import dev.thecodepapaya.cardmaxxing.core.parsing.detect.StructuralAdmissionGate
import dev.thecodepapaya.cardmaxxing.core.parsing.structural.RuleStructuralExtractor
import dev.thecodepapaya.cardmaxxing.core.parsing.pipeline.DefaultParsePipeline
import dev.thecodepapaya.cardmaxxing.core.ports.EventDetector
import dev.thecodepapaya.cardmaxxing.core.ports.EventFactory
import dev.thecodepapaya.cardmaxxing.core.ports.ExtractionGuard
import dev.thecodepapaya.cardmaxxing.core.ports.IncomingSms
import dev.thecodepapaya.cardmaxxing.core.ports.OnDeviceLlm
import dev.thecodepapaya.cardmaxxing.core.ports.Scrubber
import dev.thecodepapaya.cardmaxxing.core.ports.TemplateBackend
import dev.thecodepapaya.cardmaxxing.core.ports.TemplateEngine
import dev.thecodepapaya.cardmaxxing.core.ports.UploadConsent
import java.time.Clock
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * The sms package's object graph, built once by the app container. It wires core-parsing's [DefaultParsePipeline]
 * to the data package and adds the Android side: receiver entry point, inbox backfill, the charging batch, new-card
 * prompts and the derived-view refresh. Every entry point brings the sender directory up to date first
 * ([SenderRegistry.refresh]), so it always reflects the installed catalog, the stored templates and the learned senders.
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
    /** Installed catalog version (cheap; a sync_state read). */
    installedCatalogVersion: suspend () -> Long?,
    /** The active, verified catalog's sender registry, or null when none is installed. */
    loadSenders: suspend () -> List<Sender>?,
    clock: Clock = Clock.systemUTC(),
    /**
     * D54 on the direct path: a template the backend wrote for one message was stored. The app wiring enqueues the
     * same re-parse of unparsed and queued messages that the daily template sync starts.
     */
    onDirectTemplateStored: suspend (SmsTemplate) -> Unit = {},
    /**
     * Runs before any message is handled, with or without a catalog: what must be in memory before the pipeline
     * categorises a payment. Must be cheap when called again.
     */
    private val beforeMessages: suspend () -> Unit = {},
    /** The sender directory knows a key it did not: the app wiring schedules a run that reads the inbox once more (8.1), later when it only `learned` the key. */
    onDirectoryGrew: (learned: Boolean) -> Unit = {},
    /** Where inbox reads show how far they are; the app's screens read [ImportLive.shared]. */
    live: ImportLive = ImportLive.shared,
    /** The header list's classes (8.5): the packaged copy, or a newer one handed to [CurrentHeaderClasses.shared]. */
    headerClasses: HeaderClasses = CurrentHeaderClasses.shared,
    /** The banks' headers (8.5, D104): the packaged copy, or a newer one handed to [CurrentBankSenders.shared]. */
    bankSenders: () -> BankSenderList = { CurrentBankSenders.shared.list },
) : ImportSource {
    private val appContext: Context = context.applicationContext

    /**
     * The phone's sender directory: catalog, template senders, learned senders and the banks' headers the app ships
     * (8.5). A newly loaded catalog, or list of headers, also moves cards found under `sender:<KEY>` to the issuer it
     * names for KEY (8.7), and the stored views follow.
     */
    val senders: SenderRegistry = SenderRegistry(
        installedVersion = installedCatalogVersion,
        loadSenders = loadSenders,
        templateSetVersion = { data.syncState.templateSetVersion() },
        loadTemplateKeys = {
            data.templates.all().filter { it.template.status != TemplateStatus.WITHDRAWN }.flatMapTo(HashSet()) { it.template.senders }
        },
        learnedStore = data.learnedSenders,
        loadRefused = { derived.refusedSenders() },
        onListed = { listed, banks -> if (rekeyForCatalog(data, listed, banks, bankSenders().issuers)) derived.refresh() },
        // Only when the inbox was read under fewer keys: every process start loads the directory from nothing.
        onGrew = { learned -> if (cursor.senderKeys()?.containsAll(senders.knownKeys()) == false) onDirectoryGrew(learned) },
        headerClasses = headerClasses,
        bankSenders = bankSenders,
    )
    val gatedConsent = GatedConsent(consent)
    val instruments: InstrumentStore = RepositoryInstrumentStore(data)
    val notifier: NewInstrumentNotifier = NotificationInstrumentNotifier(appContext)
    val resolver = StoreInstrumentResolver(instruments, notifier, countsNowhere = { key -> derived.reportsNoCard(key) })
    val cursor = PrefsBackfillCursorStore(appContext)
    val queries: BacklogQueries = RepositoryBacklogQueries(data)

    /** Messages the receiver, a consent retry, the backfill or the charging batch is working on: one run per message at a time. */
    val inFlight = InFlightIds()

    private val gatedLlm = GatedLlm(llm)

    val corePipeline = DefaultParsePipeline(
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
        instrumentResolver = resolver,
        eventFactory = factory,
        store = RepositoryRawSmsStore(data),
        clock = clock,
        admissionGate = StructuralAdmissionGate(),
        learnedSenders = senders.learned,
        structural = RuleStructuralExtractor(),
    )
    val pipeline: SmsPipeline = CoreSmsPipeline(corePipeline)

    /** Stored duplicate marks and balance anchors. Also run after two cards became one (AndroidUiHooks.refreshDerivedViews). */
    val derived: DerivedViewsRefresher = DerivedViewsRefresher(
        RepositoryDerivedStore(data),
        DefaultUpiDeduplicator(),
        DefaultBalanceTracker(),
        crossSender = DefaultCrossSenderDeduplicator(),
        listedSenders = { data.syncState.listedSenders() },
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
        ContentResolverInboxReader(appContext.contentResolver),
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
    )
    private val held = HeldMessages(
        queries, senders.filter, inFlight, delete = data.rawSms::deleteUnread, clock,
        countsNowhere = { key -> senders.isTested(key) && derived.reportsNoCard(key) },
    )
    private val reviewAgain = ReviewAgain(
        pipeline, queries, derived, inFlight,
        offeredTo = { data.syncState.reviewOfferedTo() },
        setOfferedTo = { data.syncState.setReviewOfferedTo(it) },
    )
    val backlog = SmsBacklogProcessor(pipeline, queries, backfill, derived, inFlight = inFlight, modelAtStart = gatedLlm::atStart, isHeld = held::isHeld)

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
     * A catalog was installed or templates were synced: the directory is rebuilt now and not at the next message, so
     * cards found before their bank was listed move to it at once and the inbox is read again for any new sender.
     */
    suspend fun directoryChanged() {
        senders.templatesChanged()
        senders.refresh()
    }

    /** True once the directory holds a catalog's senders. The import does not need it; it only waits a little for it. */
    override suspend fun hasCardList(): Boolean {
        senders.refresh()
        return senders.hasCatalog
    }

    /** Messages the receiver just got. [ArrivalResult.needsBatch] means a batch run should follow. */
    suspend fun onArrival(messages: List<IncomingSms>): ArrivalResult {
        prepare()
        return ingestion.onArrival(messages)
    }

    /** Inbox backfill (fast stages only; the slow ones are deferred). Needs READ_SMS. Works with no catalog installed. */
    override suspend fun runBackfill(
        shouldStop: () -> Boolean,
        onProgress: suspend (ImportProgress?) -> Unit,
        onBatch: suspend (BackfillStats) -> Unit,
    ): BackfillStats {
        prepare()
        withContext(DeferSlowStages) { reviewAgain.run(shouldStop) }
        // After the read, not before: an old message may be what confirms the sender of the next one. A read that did not
        // finish may still find it, so then nothing is deleted.
        return backfill.run(shouldStop, onProgress, onBatch).also { if (it.finished) held.expire() }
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
            reviewAgain.run(shouldStop)
            backlog.run(reparse, canReadInbox, shouldStop, reparseSenders)
        }
    }

    /** The user approved the scrubbed preview of a stored message (UiHooks.retryWithConsent). */
    suspend fun retryWithConsent(id: RawSmsId, previewedText: String): ConsentRetry {
        prepare()
        return ingestion.retryWithConsent(id, previewedText)
    }

    private companion object {
        const val TAG = "SmsModule"
    }
}
