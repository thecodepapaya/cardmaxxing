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
import dev.thecodepapaya.cardmaxxing.net.CatalogKeys
import dev.thecodepapaya.cardmaxxing.net.NetBuildConfig
import dev.thecodepapaya.cardmaxxing.net.NetGraph
import dev.thecodepapaya.cardmaxxing.net.PackSync
import dev.thecodepapaya.cardmaxxing.pack.CurrentPack
import dev.thecodepapaya.cardmaxxing.pack.PackPart
import dev.thecodepapaya.cardmaxxing.pack.PackStore
import dev.thecodepapaya.cardmaxxing.sms.CatalogMerchants
import dev.thecodepapaya.cardmaxxing.sms.SmsModule
import dev.thecodepapaya.cardmaxxing.sms.SmsPermissions
import dev.thecodepapaya.cardmaxxing.sms.SmsWork
import dev.thecodepapaya.cardmaxxing.core.parsing.pipeline.DefaultEventFactory
import dev.thecodepapaya.cardmaxxing.core.parsing.scrub.RuleScrubber
import dev.thecodepapaya.cardmaxxing.core.parsing.template.DefaultTemplateEngine
import dev.thecodepapaya.cardmaxxing.core.ports.ConsentDecision
import dev.thecodepapaya.cardmaxxing.core.ports.EventDetector
import dev.thecodepapaya.cardmaxxing.core.ports.ExtractionGuard
import dev.thecodepapaya.cardmaxxing.core.ports.TemplateBackend
import dev.thecodepapaya.cardmaxxing.core.ports.TemplateBackendResult
import dev.thecodepapaya.cardmaxxing.core.ports.UploadConsent
import java.time.Clock
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Manual dependency container (no annotation-processing DI). One instance per process, owned by
 * [CardMaxxingApplication]. Everything is created lazily so the encrypted database is opened only when first used;
 * the application warms the SMS graph on a background thread at start-up.
 */
class AppContainer(context: Context, val packs: CurrentPack = CurrentPack.shared, openDatabase: (Context) -> AppDatabase = { DatabaseFactory.open(it) }) {
    val appContext: Context = context.applicationContext

    /** Application-lifetime scope for work that must outlive a screen. */
    val appScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default + logUncaught)

    val clock: Clock = Clock.systemUTC()

    val database: AppDatabase by lazy { openDatabase(appContext) }

    val data: DataModule by lazy { DataModule(database) }

    // ------------------------------------------------------------------ data pack

    /** Without usable keys no stored pack verifies, and the bundled one is used. */
    private val packStore: PackStore by lazy {
        val keys = runCatching { CatalogKeys.forBuild(BuildConfig.CATALOG_KEYS, allowTestKey = BuildConfig.DEBUG) }
        PackStore(data, packs, keys.getOrElse { CatalogKeys.of(emptyMap(), allowTestKey = false) }, clock)
    }

    private val followingUp = Mutex()

    /**
     * The active pack is chosen (once per process) and what its parts set off is done or queued. Cheap when there is
     * nothing to do. Runs before anything is parsed or sent; throws while the database does not open.
     */
    private suspend fun preparePack() {
        packStore.load()
        followUp()
    }

    /**
     * The work of data-pack.md section 8, "What a changed part sets off": worked out by comparing the active pack's parts
     * with the hashes recorded when the work was last done, so a process that dies in between does it at the next start.
     * Never fails what called it: it is tried again before the next message.
     */
    private suspend fun followUp() = followingUp.withLock {
        try {
            val pack = packs.pack
            val now = PackPart.entries.associate { it.id to pack.sha256(it) }
            val applied = data.syncState.packApplied()
            if (applied != now) {
                fun changed(vararg parts: PackPart) = parts.any { applied[it.id] != now[it.id] }
                categoryOverrides.load()
                if (changed(PackPart.CATALOG, PackPart.MERCHANT_RULES)) data.events.recategorise(merchants::recategorised)
                if (changed(PackPart.CATALOG, PackPart.BANK_SENDERS, PackPart.TEMPLATES, PackPart.WALLETS)) sms?.directoryChanged()
                // Payments in other currencies that waited for a rate get their estimate (phone-data-model.md 8.8).
                if (changed(PackPart.FX_RATES)) sms?.derived?.refresh()
                if (changed(PackPart.TEMPLATES)) SmsWork.enqueueReparse(appContext, pack.templates.senders)
                data.syncState.setPackApplied(now)
            }
            // Another version of the app or another pack reads messages otherwise: all of them are read again (8.1, P93).
            if (SmsPermissions.canReadInbox(appContext) && sms?.mustReadAgain() == true) SmsWork.enqueueBackfill(appContext)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "new pack not followed up yet: ${e.javaClass.simpleName}")
        }
    }

    /** At app start, off the main thread: opens the database, chooses the pack and settles accounts an update left to settle. */
    suspend fun warmUp() {
        val sms = sms ?: return
        preparePack()
        sms.settleAccounts()
    }

    /** The app came on screen: messages the receiver missed are read now (8.1, P93). Failures are only logged ([logUncaught]). */
    fun catchUpInbox() {
        appScope.launch(Dispatchers.IO) {
            if (SmsPermissions.canReadInbox(appContext) && sms?.catchUp() == true) SmsWork.enqueueBatch(appContext)
        }
    }

    // ------------------------------------------------------------------ pure parsing ports (core-parsing)

    val templateEngine = DefaultTemplateEngine()
    val scrubber = RuleScrubber()

    /** Both read with the words of the pack that is active when they are asked. */
    val detector = EventDetector { senderKey, text -> packs.pack.wording.detector.detect(senderKey, text) }
    val guard = ExtractionGuard { text, receivedAt, extraction -> packs.pack.wording.guard.check(text, receivedAt, extraction) }

    /**
     * The user's merchant category corrections (P1), persisted in the encrypted database. Loaded into memory before
     * the first message is categorised (see beforeMessages below) and on the first correction.
     */
    val categoryOverrides: CategoryOverrideRepository by lazy { CategoryOverrideRepository(database, appScope, clock) }

    /** Merchant keys and spend categories (core-merchant), for the active pack, with the user's corrections. */
    val merchants: CatalogMerchants by lazy { CatalogMerchants(categoryOverrides) { packs.pack } }

    /** Every spend category stored on an event comes from [merchants]. */
    val eventFactory = DefaultEventFactory({ packs.pack.wording }) { merchants.normaliser }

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
    fun packSync(): PackSync? = netGraph.getOrNull()?.getOrThrow()?.packSync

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
                current = packs,
                store = packStore,
                state = opened.syncState,
                onInstalled = ::followUp,
                clock = clock,
            )
        }.onFailure { Log.e(TAG, "network sync disabled: ${it.javaClass.simpleName}") }
    }

    val templateBackend: TemplateBackend get() = net?.templateBackend ?: OfflineTemplateBackend

    // ------------------------------------------------------------------ sms package

    /** Asks for [templateBackend] on every call: it may be [OfflineTemplateBackend] only until the database opens. */
    private val currentBackend = TemplateBackend { templateBackend.requestTemplate(it) }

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
            pack = { packs.pack },
            clock = clock,
            // D54: a template the backend wrote for one message re-runs over the other waiting messages too.
            onDirectTemplateStored = { SmsWork.enqueueReparse(appContext, it.senders) },
            // Corrections must be in memory before the pipeline categorises anything.
            beforeMessages = {
                preparePack()
                categoryOverrides.load()
            },
            // A sender the directory did not know: a charging batch reads the inbox once more for it (8.1), the next one
            // for a listed or template sender, a later one for all the senders the phone learned meanwhile.
            onDirectoryGrew = { learned -> if (learned) SmsWork.enqueueReadAgain(appContext) else SmsWork.enqueueBatch(appContext) },
        )
    }

    /** SMS ingestion graph. Null while the encrypted database does not open; the next use tries again. */
    val sms: SmsModule? get() = smsModule.getOrNull()

    private companion object {
        const val TAG = "AppContainer"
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
private val OfflineTemplateBackend = TemplateBackend { TemplateBackendResult.Unavailable(null) }
