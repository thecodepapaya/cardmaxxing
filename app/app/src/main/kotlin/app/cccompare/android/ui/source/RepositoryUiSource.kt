package app.cccompare.android.ui.source

import app.cccompare.android.data.repository.DerivedCacheRepository
import app.cccompare.android.data.repository.EventRepository
import app.cccompare.android.data.repository.InstrumentRepository
import app.cccompare.android.data.repository.RawSmsRepository
import app.cccompare.android.data.repository.ReviewQueueRepository
import app.cccompare.android.data.repository.SyncStateRepository
import app.cccompare.android.data.repository.TemplateRepository
import app.cccompare.core.model.BalanceEstimate
import app.cccompare.core.model.BenefitType
import app.cccompare.core.model.BenefitUsageLogged
import app.cccompare.core.model.BillingCycleEstimate
import app.cccompare.core.model.BillingCycleMethod
import app.cccompare.core.model.EntitlementState
import app.cccompare.core.model.Event
import app.cccompare.core.model.EventId
import app.cccompare.core.model.EventSource
import app.cccompare.core.model.Instrument
import app.cccompare.core.model.InstrumentId
import app.cccompare.core.model.ManualEntry
import app.cccompare.core.model.ParseStatus
import app.cccompare.core.model.RawSmsId
import app.cccompare.core.model.ReviewReason
import app.cccompare.core.model.ReviewResolution
import app.cccompare.core.model.catalog.CatalogSnapshot
import app.cccompare.core.model.serialization.INDIA
import app.cccompare.core.ports.BalanceTracker
import app.cccompare.core.ports.BenefitsEngine
import app.cccompare.core.ports.LlmAvailability
import app.cccompare.core.ports.OnDeviceLlm
import app.cccompare.core.ports.ScrubResult
import app.cccompare.core.ports.Scrubber
import app.cccompare.core.ports.TemplateEngine
import app.cccompare.core.ports.UpiDeduplicator
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.util.UUID
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map

/**
 * The parts of the app the screens need that live outside the data package: the verified catalog, WorkManager
 * triggers, onboarding flags and the parse pipeline's retry. The app graph implements this and passes it to
 * [RepositoryUiSource].
 */
interface UiHooks {
    /** The active catalog snapshot, verified and decoded (catalog-schema.md 6); null before the first install. */
    val catalog: Flow<CatalogSnapshot?>
    val setupProgress: Flow<SetupProgress>
    val onboardingDone: Flow<Boolean>
    val syncRunning: Flow<Boolean> get() = flowOf(false)
    val lastSyncError: Flow<String?> get() = flowOf(null)

    fun startFirstLaunchSync()
    fun startBackfill()
    fun syncNow()
    suspend fun completeOnboarding()

    /**
     * The user approved the previewed scrubbed text (D42): re-run this stored message through the pipeline with
     * consent ALLOW, so its scrubbed text goes to the backend and the returned template is tested locally (D43).
     */
    suspend fun retryWithConsent(id: RawSmsId)
}

/** Events after UPI deduplication, plus the balance readings the removed duplicates carried (phone-data-model 8.2). */
internal data class DedupedLedger(val counted: List<Event>, val forBalances: List<Event>)

/**
 * [UiSource] over the data package's repositories and the pure core ports. Derived views (deduplicated events,
 * balance estimates, entitlements) are recomputed from the event table whenever it changes; nothing derived is
 * written back except through the repositories' own write paths.
 */
class RepositoryUiSource(
    private val instrumentRepo: InstrumentRepository,
    private val eventRepo: EventRepository,
    private val rawSmsRepo: RawSmsRepository,
    private val reviewRepo: ReviewQueueRepository,
    private val derivedRepo: DerivedCacheRepository,
    private val syncStateRepo: SyncStateRepository,
    private val templateRepo: TemplateRepository,
    private val hooks: UiHooks,
    private val deduplicator: UpiDeduplicator,
    private val balanceTracker: BalanceTracker,
    private val benefitsEngine: BenefitsEngine,
    private val templateEngine: TemplateEngine,
    private val scrubber: Scrubber,
    private val onDeviceLlm: OnDeviceLlm,
    private val clock: Clock = Clock.system(INDIA),
) : UiSource {

    override val instruments: Flow<List<Instrument>> = instrumentRepo.observeAll()
    override val catalog: Flow<CatalogSnapshot?> = hooks.catalog

    private val ledger: Flow<DedupedLedger> = combine(eventRepo.observeAll(), instruments) { all, inst ->
        val r = deduplicator.dedupe(all, inst)
        DedupedLedger(r.kept, r.kept + r.readingsFromRemoved)
    }

    override val events: Flow<List<Event>> = ledger.map { it.counted }

    override val balances: Flow<List<BalanceEstimate>> = combine(ledger, instruments) { l, inst ->
        balanceTracker.estimateAll(inst.filterNot { it.archived }, l.forBalances)
    }

    override val billingCycles: Flow<List<BillingCycleEstimate>> = derivedRepo.observeBillingCycles()

    override val entitlements: Flow<EntitlementState?> =
        combine(hooks.catalog, instruments, events, billingCycles) { cat, inst, ev, cycles ->
            cat?.let { benefitsEngine.evaluate(it, inst, statementDays(inst, cycles), ev, LocalDate.ofInstant(clock.instant(), INDIA)) }
        }

    override val reviewQueue: Flow<List<ReviewEntry>> = reviewRepo.observeOpen().map { items ->
        val sms = rawSmsRepo.getMany(items.map { it.rawSmsId }).associateBy { it.id }
        items.mapNotNull { item -> sms[item.rawSmsId]?.let { ReviewEntry(item, it) } }
    }

    override val syncStatus: Flow<SyncStatus> = combine(
        syncStateRepo.observeLastDailySyncAt(), hooks.syncRunning, hooks.lastSyncError, hooks.catalog,
    ) { last, running, error, _ ->
        SyncStatus(
            templateSetVersion = syncStateRepo.templateSetVersion(),
            templateCount = templateRepo.all().size,
            catalogVersion = syncStateRepo.catalogVersion(),
            lastSyncAt = last,
            lastError = error,
            running = running,
        )
    }

    override val setupProgress: Flow<SetupProgress> = hooks.setupProgress
    override val onboardingDone: Flow<Boolean> = hooks.onboardingDone

    override suspend fun llmAvailability(): LlmAvailability = onDeviceLlm.availability()

    override suspend fun mapInstrument(id: InstrumentId, productId: String?) {
        instrumentRepo.setProduct(id, productId)
    }

    override suspend fun renameInstrument(id: InstrumentId, nickname: String?) {
        instrumentRepo.get(id)?.let { instrumentRepo.save(it.copy(nickname = nickname)) }
    }

    override suspend fun setStatementDayOverride(id: InstrumentId, day: Int?) {
        instrumentRepo.get(id)?.let { instrumentRepo.save(it.copy(statementDayOverride = day)) }
    }

    override suspend fun archiveInstrument(id: InstrumentId, archived: Boolean) {
        instrumentRepo.setArchived(id, archived)
    }

    override suspend fun logBenefitUse(id: InstrumentId, type: BenefitType, at: Instant) {
        eventRepo.saveManual(manualUse(id, type, at, UUID.randomUUID().toString()))
    }

    override suspend fun scrubPreview(id: RawSmsId): ScrubResult? {
        val sms = rawSmsRepo.get(id) ?: return null
        return scrubber.scrub(templateEngine.canonicalText(sms.body))
    }

    override suspend fun approveUpload(id: RawSmsId) = hooks.retryWithConsent(id)

    override suspend fun declineUpload(id: RawSmsId) {
        val item = reviewRepo.get(id) ?: return
        reviewRepo.enqueue(item.copy(reason = ReviewReason.UPLOAD_DECLINED))
    }

    override suspend fun dismissReview(id: RawSmsId) {
        reviewRepo.resolve(id, ReviewResolution.DISMISSED, clock.instant())
        rawSmsRepo.get(id)?.let { rawSmsRepo.update(it.copy(status = ParseStatus.DISMISSED)) }
    }

    override fun startFirstLaunchSync() = hooks.startFirstLaunchSync()
    override fun startBackfill() = hooks.startBackfill()
    override fun syncNow() = hooks.syncNow()
    override suspend fun completeOnboarding() = hooks.completeOnboarding()

    companion object {
        /** The benefits engine's statement days: the user's override wins, else any estimate with a method (8.3). */
        fun statementDays(instruments: List<Instrument>, cycles: List<BillingCycleEstimate>): Map<InstrumentId, Int> {
            val byId = cycles.associateBy { it.instrumentId }
            return instruments.mapNotNull { i ->
                val day = i.statementDayOverride
                    ?: byId[i.id]?.takeIf { it.method != BillingCycleMethod.NONE }?.statementDay
                day?.let { i.id to it }
            }.toMap()
        }

        /** The D24 one-tap log as a manual entry: id "manual:<uuid>", source Manual, count 1. */
        fun manualUse(id: InstrumentId, type: BenefitType, at: Instant, uuid: String): ManualEntry {
            val eventId = EventId("manual:$uuid")
            return ManualEntry(eventId, at, BenefitUsageLogged(eventId, id, at, EventSource.Manual, type, 1))
        }
    }
}
