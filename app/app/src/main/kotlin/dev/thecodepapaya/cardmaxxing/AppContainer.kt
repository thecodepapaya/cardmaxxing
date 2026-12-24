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
import dev.thecodepapaya.cardmaxxing.net.NetBuildConfig
import dev.thecodepapaya.cardmaxxing.net.NetGraph
import dev.thecodepapaya.cardmaxxing.net.RepositoryCatalogStore
import dev.thecodepapaya.cardmaxxing.net.RepositorySyncStateStore
import dev.thecodepapaya.cardmaxxing.net.RepositoryTemplateStore
import dev.thecodepapaya.cardmaxxing.sms.CatalogMerchants
import dev.thecodepapaya.cardmaxxing.sms.SmsModule
import dev.thecodepapaya.cardmaxxing.sms.SmsWork
import dev.thecodepapaya.cardmaxxing.core.model.catalog.CatalogSnapshot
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
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/**
 * Manual dependency container (no annotation-processing DI). One instance per process, owned by
 * [CardMaxxingApplication]. Everything is created lazily so the encrypted database is opened only when first used;
 * the application warms the SMS graph on a background thread at start-up.
 */
class AppContainer(context: Context) {
    val appContext: Context = context.applicationContext

    /** Application-lifetime scope for work that must outlive a screen. */
    val appScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default + logUncaught)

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
     * backend templating are then off, and everything local keeps working.
     */
    val net: NetGraph? by lazy {
        if (BuildConfig.DEBUG) Log.i(TAG, "API target ${BuildConfig.API_TARGET}: ${BuildConfig.API_BASE_URL}")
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
        }.onFailure { Log.e(TAG, "network sync disabled: ${it.javaClass.simpleName}") }.getOrNull()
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
