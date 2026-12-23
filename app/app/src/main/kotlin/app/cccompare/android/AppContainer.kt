package app.cccompare.android

import android.content.Context
import android.util.Log
import app.cccompare.android.data.AppDatabase
import app.cccompare.android.data.DataModule
import app.cccompare.android.data.DatabaseFactory
import app.cccompare.android.data.repository.CategoryOverrideRepository
import app.cccompare.android.llm.GeminiNanoLlm
import app.cccompare.android.llm.MlKitPromptModel
import app.cccompare.android.llm.NoPromptModel
import app.cccompare.android.llm.PromptModel
import app.cccompare.android.net.NetBuildConfig
import app.cccompare.android.net.NetGraph
import app.cccompare.android.net.RepositoryCatalogStore
import app.cccompare.android.net.RepositorySyncStateStore
import app.cccompare.android.net.RepositoryTemplateStore
import app.cccompare.android.sms.CatalogMerchants
import app.cccompare.android.sms.SmsModule
import app.cccompare.android.sms.SmsWork
import app.cccompare.core.model.catalog.CatalogSnapshot
import app.cccompare.core.model.serialization.CoreJson
import app.cccompare.core.parsing.detect.KeywordEventDetector
import app.cccompare.core.parsing.pipeline.DefaultEventFactory
import app.cccompare.core.parsing.scrub.RuleScrubber
import app.cccompare.core.parsing.template.DefaultTemplateEngine
import app.cccompare.core.parsing.template.LiteralExtractionGuard
import app.cccompare.core.ports.ConsentDecision
import app.cccompare.core.ports.TemplateBackend
import app.cccompare.core.ports.TemplateBackendResult
import app.cccompare.core.ports.TemplateRequest
import app.cccompare.core.ports.TemplateSync
import app.cccompare.core.ports.UploadConsent
import java.time.Clock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/**
 * Manual dependency container (no annotation-processing DI). One instance per process, owned by
 * [CcCompareApplication]. Everything is created lazily so the encrypted database is opened only when first used;
 * the application warms the SMS graph on a background thread at start-up.
 */
class AppContainer(context: Context) {
    val appContext: Context = context.applicationContext

    /** Application-lifetime scope for work that must outlive a screen. */
    val appScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    val clock: Clock = Clock.systemUTC()

    val database: AppDatabase by lazy { DatabaseFactory.open(appContext) }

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
     * AWAITING_UPLOAD_CONSENT; the review screen approves one exact preview (GatedConsent.approve).
     */
    val consent = UploadConsent { _, _, _ -> ConsentDecision.ASK_LATER }

    // ------------------------------------------------------------------ llm package

    private val promptModel: PromptModel by lazy {
        // Phones without AICore may fail to create the client; they simply have no on-device model (D17).
        runCatching<PromptModel> { MlKitPromptModel() }.getOrElse { NoPromptModel }
    }

    val geminiNano: GeminiNanoLlm by lazy { GeminiNanoLlm(promptModel) }

    // ------------------------------------------------------------------ net package

    /**
     * Null when the build is misconfigured (for example a release build without a token or catalog key): sync and
     * backend templating are then off, and everything local keeps working.
     */
    val net: NetGraph? by lazy {
        runCatching {
            NetGraph(
                config = NetBuildConfig(
                    apiBaseUrl = BuildConfig.API_BASE_URL,
                    appToken = BuildConfig.APP_TOKEN,
                    catalogKeys = BuildConfig.CATALOG_KEYS,
                    debug = BuildConfig.DEBUG,
                ),
                catalogStore = RepositoryCatalogStore(data),
                templateStore = RepositoryTemplateStore(data),
                syncState = RepositorySyncStateStore(data),
                // D54: new or changed templates re-run over unparsed and queued messages.
                onTemplatesChanged = { SmsWork.enqueueReparse(appContext) },
                clock = clock,
            )
        }.onFailure { Log.e(TAG, "network sync disabled: ${it.message}") }.getOrNull()
    }

    val templateBackend: TemplateBackend get() = net?.templateBackend ?: OfflineTemplateBackend

    // ------------------------------------------------------------------ sms package

    private val smsModule: SmsModule? by lazy {
        runCatching {
            SmsModule(
                context = appContext,
                data = data,
                engine = templateEngine,
                detector = detector,
                llm = geminiNano,
                guard = guard,
                scrubber = scrubber,
                consent = consent,
                backend = templateBackend,
                factory = eventFactory,
                installedCatalogVersion = { data.syncState.catalogVersion() },
                loadSenders = {
                    // Corrections must be in memory before the pipeline categorises anything.
                    categoryOverrides.load()
                    activeCatalog()?.also(merchants::update)?.senders
                },
                clock = clock,
                // D54: a template the backend wrote for one message re-runs over the other waiting messages too.
                onDirectTemplateStored = { SmsWork.enqueueReparse(appContext) },
            )
        }.onFailure { Log.e(TAG, "SMS processing unavailable: ${it.javaClass.simpleName}") }.getOrNull()
    }

    /** SMS ingestion graph. Null only if the encrypted database could not be opened. */
    val sms: SmsModule? get() = smsModule

    /** The active, verified catalog snapshot, decoded; null when none is installed or it does not decode. */
    suspend fun activeCatalog(): CatalogSnapshot? {
        val stored = data.catalog.active() ?: return null
        return runCatching { CoreJson.decodeFromString(CatalogSnapshot.serializer(), stored.bytes.toString(Charsets.UTF_8)) }.getOrNull()
    }

    private companion object {
        const val TAG = "AppContainer"
    }
}

/** Used when the build has no usable API configuration: never sends anything. */
private object OfflineTemplateBackend : TemplateBackend {
    override suspend fun requestTemplate(request: TemplateRequest): TemplateBackendResult =
        TemplateBackendResult.Unavailable(null)

    override suspend fun fetchTemplates(sinceVersion: Long): TemplateSync =
        throw IllegalStateException("network sync is not configured in this build")
}
