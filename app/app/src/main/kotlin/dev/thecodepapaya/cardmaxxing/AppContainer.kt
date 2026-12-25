package dev.thecodepapaya.cardmaxxing

import android.content.Context
import android.util.Log
import dev.thecodepapaya.cardmaxxing.data.AppDatabase
import dev.thecodepapaya.cardmaxxing.data.DataModule
import dev.thecodepapaya.cardmaxxing.data.DatabaseFactory
import dev.thecodepapaya.cardmaxxing.data.repository.CategoryOverrideRepository
import dev.thecodepapaya.cardmaxxing.llm.GeminiNanoLlm
import dev.thecodepapaya.cardmaxxing.llm.MlKitPromptModel
import dev.thecodepapaya.cardmaxxing.llm.NoPromptModel
import dev.thecodepapaya.cardmaxxing.llm.PromptModel
import dev.thecodepapaya.cardmaxxing.net.CatalogStore
import dev.thecodepapaya.cardmaxxing.net.NetBuildConfig
import dev.thecodepapaya.cardmaxxing.net.NetGraph
import dev.thecodepapaya.cardmaxxing.net.RepositoryCatalogStore
import dev.thecodepapaya.cardmaxxing.net.RepositorySyncStateStore
import dev.thecodepapaya.cardmaxxing.net.RepositoryTemplateStore
import dev.thecodepapaya.cardmaxxing.net.SyncCoordinator
import dev.thecodepapaya.cardmaxxing.sms.CatalogMerchants
import dev.thecodepapaya.cardmaxxing.sms.SmsModule
import dev.thecodepapaya.cardmaxxing.sms.SmsWork
import dev.thecodepapaya.cardmaxxing.core.model.catalog.CatalogSnapshot
import dev.thecodepapaya.cardmaxxing.core.model.catalog.SignatureEnvelope
import dev.thecodepapaya.cardmaxxing.core.model.serialization.CoreJson
import dev.thecodepapaya.cardmaxxing.core.parsing.detect.KeywordEventDetector
import dev.thecodepapaya.cardmaxxing.core.parsing.pipeline.DefaultEventFactory
import dev.thecodepapaya.cardmaxxing.core.parsing.scrub.RuleScrubber
import dev.thecodepapaya.cardmaxxing.core.parsing.template.DefaultTemplateEngine
import dev.thecodepapaya.cardmaxxing.core.parsing.template.LiteralExtractionGuard
import dev.thecodepapaya.cardmaxxing.core.ports.ConsentDecision
import dev.thecodepapaya.cardmaxxing.core.ports.TemplateBackend
import dev.thecodepapaya.cardmaxxing.core.ports.TemplateBackendResult
import dev.thecodepapaya.cardmaxxing.core.ports.TemplateRequest
import dev.thecodepapaya.cardmaxxing.core.ports.TemplateSync
import dev.thecodepapaya.cardmaxxing.core.ports.UploadConsent
import java.time.Clock
import java.time.Instant
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/**
 * Manual dependency container (no annotation-processing DI). One instance per process, owned by
 * [CardMaxxingApplication]. Everything is created lazily so the encrypted database is opened only when first used;
 * the application warms the SMS graph on a background thread at start-up.
 */
class AppContainer(context: Context, openDatabase: (Context) -> AppDatabase = { DatabaseFactory.open(it) }) {
    val appContext: Context = context.applicationContext

    /** Application-lifetime scope for work that must outlive a screen. */
    val appScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default + logUncaught)

    val clock: Clock = Clock.systemUTC()

    val database: AppDatabase by lazy { openDatabase(appContext) }

    val data: DataModule by lazy { DataModule(database) }

    // ------------------------------------------------------------------ pure parsing ports (core-parsing)

    val templateEngine = DefaultTemplateEngine()
    val scrubber = RuleScrubber()
    val detector = KeywordEventDetector()
    val guard = LiteralExtractionGuard()

    /**
     * The user's merchant category corrections (P1), persisted in the encrypted database. Loaded into memory before
     * the first message is categorised (see loadSenders below) and on the first correction.
     */
    val categoryOverrides: CategoryOverrideRepository by lazy { CategoryOverrideRepository(database, appScope, clock) }

    /** Merchant keys and spend categories (core-merchant), for the installed catalog, with the user's corrections. */
    val merchants: CatalogMerchants by lazy { CatalogMerchants(categoryOverrides) }

    /** Every spend category stored on an event comes from [merchants]. */
    val eventFactory = DefaultEventFactory { merchants.normaliser }

    /**
     * D42: nothing is uploaded without the user seeing the scrubbed preview. The pipeline queues the message as
     * AWAITING_UPLOAD_CONSENT once the phone's own model could not read it; the review screen approves one exact preview
     * (GatedConsent.approve).
     */
    val consent = UploadConsent { _, _, _, _ -> ConsentDecision.ASK_LATER }

    // ------------------------------------------------------------------ llm package

    private val promptModel: PromptModel by lazy {
        // Phones without AICore may fail to create the client; they simply have no on-device model (D17).
        runCatching<PromptModel> { MlKitPromptModel() }.getOrElse { NoPromptModel }
    }

    val geminiNano: GeminiNanoLlm by lazy { GeminiNanoLlm(promptModel) }

    // ------------------------------------------------------------------ net package

    /**
     * Null when the build is misconfigured (for example a release build without a token or catalog key): sync and
     * backend templating are then off for good, and everything local keeps working. Also null while the encrypted
     * database does not open; the next use tries again.
     */
    val net: NetGraph? get() = netGraph.getOrNull()?.getOrNull()

    /** Null while the encrypted database does not open. Throws when the build is misconfigured, which no retry can fix. */
    fun syncCoordinator(): SyncCoordinator? = netGraph.getOrNull()?.getOrThrow()?.coordinator

    /** The inner result is the build's configuration, which cannot change; only opening [data] is tried again. */
    private val netGraph = KeptOnSuccess(TAG, "network sync") {
        val opened = data
        if (BuildConfig.DEBUG) Log.i(TAG, "API target ${BuildConfig.API_TARGET}: ${BuildConfig.API_BASE_URL}")
        runCatching {
            NetGraph(
                config = NetBuildConfig(
                    apiBaseUrl = BuildConfig.API_BASE_URL,
                    appToken = BuildConfig.APP_TOKEN,
                    catalogKeys = BuildConfig.CATALOG_KEYS,
                    debug = BuildConfig.DEBUG,
                ),
                catalogStore = DirectoryCatalogStore(RepositoryCatalogStore(opened)) { directoryChanged() },
                templateStore = RepositoryTemplateStore(opened),
                syncState = RepositorySyncStateStore(opened),
                // D54: new or changed templates re-run over unparsed and queued messages, and over the structural
                // parses from the senders they name. Their senders join the phone's directory (8.5).
                onTemplatesChanged = { applied ->
                    directoryChanged()
                    SmsWork.enqueueReparse(appContext, applied.changed.flatMap { it.senders })
                },
                clock = clock,
            )
        }.onFailure { Log.e(TAG, "network sync disabled: ${it.javaClass.simpleName}") }
    }

    val templateBackend: TemplateBackend get() = net?.templateBackend ?: OfflineTemplateBackend

    // ------------------------------------------------------------------ sms package

    /** Asks for [templateBackend] on every call: it may be [OfflineTemplateBackend] only until the database opens. */
    private val currentBackend = object : TemplateBackend {
        override suspend fun requestTemplate(request: TemplateRequest) = templateBackend.requestTemplate(request)
        override suspend fun fetchTemplates(sinceVersion: Long) = templateBackend.fetchTemplates(sinceVersion)
    }

    private val smsModule = KeptOnSuccess(TAG, "SMS processing") {
        SmsModule(
            context = appContext,
            data = data,
            engine = templateEngine,
            detector = detector,
            llm = geminiNano,
            guard = guard,
            scrubber = scrubber,
            consent = consent,
            backend = currentBackend,
            factory = eventFactory,
            installedCatalogVersion = { data.syncState.catalogVersion() },
            loadSenders = { activeCatalog()?.also { useCategories(it) }?.senders },
            clock = clock,
            // D54: a template the backend wrote for one message re-runs over the other waiting messages too.
            onDirectTemplateStored = { SmsWork.enqueueReparse(appContext, it.senders) },
            // Corrections must be in memory before the pipeline categorises anything; messages are read with no
            // catalog too (8.5), so this cannot wait for one to load.
            beforeMessages = { categoryOverrides.load() },
            // A sender the directory did not know: a charging batch reads the inbox once more for it (8.1), the next one
            // for a listed or template sender, a later one for all the senders the phone learned meanwhile.
            onDirectoryGrew = { learned -> if (learned) SmsWork.enqueueReadAgain(appContext) else SmsWork.enqueueBatch(appContext) },
        )
    }

    /**
     * Spend categories come from [catalog] from now on. Payments stored before it was installed had none, or the bundled
     * rules' (CatalogMerchants), so once per catalog version the stored ones are settled too.
     */
    private suspend fun useCategories(catalog: CatalogSnapshot) {
        categoryOverrides.load()
        merchants.update(catalog)
        if (data.syncState.categoriesOfCatalog() == catalog.snapshotVersion) return
        data.events.recategorise(merchants::recategorised)
        data.syncState.setCategoriesOfCatalog(catalog.snapshotVersion)
    }

    /**
     * A catalog was installed or templates were synced: the phone's sender directory is rebuilt at once, which also
     * moves cards found under a sender to the bank a new catalog names for it (8.7). Never fails the sync that called
     * it: every later message brings the directory up to date as well.
     */
    private suspend fun directoryChanged() {
        try {
            sms?.directoryChanged()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "sender directory not rebuilt: ${e.javaClass.simpleName}")
        }
    }

    /** SMS ingestion graph. Null while the encrypted database does not open; the next use tries again. */
    val sms: SmsModule? get() = smsModule.getOrNull()

    /** The active, verified catalog snapshot, decoded; null when none is installed or it does not decode. */
    suspend fun activeCatalog(): CatalogSnapshot? {
        val stored = data.catalog.active() ?: return null
        return runCatching { CoreJson.decodeFromString(CatalogSnapshot.serializer(), stored.bytes.toString(Charsets.UTF_8)) }.getOrNull()
    }

    private companion object {
        const val TAG = "AppContainer"
    }
}

/** [CatalogStore] that says when a snapshot was installed, so what depends on the catalog's senders follows at once. */
internal class DirectoryCatalogStore(private val delegate: CatalogStore, private val onInstalled: suspend () -> Unit) : CatalogStore by delegate {
    override suspend fun install(bytes: ByteArray, envelope: SignatureEnvelope, snapshot: CatalogSnapshot, installedAt: Instant) {
        delegate.install(bytes, envelope, snapshot, installedAt)
        onInstalled()
    }
}

/**
 * A value built on first use and then kept. When [create] fails, the exception's type is logged, the caller gets null and
 * the next call tries again, so one failed database open does not switch a feature off for the life of the process.
 */
internal class KeptOnSuccess<T : Any>(private val tag: String, private val what: String, private val create: () -> T) {
    @Volatile
    private var value: T? = null

    fun getOrNull(): T? = value ?: synchronized(this) {
        value ?: runCatching(create)
            .onSuccess { value = it }
            .onFailure { Log.e(tag, "$what unavailable: ${it.javaClass.simpleName}") }
            .getOrNull()
    }
}

/**
 * Backstop of the app's scope: background work that fails without handling it does not take the app down. The type only,
 * because an exception's message can hold what it was working on.
 */
internal val logUncaught = CoroutineExceptionHandler { _, e -> Log.e("AppContainer", "background work failed: ${e.javaClass.simpleName}") }

/** Used when the build has no usable API configuration: never sends anything. */
private object OfflineTemplateBackend : TemplateBackend {
    override suspend fun requestTemplate(request: TemplateRequest): TemplateBackendResult =
        TemplateBackendResult.Unavailable(null)

    override suspend fun fetchTemplates(sinceVersion: Long): TemplateSync =
        throw IllegalStateException("network sync is not configured in this build")
}
