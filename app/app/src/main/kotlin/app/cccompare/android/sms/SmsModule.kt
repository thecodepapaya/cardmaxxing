package app.cccompare.android.sms

import android.content.Context
import app.cccompare.android.data.DataModule
import app.cccompare.core.domain.DefaultBalanceTracker
import app.cccompare.core.domain.DefaultUpiDeduplicator
import app.cccompare.core.model.RawSmsId
import app.cccompare.core.model.catalog.Sender
import app.cccompare.core.ports.EventDetector
import app.cccompare.core.ports.EventFactory
import app.cccompare.core.ports.ExtractionGuard
import app.cccompare.core.ports.IncomingSms
import app.cccompare.core.ports.OnDeviceLlm
import app.cccompare.core.ports.ParseOutcome
import app.cccompare.core.ports.Scrubber
import app.cccompare.core.ports.TemplateBackend
import app.cccompare.core.ports.TemplateEngine
import app.cccompare.core.ports.UploadConsent
import java.time.Clock

/**
 * The sms package's object graph, built once by the app container. Every entry point refreshes the sender
 * registry first, so the filter always reflects the installed catalog.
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
    backend: TemplateBackend?,
    factory: EventFactory,
    /** Installed catalog version (cheap). */
    installedCatalogVersion: suspend () -> Long?,
    /** The active, verified catalog's sender registry, or null when none is installed. */
    loadSenders: suspend () -> List<Sender>?,
    clock: Clock = Clock.systemUTC(),
) {
    private val appContext: Context = context.applicationContext

    val senders = SenderRegistry(installedCatalogVersion, loadSenders)
    val store: SmsStore = RepositorySmsStore(data)
    val templates: SmsTemplateStore = RepositoryTemplateStore(data)
    val instruments: InstrumentStore = RepositoryInstrumentStore(data)
    val notifier: NewInstrumentNotifier = NotificationInstrumentNotifier(appContext)
    val resolver = StoreInstrumentResolver(instruments, notifier)
    val cursor = PrefsBackfillCursorStore(appContext)

    val pipeline = SmsParsePipeline(
        senderFilter = senders::current,
        engine = engine,
        detector = detector,
        llm = llm,
        guard = guard,
        scrubber = scrubber,
        consent = consent,
        backend = backend,
        resolver = resolver,
        factory = factory,
        store = store,
        templates = templates,
        clock = clock,
    )

    val derived = DerivedViewsRefresher(RepositoryDerivedStore(data), DefaultUpiDeduplicator(), DefaultBalanceTracker())
    val ingestion = SmsIngestion(senders::current, pipeline, derived)
    val backfill = InboxBackfill(ContentResolverInboxReader(appContext.contentResolver), senders::current, pipeline, cursor, derived)
    val backlog = SmsBacklogProcessor(pipeline, store, templates, backfill, derived)

    /** Messages the receiver just got. */
    suspend fun onArrival(messages: List<IncomingSms>): List<ParseOutcome> {
        senders.refresh()
        return ingestion.onArrival(messages)
    }

    /** Inbox backfill (fast stages). Needs READ_SMS. */
    suspend fun runBackfill(shouldStop: () -> Boolean, onBatch: suspend (BackfillStats) -> Unit): BackfillStats {
        senders.refresh()
        return backfill.run(shouldStop, onBatch)
    }

    /** The charging batch: catch-up, D54 re-parse when [reparse], slow stages for the backlog. */
    suspend fun runBacklog(reparse: Boolean, canReadInbox: Boolean, shouldStop: () -> Boolean): BacklogReport {
        senders.refresh()
        return backlog.run(reparse, canReadInbox, shouldStop)
    }

    /** The user approved the scrubbed preview of a stored message (UiHooks.retryWithConsent). */
    suspend fun retryWithConsent(id: RawSmsId): ParseOutcome {
        senders.refresh()
        return ingestion.retryWithConsent(id)
    }
}
