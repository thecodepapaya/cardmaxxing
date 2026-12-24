package dev.thecodepapaya.cardmaxxing.ui.source

import dev.thecodepapaya.cardmaxxing.core.model.BalanceEstimate
import dev.thecodepapaya.cardmaxxing.core.model.BenefitType
import dev.thecodepapaya.cardmaxxing.core.model.BillingCycleEstimate
import dev.thecodepapaya.cardmaxxing.core.model.EntitlementState
import dev.thecodepapaya.cardmaxxing.core.model.Event
import dev.thecodepapaya.cardmaxxing.core.model.EventId
import dev.thecodepapaya.cardmaxxing.core.model.Instrument
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentId
import dev.thecodepapaya.cardmaxxing.core.model.RawSms
import dev.thecodepapaya.cardmaxxing.core.model.RawSmsId
import dev.thecodepapaya.cardmaxxing.core.model.ReviewItem
import dev.thecodepapaya.cardmaxxing.core.model.catalog.CatalogSnapshot
import dev.thecodepapaya.cardmaxxing.core.model.catalog.SpendCategory
import dev.thecodepapaya.cardmaxxing.core.ports.LlmAvailability
import dev.thecodepapaya.cardmaxxing.core.ports.ScrubResult
import java.time.Instant
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/** An open review queue item with its message. The body never leaves the phone; only a scrub preview is shown for upload. */
data class ReviewEntry(val item: ReviewItem, val sms: RawSms)

/** First-launch progress: catalog and template download, then inbox backfill. */
data class SetupProgress(
    val catalogInstalled: Boolean,
    val templatesInstalled: Boolean,
    val backfill: BackfillProgress,
    /** Past messages given up so far, whatever [backfill] is doing now; Settings names them. */
    val missedMessages: Int = 0,
)

sealed interface BackfillProgress {
    data object NotStarted : BackfillProgress
    /** [processed] of [total] messages in the inbox; [total] is null until they are counted. */
    data class Running(val processed: Int, val total: Int?) : BackfillProgress
    /** [missed]: messages given up after repeated errors, so whatever they were about is not counted. */
    data class Done(val processed: Int, val parsed: Int, val queued: Int, val missed: Int = 0) : BackfillProgress
    data class Failed(val message: String) : BackfillProgress
}

/** What happened when the user approved sending a previewed scrubbed text. */
enum class UploadResult {
    /** Sent; the returned template passed the local test and the message is now parsed. */
    PARSED,

    /** Not sent: the phone could read the message by itself now (a template it already had, or the on-device model). */
    PARSED_ON_PHONE,

    /** Not sent: the text is no longer the one the user approved, so they have to look again. */
    CHANGED,

    /** Not sent: the app is reading this message right now (a new SMS or a background run); trying again soon works. */
    BUSY,

    /** Sent, but the message is still in review (for example the returned template failed the local test). */
    STILL_QUEUED,

    /** Nothing reached the backend (network error, rate limit or refusal); the daily job retries it. */
    BACKEND_UNAVAILABLE,

    /** The pipeline did not process the message (it is gone, or no longer from a registered sender). */
    NOT_PROCESSED,

    /** The message was read or skipped elsewhere while this ran, and that stands. The copy may or may not have gone. */
    SETTLED_MEANWHILE,
}

/** What happened when the user added a card by hand. */
sealed interface AddCardResult {
    /** The card is in the list now (new, or one found in an SMS that had no product chosen or was hidden). */
    data class Added(val id: InstrumentId) : AddCardResult

    /**
     * A card of that bank and kind with those digits is already in the list; nothing changed. [card] is the one in the
     * list, whose product may differ from the one just picked, so messages name this one.
     */
    data class AlreadyAdded(val card: Instrument) : AddCardResult
}

/** Throws [IllegalArgumentException] unless [last4] is exactly four digits 0 to 9: they identify the card. */
internal fun requireLast4(last4: String) =
    require(last4.length == 4 && last4.all { it in '0'..'9' }) { "last4 must be exactly four digits" }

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
    /**
     * Adds a card the user holds, picked from the catalog. [last4] are its last four digits: with the bank and kind
     * they are the card's identity, so a bank SMS about the same card later joins this one. Throws
     * [IllegalArgumentException] for an unknown product or anything but four digits.
     */
    suspend fun addCard(productId: String, last4: String): AddCardResult =
        throw UnsupportedOperationException("adding a card is not available from this source")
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

    /**
     * The user approved sending [previewedText], the scrubbed text they were shown; the pipeline retries this message
     * now. Only exactly that text can be sent: when the message would now give a different one, nothing is sent and the
     * result is [UploadResult.CHANGED].
     */
    suspend fun approveUpload(id: RawSmsId, previewedText: String): UploadResult
    suspend fun declineUpload(id: RawSmsId)
    suspend fun dismissReview(id: RawSmsId)

    // ---------------------------------------------------------------- sync and onboarding
    fun startFirstLaunchSync()
    /** Reads past messages; [again] when the user asks for it after it failed. */
    fun startBackfill(again: Boolean = false)
    fun syncNow()
    suspend fun completeOnboarding()

    // ---------------------------------------------------------------- merchant categories (P1)
    /**
     * The installed catalog's spend categories, in catalog order: what a transaction's category can be corrected to.
     * Empty before a catalog is installed.
     */
    val spendCategories: Flow<List<SpendCategory>>
        get() = catalog.map { it?.spendCategories.orEmpty() }

    /**
     * Corrects the spend category of the merchant of transaction [eventId] (a spend or refund) to [categoryId], one
     * of [spendCategories]' ids, or null for "no category". The correction is stored on the phone and applies to
     * that merchant from then on: every stored transaction of the merchant is re-categorised now (so [events] and
     * the derived views update), and every later one gets it too, across restarts and catalog updates.
     *
     * Returns false, changing nothing, when the event is not found or has no merchant. Throws
     * [IllegalArgumentException] when [categoryId] is not a spend category of the installed catalog.
     */
    suspend fun setMerchantCategory(eventId: EventId, categoryId: String?): Boolean =
        throw UnsupportedOperationException("merchant category corrections are not available from this source")
}
