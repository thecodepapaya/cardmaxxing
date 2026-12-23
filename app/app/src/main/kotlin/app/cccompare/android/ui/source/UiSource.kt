package app.cccompare.android.ui.source

import app.cccompare.core.model.BalanceEstimate
import app.cccompare.core.model.BenefitType
import app.cccompare.core.model.BillingCycleEstimate
import app.cccompare.core.model.EntitlementState
import app.cccompare.core.model.Event
import app.cccompare.core.model.Instrument
import app.cccompare.core.model.InstrumentId
import app.cccompare.core.model.RawSms
import app.cccompare.core.model.RawSmsId
import app.cccompare.core.model.ReviewItem
import app.cccompare.core.model.catalog.CatalogSnapshot
import app.cccompare.core.ports.LlmAvailability
import app.cccompare.core.ports.ScrubResult
import java.time.Instant
import kotlinx.coroutines.flow.Flow

/** An open review queue item with its message. The body never leaves the phone; only a scrub preview is shown for upload. */
data class ReviewEntry(val item: ReviewItem, val sms: RawSms)

/** First-launch progress: catalog and template download, then inbox backfill. */
data class SetupProgress(
    val catalogInstalled: Boolean,
    val templatesInstalled: Boolean,
    val backfill: BackfillProgress,
)

sealed interface BackfillProgress {
    data object NotStarted : BackfillProgress
    data class Running(val processed: Int, val total: Int?) : BackfillProgress
    data class Done(val processed: Int, val parsed: Int, val queued: Int) : BackfillProgress
    data class Failed(val message: String) : BackfillProgress
}

/** What happened when the user approved sending a previewed scrubbed text. */
enum class UploadResult {
    /** Sent; the returned template passed the local test and the message is now parsed. */
    PARSED,

    /** Sent, but the message is still in review (for example the returned template failed the local test). */
    STILL_QUEUED,

    /** Nothing reached the backend (network error, rate limit or refusal); the daily job retries it. */
    BACKEND_UNAVAILABLE,

    /** The pipeline did not process the message (it is gone, or no longer from a registered sender). */
    NOT_PROCESSED,
}

/** What the settings screen shows about the daily sync (D49, D52, D53). */
data class SyncStatus(
    val templateSetVersion: Long,
    val templateCount: Int,
    val catalogVersion: Long?,
    val lastSyncAt: Instant?,
    val lastError: String?,
    val running: Boolean,
)

/**
 * Everything the screens read and the few things they write. The ViewModels depend on this interface only, so they
 * run against fakes in unit tests; [RepositoryUiSource] implements it over the data package.
 *
 * Every flow emits the current value first. [events] are already deduplicated (UpiDeduplicator), manual entries
 * included. [entitlements] is the benefits engine's output for today's India date.
 */
interface UiSource {
    val instruments: Flow<List<Instrument>>
    val catalog: Flow<CatalogSnapshot?>
    val events: Flow<List<Event>>
    val balances: Flow<List<BalanceEstimate>>
    val billingCycles: Flow<List<BillingCycleEstimate>>
    val entitlements: Flow<EntitlementState?>
    val reviewQueue: Flow<List<ReviewEntry>>
    val syncStatus: Flow<SyncStatus>
    val setupProgress: Flow<SetupProgress>
    val onboardingDone: Flow<Boolean>

    suspend fun llmAvailability(): LlmAvailability

    // ---------------------------------------------------------------- instruments
    suspend fun mapInstrument(id: InstrumentId, productId: String?)
    suspend fun renameInstrument(id: InstrumentId, nickname: String?)
    suspend fun setStatementDayOverride(id: InstrumentId, day: Int?)
    suspend fun archiveInstrument(id: InstrumentId, archived: Boolean)

    // ---------------------------------------------------------------- benefits
    /** The one-tap manual log (D24): stores a BenefitUsageLogged manual entry dated [at]. */
    suspend fun logBenefitUse(id: InstrumentId, type: BenefitType, at: Instant)

    // ---------------------------------------------------------------- review queue
    /** The scrubbed text exactly as it would be sent (D42). Computed on the phone; nothing is sent. */
    suspend fun scrubPreview(id: RawSmsId): ScrubResult?

    /** The user approved sending the previewed scrubbed text; the pipeline retries this message now. */
    suspend fun approveUpload(id: RawSmsId): UploadResult
    suspend fun declineUpload(id: RawSmsId)
    suspend fun dismissReview(id: RawSmsId)

    // ---------------------------------------------------------------- sync and onboarding
    fun startFirstLaunchSync()
    fun startBackfill()
    fun syncNow()
    suspend fun completeOnboarding()
}
