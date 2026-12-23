package app.cccompare.android.ui.source

import android.content.Context
import android.content.SharedPreferences
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import app.cccompare.android.AppContainer
import app.cccompare.android.data.DataModule
import app.cccompare.android.net.DailySyncWorker
import app.cccompare.android.net.SyncStateStore
import app.cccompare.android.sms.BackfillStatus
import app.cccompare.android.sms.SmsModule
import app.cccompare.android.sms.SmsWork
import app.cccompare.core.domain.DefaultBalanceTracker
import app.cccompare.core.domain.DefaultBillingCycleEstimator
import app.cccompare.core.domain.DefaultUpiDeduplicator
import app.cccompare.core.benefits.DefaultBenefitsEngine
import app.cccompare.core.model.EventType
import app.cccompare.core.model.RawSmsId
import app.cccompare.core.model.catalog.CatalogSnapshot
import app.cccompare.core.model.serialization.CoreJson
import app.cccompare.core.ports.LlmAvailability
import app.cccompare.core.ports.LlmExtraction
import app.cccompare.core.ports.OnDeviceLlm
import app.cccompare.core.ports.ParseOutcome
import java.time.Instant
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * [UiHooks] over the Android side of the app: the installed catalog from the data package, WorkManager for the
 * first-launch and manual syncs and the inbox backfill (net and sms packages), a preference for onboarding, and the
 * sms package's consent retry. Nothing here calls the network directly; the workers do.
 */
class AndroidUiHooks(
    context: Context,
    private val data: DataModule,
    /** The sms graph; null until the app wiring has built it. */
    private val sms: () -> SmsModule?,
    private val scope: CoroutineScope,
) : UiHooks {
    private val appContext = context.applicationContext
    private val work: WorkManager get() = WorkManager.getInstance(appContext)
    private val prefs: SharedPreferences = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** Bumped when something here may have changed the installed catalog or templates. */
    private val storeTouched = MutableStateFlow(0)

    private val syncStore = object : SyncStateStore {
        override suspend fun lastDailySyncAt(): Instant? = data.syncState.lastDailySyncAt()
        override suspend fun setLastDailySyncAt(at: Instant) = data.syncState.setLastDailySyncAt(at)
    }

    /**
     * The active snapshot, re-read after every completed sync. Snapshots are verified (signature, schema, cross
     * references) by the net package before they are installed, so the stored bytes are decoded as they are.
     */
    override val catalog: Flow<CatalogSnapshot?> =
        combine(data.syncState.observeLastDailySyncAt(), storeTouched) { _, _ -> loadCatalog() }
            .stateIn(scope, SharingStarted.WhileSubscribed(5_000), null)

    private suspend fun loadCatalog(): CatalogSnapshot? {
        val stored = data.catalog.active() ?: return null
        return runCatching { CoreJson.decodeFromString(CatalogSnapshot.serializer(), stored.bytes.toString(Charsets.UTF_8)) }.getOrNull()
    }

    override val setupProgress: Flow<SetupProgress> = combine(
        data.syncState.observeLastDailySyncAt(), storeTouched, SmsWork.observeBackfill(appContext),
    ) { _, _, backfill ->
        SetupProgress(
            catalogInstalled = data.syncState.catalogVersion() != null,
            templatesInstalled = data.syncState.templateSetVersion() > 0,
            backfill = backfill.toProgress(),
        )
    }

    override val onboardingDone: Flow<Boolean> = callbackFlow {
        trySend(prefs.getBoolean(KEY_ONBOARDED, false))
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { p, key ->
            if (key == KEY_ONBOARDED) trySend(p.getBoolean(KEY_ONBOARDED, false))
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        awaitClose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }

    private val syncWork: Flow<List<WorkInfo>> = combine(
        work.getWorkInfosForUniqueWorkFlow(DailySyncWorker.FIRST_LAUNCH_WORK),
        work.getWorkInfosForUniqueWorkFlow(SYNC_NOW_WORK),
    ) { a, b -> a + b }

    override val syncRunning: Flow<Boolean> = syncWork.map { infos -> infos.any { it.state == WorkInfo.State.RUNNING } }

    /** A sync that failed and is waiting to retry, or gave up. Never contains message content. */
    override val lastSyncError: Flow<String?> = syncWork.map { infos ->
        when {
            infos.any { it.state == WorkInfo.State.FAILED } -> "The last sync failed"
            infos.any { it.state == WorkInfo.State.ENQUEUED && it.runAttemptCount > 0 } -> "The last sync failed; it will retry"
            else -> null
        }
    }

    override fun startFirstLaunchSync() {
        scope.launch {
            DailySyncWorker.onAppStart(appContext, syncStore)
            SmsWork.onAppStart(appContext)
        }
    }

    override fun startBackfill() = SmsWork.enqueueBackfill(appContext)

    override fun syncNow() {
        val request = OneTimeWorkRequestBuilder<DailySyncWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 1, TimeUnit.MINUTES)
            .build()
        work.enqueueUniqueWork(SYNC_NOW_WORK, ExistingWorkPolicy.KEEP, request)
    }

    override suspend fun completeOnboarding() {
        prefs.edit().putBoolean(KEY_ONBOARDED, true).apply()
    }

    override suspend fun retryWithConsent(id: RawSmsId): ParseOutcome? {
        val module = sms() ?: throw IllegalStateException("SMS processing is not set up yet")
        return module.retryWithConsent(id).also { storeTouched.value++ }
    }

    companion object {
        private const val PREFS = "ui"
        private const val KEY_ONBOARDED = "onboarding_done"
        const val SYNC_NOW_WORK = "ui.sync-now"

        internal fun BackfillStatus.toProgress(): BackfillProgress = when (state) {
            BackfillStatus.State.NOT_STARTED -> BackfillProgress.NotStarted
            BackfillStatus.State.RUNNING -> BackfillProgress.Running(stats.read, null)
            BackfillStatus.State.DONE -> BackfillProgress.Done(stats.read, stats.parsed, stats.queued)
            BackfillStatus.State.FAILED -> BackfillProgress.Failed("Reading the inbox stopped; it resumes on the next start")
        }
    }
}

/** Used when no on-device model is wired: the pipeline and settings then report the LLM as unavailable. */
private object NoOnDeviceLlm : OnDeviceLlm {
    override suspend fun availability(): LlmAvailability = LlmAvailability.UNAVAILABLE
    override suspend fun extract(canonicalText: String, hint: EventType?): LlmExtraction? = null
}

private val uiEnvs = java.util.WeakHashMap<AppContainer, UiEnv>()

/** The process's [UiEnv], built on first use, so an activity re-created on rotation reuses the same source. */
fun AppContainer.uiEnv(): UiEnv = synchronized(uiEnvs) { uiEnvs.getOrPut(this) { buildUiEnv(this, geminiNano) } }

/**
 * Builds the screens' [UiEnv] from the app container. MainActivity uses [uiEnv]; call this directly only to pass the
 * same [OnDeviceLlm] the sms package was given (otherwise settings report the on-device model as unavailable).
 */
fun buildUiEnv(container: AppContainer, onDeviceLlm: OnDeviceLlm? = null): UiEnv {
    val hooks = AndroidUiHooks(container.appContext, container.data, { container.sms }, container.appScope)
    val source = RepositoryUiSource(
        store = RepositoryUiStore(container.data),
        hooks = hooks,
        deduplicator = DefaultUpiDeduplicator(),
        balanceTracker = DefaultBalanceTracker(),
        cycleEstimator = DefaultBillingCycleEstimator(),
        benefitsEngine = DefaultBenefitsEngine(),
        templateEngine = container.templateEngine,
        scrubber = container.scrubber,
        onDeviceLlm = onDeviceLlm ?: NoOnDeviceLlm,
        scope = container.appScope,
        merchantCategories = CatalogMerchantCategories(container.merchants, container.categoryOverrides, container::activeCatalog),
    )
    return UiEnv(source)
}
