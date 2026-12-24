package dev.thecodepapaya.cardmaxxing.ui.source

import dev.thecodepapaya.cardmaxxing.core.model.BalanceEstimate
import dev.thecodepapaya.cardmaxxing.core.model.BenefitType
import dev.thecodepapaya.cardmaxxing.core.model.BenefitUsageLogged
import dev.thecodepapaya.cardmaxxing.core.model.BillingCycleEstimate
import dev.thecodepapaya.cardmaxxing.core.model.BillingCycleMethod
import dev.thecodepapaya.cardmaxxing.core.model.EntitlementState
import dev.thecodepapaya.cardmaxxing.core.model.Event
import dev.thecodepapaya.cardmaxxing.core.model.EventId
import dev.thecodepapaya.cardmaxxing.core.model.EventSource
import dev.thecodepapaya.cardmaxxing.core.model.Instrument
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentId
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentKind
import dev.thecodepapaya.cardmaxxing.core.model.ManualEntry
import dev.thecodepapaya.cardmaxxing.core.model.ParsedBy
import dev.thecodepapaya.cardmaxxing.core.model.RawSmsId
import dev.thecodepapaya.cardmaxxing.core.model.ReviewReason
import dev.thecodepapaya.cardmaxxing.core.model.catalog.CatalogSnapshot
import dev.thecodepapaya.cardmaxxing.core.model.catalog.ProductKind
import dev.thecodepapaya.cardmaxxing.core.model.catalog.SpendCategory
import dev.thecodepapaya.cardmaxxing.core.model.serialization.INDIA
import dev.thecodepapaya.cardmaxxing.core.ports.BalanceTracker
import dev.thecodepapaya.cardmaxxing.core.ports.BenefitsEngine
import dev.thecodepapaya.cardmaxxing.core.ports.BillingCycleEstimator
import dev.thecodepapaya.cardmaxxing.core.ports.IgnoreReason
import dev.thecodepapaya.cardmaxxing.core.ports.LlmAvailability
import dev.thecodepapaya.cardmaxxing.core.ports.OnDeviceLlm
import dev.thecodepapaya.cardmaxxing.core.ports.ParseOutcome
import dev.thecodepapaya.cardmaxxing.core.ports.ScrubResult
import dev.thecodepapaya.cardmaxxing.core.ports.Scrubber
import dev.thecodepapaya.cardmaxxing.core.ports.TemplateEngine
import dev.thecodepapaya.cardmaxxing.core.ports.UpiDeduplicator
import dev.thecodepapaya.cardmaxxing.sms.ConsentRetry
import dev.thecodepapaya.cardmaxxing.sms.StoreInstrumentResolver
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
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
    fun startBackfill(again: Boolean)
    fun syncNow()
    suspend fun completeOnboarding()

    /**
     * The user approved [previewedText], the scrubbed text of message [id] they were shown (D42): re-run the stored
     * message with consent for exactly that text, so it goes to the backend and the returned template is tested
     * locally (D43). Any other text is refused at the point of sending.
     */
    suspend fun retryWithConsent(id: RawSmsId, previewedText: String): ConsentRetry
}

/** Events after UPI deduplication, plus the balance readings the removed duplicates carried (phone-data-model 8.2). */
internal data class DedupedLedger(val counted: List<Event>, val forBalances: List<Event>)

/**
 * [UiSource] over the app's storage ([UiStore], normally [RepositoryUiStore]) and the pure core ports. Derived views
 * are recomputed from the event table whenever it changes: deduplicated events, balance estimates, billing-cycle
 * estimates (BillingCycleEstimator, the user's override included) and entitlements. Nothing derived is written back.
 *
 * The derived flows are shared in [scope] while anything collects them (5 s grace), so one database change runs
 * deduplication, cycle estimation and the benefits engine once however many screens listen. [today] re-emits at
 * India midnight, so the cycle estimates and entitlements move to the new date without a database change. A failure
 * reaches every collector and the next one to collect tries again ([shareWithFailures]).
 */
class RepositoryUiSource(
    private val store: UiStore,
    private val hooks: UiHooks,
    private val deduplicator: UpiDeduplicator,
    private val balanceTracker: BalanceTracker,
    private val cycleEstimator: BillingCycleEstimator,
    private val benefitsEngine: BenefitsEngine,
    private val templateEngine: TemplateEngine,
    private val scrubber: Scrubber,
    private val onDeviceLlm: OnDeviceLlm,
    scope: CoroutineScope,
    private val clock: Clock = Clock.system(INDIA),
    today: Flow<LocalDate> = indiaDates(clock),
    /** Merchant category corrections; null where they are not wired (setMerchantCategory then throws). */
    private val merchantCategories: MerchantCategories? = null,
) : UiSource {

    private val sharing = SharingStarted.WhileSubscribed(5_000)
    private fun <T> Flow<T>.shared(scope: CoroutineScope): Flow<T> = shareWithFailures(scope, sharing)

    private val today: Flow<LocalDate> = today.distinctUntilChanged().shared(scope)

    override val instruments: Flow<List<Instrument>> = store.observeInstruments().shared(scope)
    override val catalog: Flow<CatalogSnapshot?> = hooks.catalog.shared(scope)

    private val ledger: Flow<DedupedLedger> = combine(store.observeEvents(), instruments) { all, inst ->
        val r = deduplicator.dedupe(all, inst)
        DedupedLedger(r.kept, r.kept + r.readingsFromRemoved)
    }.shared(scope)

    override val events: Flow<List<Event>> = ledger.map { it.counted }

    override val balances: Flow<List<BalanceEstimate>> = combine(ledger, instruments) { l, inst ->
        balanceTracker.estimateAll(inst.filterNot { it.archived }, l.forBalances)
    }.shared(scope)

    override val billingCycles: Flow<List<BillingCycleEstimate>> = combine(instruments, events, catalog, this.today) { inst, ev, cat, day ->
        estimateCycles(cycleEstimator, inst, ev, cat, day)
    }.shared(scope)

    override val entitlements: Flow<EntitlementState?> =
        combine(catalog, instruments, events, billingCycles, this.today) { cat, inst, ev, cycles, day ->
            cat?.let { benefitsEngine.evaluate(it, inst, statementDays(inst, cycles), ev, day) }
        }.shared(scope)

    override val reviewQueue: Flow<List<ReviewEntry>> = store.observeOpenReview().map { items ->
        val sms = store.rawSms(items.map { it.rawSmsId }).associateBy { it.id }
        items.mapNotNull { item -> sms[item.rawSmsId]?.let { ReviewEntry(item, it) } }
    }

    /**
     * Bumped after anything here that can store a template (an approved upload). Templates otherwise change only
     * through the daily sync, which updates the last-sync time; the data package has no template-count flow.
     */
    private val templatesTouched = MutableStateFlow(0)

    override val syncStatus: Flow<SyncStatus> = combine(
        store.observeLastDailySyncAt(), hooks.syncRunning, hooks.lastSyncError, catalog, templatesTouched,
    ) { last, running, error, _, _ ->
        SyncStatus(
            templateSetVersion = store.templateSetVersion(),
            templateCount = store.templateCount(),
            catalogVersion = store.catalogVersion(),
            lastSyncAt = last,
            lastError = error,
            running = running,
        )
    }

    override val spendCategories: Flow<List<SpendCategory>> =
        catalog.map { it?.spendCategories.orEmpty() }.distinctUntilChanged()

    override suspend fun setMerchantCategory(eventId: EventId, categoryId: String?): Boolean {
        val corrections = merchantCategories
            ?: throw UnsupportedOperationException("merchant category corrections are not wired")
        val event = store.observeEvents().first().firstOrNull { it.id == eventId } ?: return false
        val merchantKey = event.merchantKeyOrNull() ?: return false
        corrections.setCategory(merchantKey, categoryId)
        return true
    }

    override val setupProgress: Flow<SetupProgress> = hooks.setupProgress
    override val onboardingDone: Flow<Boolean> = hooks.onboardingDone

    override suspend fun llmAvailability(): LlmAvailability = onDeviceLlm.availability()

    override suspend fun addCard(productId: String, last4: String): AddCardResult {
        requireLast4(last4)
        val product = requireNotNull(hooks.catalog.first()?.products?.firstOrNull { it.id == productId }) { "unknown product" }
        val kind = if (product.kind == ProductKind.CREDIT) InstrumentKind.CREDIT_CARD else InstrumentKind.DEBIT_CARD
        val existing = store.observeInstruments().first()
            .firstOrNull { it.issuerId == product.issuerId && it.kind == kind && it.last4 == last4 }
        if (existing != null) {
            if (existing.productId != null && !existing.archived) return AddCardResult.AlreadyAdded(existing)
            store.saveInstrument(existing.copy(productId = productId, archived = false))
            return AddCardResult.Added(existing.id)
        }
        // The id an SMS about this card would get, so both ways of adding it lead to one card.
        val id = StoreInstrumentResolver.idFor(product.issuerId, kind, last4)
        store.saveInstrument(
            Instrument(
                id = id,
                kind = kind,
                issuerId = product.issuerId,
                last4 = last4,
                productId = productId,
                nickname = null,
                discoveredAt = clock.instant(),
                discoveredFrom = null,
                cardSince = null,
                statementDayOverride = null,
                archived = false,
            ),
        )
        return AddCardResult.Added(id)
    }

    override suspend fun mapInstrument(id: InstrumentId, productId: String?) = store.setProduct(id, productId)

    override suspend fun renameInstrument(id: InstrumentId, nickname: String?) {
        store.instrument(id)?.let { store.saveInstrument(it.copy(nickname = nickname)) }
    }

    override suspend fun setStatementDayOverride(id: InstrumentId, day: Int?) {
        store.instrument(id)?.let { store.saveInstrument(it.copy(statementDayOverride = day)) }
    }

    override suspend fun archiveInstrument(id: InstrumentId, archived: Boolean) = store.setArchived(id, archived)

    override suspend fun logBenefitUse(id: InstrumentId, type: BenefitType, at: Instant) {
        store.saveManual(manualUse(id, type, at, UUID.randomUUID().toString()))
    }

    override suspend fun scrubPreview(id: RawSmsId): ScrubResult? {
        val sms = store.rawSms(id) ?: return null
        return scrubber.scrub(templateEngine.canonicalText(sms.body))
    }

    override suspend fun approveUpload(id: RawSmsId, previewedText: String): UploadResult {
        val current = scrubPreview(id) ?: return UploadResult.NOT_PROCESSED
        if (current.scrubbedText != previewedText) return UploadResult.CHANGED
        val retry = hooks.retryWithConsent(id, previewedText)
        templatesTouched.value++
        return when (retry) {
            is ConsentRetry.Ran -> uploadResult(retry.outcome)
            ConsentRetry.Changed -> UploadResult.CHANGED
            ConsentRetry.Busy -> UploadResult.BUSY
        }
    }

    /** The message stays in review as declined; declining is the user's choice, not a failed parse attempt. */
    override suspend fun declineUpload(id: RawSmsId) = store.setReviewReason(id, ReviewReason.UPLOAD_DECLINED)

    override suspend fun dismissReview(id: RawSmsId) = store.dismiss(id, clock.instant())

    override fun startFirstLaunchSync() = hooks.startFirstLaunchSync()
    override fun startBackfill(again: Boolean) = hooks.startBackfill(again)
    override fun syncNow() = hooks.syncNow()
    override suspend fun completeOnboarding() = hooks.completeOnboarding()

    companion object {
        /** Today's India date now, then again just after each India midnight. */
        fun indiaDates(clock: Clock): Flow<LocalDate> = flow {
            while (true) {
                val now = clock.instant()
                val today = now.atZone(INDIA).toLocalDate()
                emit(today)
                val nextMidnight = today.plusDays(1).atStartOfDay(INDIA).toInstant()
                delay(Duration.between(now, nextMidnight).toMillis().coerceAtLeast(0) + 1_000)
            }
        }

        /** One estimate per instrument (phone-data-model 8.3), with the issuer's typical grace days from the catalog. */
        fun estimateCycles(
            estimator: BillingCycleEstimator,
            instruments: List<Instrument>,
            events: List<Event>,
            catalog: CatalogSnapshot?,
            today: LocalDate,
        ): List<BillingCycleEstimate> {
            val issuers = catalog?.issuers?.associateBy { it.id }.orEmpty()
            return instruments.filterNot { it.archived }.map { i -> estimator.estimate(i, events, i.issuerId?.let(issuers::get), today) }
        }

        fun uploadResult(outcome: ParseOutcome?): UploadResult = when (outcome) {
            is ParseOutcome.Parsed -> if (outcome.by == ParsedBy.BACKEND_TEMPLATE) UploadResult.PARSED else UploadResult.PARSED_ON_PHONE
            is ParseOutcome.Queued ->
                if (outcome.item.reason == ReviewReason.BACKEND_UNAVAILABLE) UploadResult.BACKEND_UNAVAILABLE else UploadResult.STILL_QUEUED
            is ParseOutcome.Ignored ->
                // A retry of a stored message only ends this way when its result was refused at the final save.
                if (outcome.reason == IgnoreReason.ALREADY_STORED) UploadResult.SETTLED_MEANWHILE else UploadResult.NOT_PROCESSED
            null -> UploadResult.NOT_PROCESSED
        }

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
