package dev.thecodepapaya.cardmaxxing.sms

import android.content.Context
import dev.thecodepapaya.cardmaxxing.data.DataModule
import dev.thecodepapaya.cardmaxxing.core.domain.DefaultBalanceTracker
import dev.thecodepapaya.cardmaxxing.core.domain.DefaultUpiDeduplicator
import dev.thecodepapaya.cardmaxxing.core.model.RawSmsId
import dev.thecodepapaya.cardmaxxing.core.model.catalog.Sender
import dev.thecodepapaya.cardmaxxing.core.model.template.SmsTemplate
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

/**
 * The sms package's object graph, built once by the app container. It wires core-parsing's [DefaultParsePipeline]
 * to the data package and adds the Android side: receiver entry point, inbox backfill, the charging batch, new-card
 * prompts and the derived-view refresh. Every entry point refreshes the sender registry first, so the filter always
 * reflects the installed catalog.
 *
 * The parsing ports come from the pure modules and the llm, net and ui packages; this module only wires them.
 */
class SmsModule(
    context: Context,
    data: DataModule,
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
) {
    private val appContext: Context = context.applicationContext

    val senders = SenderRegistry(installedCatalogVersion, loadSenders)
    val gatedConsent = GatedConsent(consent)
    val instruments: InstrumentStore = RepositoryInstrumentStore(data)
    val notifier: NewInstrumentNotifier = NotificationInstrumentNotifier(appContext)
    val resolver = StoreInstrumentResolver(instruments, notifier)
    val cursor = PrefsBackfillCursorStore(appContext)
    val queries: BacklogQueries = RepositoryBacklogQueries(data)

    /** Messages the receiver, a consent retry, the backfill or the charging batch is working on: one run per message at a time. */
    val inFlight = InFlightIds()

    private val gatedLlm = GatedLlm(llm)

    val corePipeline = DefaultParsePipeline(
        senderFilter = senders.filter,
        templateEngine = engine,
        templateRepository = DirectTemplateReparseTrigger(RepositoryPipelineTemplateStore(data), onDirectTemplateStored),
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
    )
    val pipeline: SmsPipeline = CoreSmsPipeline(corePipeline)

    val derived = DerivedViewsRefresher(RepositoryDerivedStore(data), DefaultUpiDeduplicator(), DefaultBalanceTracker())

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
        acceptedSenderKeys = senders::acceptedSenderKeys,
        storageWorks = {
            data.syncState.checkWritable()
            true
        },
        inFlight = inFlight,
        clock = clock,
        modelAtStart = gatedLlm::atStart,
    )
    val backlog = SmsBacklogProcessor(pipeline, queries, backfill, derived, inFlight = inFlight, modelAtStart = gatedLlm::atStart)

    /** Messages the receiver just got. [ArrivalResult.needsBatch] means a batch run should follow. */
    suspend fun onArrival(messages: List<IncomingSms>): ArrivalResult {
        senders.refresh()
        return ingestion.onArrival(messages)
    }

    /**
     * Inbox backfill (templates only; slow stages deferred). Needs READ_SMS. Null when no sender registry is loaded
     * yet (no catalog installed, or its snapshot failed to load): nothing was read and the caller should retry later.
     */
    suspend fun runBackfill(
        shouldStop: () -> Boolean,
        onProgress: suspend (ImportProgress) -> Unit,
        onBatch: suspend (BackfillStats) -> Unit,
    ): BackfillStats? {
        senders.refresh()
        return backfill.run(shouldStop, onProgress, onBatch)
    }

    /** The charging batch: catch-up, the D54 re-parse when [reparse], slow stages for the backlog. */
    suspend fun runBacklog(reparse: Boolean, canReadInbox: Boolean, shouldStop: () -> Boolean): BacklogReport {
        senders.refresh()
        return backlog.run(reparse, canReadInbox, shouldStop)
    }

    /** The user approved the scrubbed preview of a stored message (UiHooks.retryWithConsent). */
    suspend fun retryWithConsent(id: RawSmsId, previewedText: String): ConsentRetry {
        senders.refresh()
        return ingestion.retryWithConsent(id, previewedText)
    }
}
