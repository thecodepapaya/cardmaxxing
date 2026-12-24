package dev.thecodepapaya.cardmaxxing.ui.source

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import dev.thecodepapaya.cardmaxxing.AppContainer
import dev.thecodepapaya.cardmaxxing.data.DataModule
import dev.thecodepapaya.cardmaxxing.net.DailySyncWorker
import dev.thecodepapaya.cardmaxxing.net.SyncStateStore
import dev.thecodepapaya.cardmaxxing.sms.BackfillStatus
import dev.thecodepapaya.cardmaxxing.sms.ConsentRetry
import dev.thecodepapaya.cardmaxxing.sms.SmsModule
import dev.thecodepapaya.cardmaxxing.sms.SmsWork
import dev.thecodepapaya.cardmaxxing.ui.common.attempt
import dev.thecodepapaya.cardmaxxing.core.domain.DefaultBalanceTracker
import dev.thecodepapaya.cardmaxxing.core.domain.DefaultBillingCycleEstimator
import dev.thecodepapaya.cardmaxxing.core.domain.DefaultCrossSenderDeduplicator
import dev.thecodepapaya.cardmaxxing.core.domain.DefaultUpiDeduplicator
import dev.thecodepapaya.cardmaxxing.core.benefits.DefaultBenefitsEngine
import dev.thecodepapaya.cardmaxxing.core.model.EventType
import dev.thecodepapaya.cardmaxxing.core.model.RawSmsId
import dev.thecodepapaya.cardmaxxing.core.model.catalog.CatalogSnapshot
import dev.thecodepapaya.cardmaxxing.core.model.serialization.CoreJson
import dev.thecodepapaya.cardmaxxing.core.ports.LlmAvailability
import dev.thecodepapaya.cardmaxxing.core.ports.LlmExtraction
import dev.thecodepapaya.cardmaxxing.core.ports.OnDeviceLlm
import java.time.Instant
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * [UiHooks] over the Android side of the app: the installed catalog from the data package, WorkManager for the
 * first-launch and manual syncs and the inbox backfill (net and sms packages), a preference for onboarding, and the
 * sms package's consent retry. Nothing here calls the network directly; the workers do.
 */
class AndroidUiHooks(
    context: Context,
    /** The opened data package. Suspends while the encrypted database opens; never called on the main thread's behalf. */
    private val data: suspend () -> DataModule,
    /** The sms graph; null when it could not be built. */
    private val sms: suspend () -> SmsModule?,
    private val scope: CoroutineScope,
) : UiHooks {
    private val appContext = context.applicationContext
    private val work: WorkManager get() = WorkManager.getInstance(appContext)
    // Read lazily, and only from the IO dispatcher (see onboardingDone): loading the file is disk work.
    private val prefs: SharedPreferences by lazy { appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE) }

    /** Bumped when something here may have changed the installed catalog or templates. */
    private val storeTouched = MutableStateFlow(0)

    private val syncStore = object : SyncStateStore {
        override suspend fun lastDailySyncAt(): Instant? = data().syncState.lastDailySyncAt()
        override suspend fun setLastDailySyncAt(at: Instant) = data().syncState.setLastDailySyncAt(at)
    }

    /**
     * The active snapshot, re-read after every completed sync. Snapshots are verified (signature, schema, cross
     * references) by the net package before they are installed, so the stored bytes are decoded as they are. Not
     * shared here: [RepositoryUiSource] shares it, and passes a failure to its collectors.
     */
    private val lastDailySyncAt: Flow<Instant?> = flow { emitAll(data().syncState.observeLastDailySyncAt()) }

    override val catalog: Flow<CatalogSnapshot?> =
        combine(lastDailySyncAt, storeTouched) { _, _ -> loadCatalog() }
            .distinctUntilChanged()
            .flowOn(Dispatchers.Default)

    private suspend fun loadCatalog(): CatalogSnapshot? {
        val stored = data().catalog.active() ?: return null
        return runCatching { CoreJson.decodeFromString(CatalogSnapshot.serializer(), stored.bytes.toString(Charsets.UTF_8)) }.getOrNull()
    }

    override val setupProgress: Flow<SetupProgress> = combine(
        lastDailySyncAt, storeTouched, SmsWork.observeBackfill(appContext),
    ) { _, _, backfill ->
        SetupProgress(
            catalogInstalled = data().syncState.catalogVersion() != null,
            templatesInstalled = data().syncState.templateSetVersion() > 0,
            backfill = backfill.toProgress(),
            missedMessages = backfill.stats.missed,
        )
    }

    override val onboardingDone: Flow<Boolean> = callbackFlow {
        trySend(prefs.getBoolean(KEY_ONBOARDED, false))
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { p, key ->
            if (key == KEY_ONBOARDED) trySend(p.getBoolean(KEY_ONBOARDED, false))
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        awaitClose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }.flowOn(Dispatchers.IO)

    private val syncWork: Flow<List<WorkInfo>> = combine(
        work.getWorkInfosForUniqueWorkFlow(DailySyncWorker.FIRST_LAUNCH_WORK),
        work.getWorkInfosForUniqueWorkFlow(SYNC_NOW_WORK),
    ) { a, b -> a + b }

    override val syncRunning: Flow<Boolean> = syncWork.map { infos -> infos.any { it.state == WorkInfo.State.RUNNING } }

    /** A sync that failed and is waiting to retry, or gave up. Never contains message content. */
    override val lastSyncError: Flow<String?> = syncWork.map { infos ->
        when {
            infos.any { it.state == WorkInfo.State.FAILED } -> "Couldn't download card details"
            infos.any { it.state == WorkInfo.State.ENQUEUED && it.runAttemptCount > 0 } -> "Couldn't download card details. The app will try again"
            else -> null
        }
    }

    override fun startFirstLaunchSync() {
        scope.launch {
            // Separately: a database that does not open must not keep the daily batch from being scheduled.
            attempt { DailySyncWorker.onAppStart(appContext, syncStore) }
                .onFailure { Log.w(TAG, "scheduling the first sync failed: ${it.javaClass.simpleName}") }
            attempt { SmsWork.onAppStart(appContext) }
                .onFailure { Log.w(TAG, "scheduling the daily batch failed: ${it.javaClass.simpleName}") }
        }
    }

    override fun startBackfill(again: Boolean) = SmsWork.enqueueBackfill(appContext, again)

    override fun syncNow() {
        val request = OneTimeWorkRequestBuilder<DailySyncWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 1, TimeUnit.MINUTES)
            .build()
        // Replace, not keep: a check waiting to retry would otherwise swallow the user's "Try again".
        work.enqueueUniqueWork(SYNC_NOW_WORK, ExistingWorkPolicy.REPLACE, request)
    }

    override suspend fun completeOnboarding() {
        withContext(Dispatchers.IO) { prefs.edit().putBoolean(KEY_ONBOARDED, true).apply() }
    }

    override suspend fun retryWithConsent(id: RawSmsId, previewedText: String): ConsentRetry {
        val module = sms() ?: throw IllegalStateException("SMS processing is not set up yet")
        return module.retryWithConsent(id, previewedText).also { storeTouched.value++ }
    }

    /** The stored duplicate marks and balance anchors, recomputed from the events as after any parse. */
    override suspend fun refreshDerivedViews() {
        sms()?.derived?.refresh()
    }

    companion object {
        private const val TAG = "AndroidUiHooks"
        private const val PREFS = "ui"
        private const val KEY_ONBOARDED = "onboarding_done"
        const val SYNC_NOW_WORK = "ui.sync-now"

        internal fun BackfillStatus.toProgress(): BackfillProgress = when (state) {
            BackfillStatus.State.NOT_STARTED -> BackfillProgress.NotStarted
            BackfillStatus.State.RUNNING -> BackfillProgress.Running(progress?.done ?: stats.read, progress?.total)
            BackfillStatus.State.DONE -> BackfillProgress.Done(stats.read, stats.parsed, stats.queued, stats.missed)
            BackfillStatus.State.FAILED -> BackfillProgress.Failed("Some of your past messages haven't been read yet")
        }
    }
}

/** Used when no on-device model is wired: the pipeline and settings then report the LLM as unavailable. */
private object NoOnDeviceLlm : OnDeviceLlm {
    override suspend fun availability(): LlmAvailability = LlmAvailability.UNAVAILABLE
    override suspend fun extract(canonicalText: String, hint: EventType?): LlmExtraction? = null
}

private val uiEnvs = java.util.WeakHashMap<AppContainer, UiEnv>()

/**
 * The process's [UiEnv], built on first use, so an activity re-created on rotation reuses the same source. Cheap and
 * main-thread safe: the encrypted database, the merchant categoriser and the on-device model are only reached from
 * the IO dispatcher, when a screen first collects or acts (see [buildUiEnv]).
 */
fun AppContainer.uiEnv(): UiEnv = synchronized(uiEnvs) {
    uiEnvs.getOrPut(this) { buildUiEnv(this, DeferredOnDeviceLlm { geminiNano }) }
}

/**
 * Builds the screens' [UiEnv] from the app container. MainActivity uses [uiEnv]; call this directly only to pass the
 * same [OnDeviceLlm] the sms package was given (otherwise settings report the on-device model as unavailable).
 *
 * Nothing here opens the database: MainActivity calls this in onCreate, on the main thread, and opening it loads
 * SQLCipher and unwraps the key through the Android Keystore. The container opens it once, on the IO dispatcher, the
 * first time a flow is collected or a write is made; until then the screens show their skeletons. When opening fails
 * the caller gets the error and the next call tries again, so "Try again" on a screen can work.
 */
fun buildUiEnv(container: AppContainer, onDeviceLlm: OnDeviceLlm? = null): UiEnv {
    val data: suspend () -> DataModule = { withContext(Dispatchers.IO) { container.data } }
    val sms: suspend () -> SmsModule? = { withContext(Dispatchers.IO) { container.sms } }
    val hooks = AndroidUiHooks(container.appContext, data, sms, container.appScope)
    val source = RepositoryUiSource(
        store = RepositoryUiStore(data),
        hooks = hooks,
        deduplicator = DefaultUpiDeduplicator(),
        crossSenderDeduplicator = DefaultCrossSenderDeduplicator(),
        balanceTracker = DefaultBalanceTracker(),
        cycleEstimator = DefaultBillingCycleEstimator(),
        benefitsEngine = DefaultBenefitsEngine(),
        templateEngine = container.templateEngine,
        scrubber = container.scrubber,
        onDeviceLlm = onDeviceLlm ?: NoOnDeviceLlm,
        scope = container.appScope,
        merchantCategories = DeferredMerchantCategories {
            CatalogMerchantCategories(container.merchants, container.categoryOverrides, container::activeCatalog)
        },
    )
    return UiEnv(source, appScope = container.appScope)
}

/** [MerchantCategories] built on first use, on the IO dispatcher (the categoriser reads the encrypted database). */
private class DeferredMerchantCategories(create: () -> MerchantCategories) : MerchantCategories {
    private val delegate by lazy(create)
    override suspend fun setCategory(merchantKey: String, category: String?): Int =
        withContext(Dispatchers.IO) { delegate }.setCategory(merchantKey, category)
}

/** An [OnDeviceLlm] whose client (ML Kit) is created on first use, on the IO dispatcher, not at activity start. */
private class DeferredOnDeviceLlm(create: () -> OnDeviceLlm) : OnDeviceLlm {
    private val delegate by lazy(create)
    private suspend fun llm(): OnDeviceLlm = withContext(Dispatchers.IO) { delegate }
    override suspend fun availability(): LlmAvailability = llm().availability()
    override suspend fun extract(canonicalText: String, hint: EventType?): LlmExtraction? = llm().extract(canonicalText, hint)
}
