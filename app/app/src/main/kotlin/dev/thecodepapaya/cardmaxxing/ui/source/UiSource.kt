package dev.thecodepapaya.cardmaxxing.ui.source

import dev.thecodepapaya.cardmaxxing.core.model.BalanceEstimate
import dev.thecodepapaya.cardmaxxing.core.model.BenefitType
import dev.thecodepapaya.cardmaxxing.core.model.BillingCycleEstimate
import dev.thecodepapaya.cardmaxxing.core.model.EntitlementState
import dev.thecodepapaya.cardmaxxing.core.model.Event
import dev.thecodepapaya.cardmaxxing.core.model.EventId
import dev.thecodepapaya.cardmaxxing.core.model.Instrument
import dev.thecodepapaya.cardmaxxing.core.domain.CardReporter
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentId
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentKind
import dev.thecodepapaya.cardmaxxing.core.model.Paise
import dev.thecodepapaya.cardmaxxing.core.model.RawSms
import dev.thecodepapaya.cardmaxxing.core.model.RawSmsId
import dev.thecodepapaya.cardmaxxing.core.model.ReviewItem
import dev.thecodepapaya.cardmaxxing.core.model.catalog.CatalogSnapshot
import dev.thecodepapaya.cardmaxxing.core.model.catalog.Issuer
import dev.thecodepapaya.cardmaxxing.core.model.catalog.Network
import dev.thecodepapaya.cardmaxxing.core.model.catalog.Product
import dev.thecodepapaya.cardmaxxing.core.model.catalog.SpendCategory
import dev.thecodepapaya.cardmaxxing.core.ports.LlmAvailability
import dev.thecodepapaya.cardmaxxing.core.ports.ScrubResult
import java.time.Instant
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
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

/** The bank of a card the user adds or describes (P36). */
sealed interface BankRef {
    /** A bank on the list: [issuerId] is a catalog issuer id, one of [UiSource.banks]. */
    data class Listed(val issuerId: String) : BankRef

    /** "My bank isn't here": the name the user typed, 1 to 60 characters once trimmed. */
    data class Typed(val name: String) : BankRef
}

/** What the user said about a card they add by hand ("Add a card", ui-design.md). */
sealed interface AddCardSpec {
    /** The card's last four digits: with the bank and kind they are its identity. */
    val last4: String

    /** A card picked from the list. Its bank and kind are the product's. */
    data class Listed(val productId: String, override val last4: String) : AddCardSpec

    /**
     * "My card isn't listed": any card of any bank, with or without a list of cards on the phone. [kind] is
     * CREDIT_CARD or DEBIT_CARD (bank accounts are never added by hand). [cardName] is the name printed on the card,
     * at most 60 characters; blank counts as not given. [statementDay] (the bill date, 1 to 31) and [creditLimit]
     * (more than zero, credit cards only) are the optional last step; they can also be set afterwards.
     */
    data class Unlisted(
        val bank: BankRef,
        val kind: InstrumentKind,
        override val last4: String,
        val cardName: String? = null,
        val network: Network? = null,
        val statementDay: Int? = null,
        val creditLimit: Paise? = null,
    ) : AddCardSpec
}

/**
 * What the user typed about a card, as "Card details" saves it: [cardName], [network] and [creditLimit] replace the
 * stored values (null clears one). [bank]: null leaves the bank as it is; [BankRef.Typed] stores the name;
 * [BankRef.Listed] says which listed bank the card is from, see [UiSource.setCardDetails]. [clearBank], with no
 * [bank], takes away a bank name typed before: the card keeps its place and everything else, and is named without a
 * bank again.
 */
data class CardDetails(
    val bank: BankRef? = null,
    val cardName: String?,
    val network: Network?,
    val creditLimit: Paise?,
    val clearBank: Boolean = false,
)

/** One row of "Which bank is it from?": a bank on the list. [cardCount] can be 0 (a bank listed with no cards yet). */
data class BankChoice(val issuerId: String, val name: String, val fullName: String, val cardCount: Int)

/**
 * "Now listed" (P36): the list has gained [products] that could be the user's unlisted [card]. [bank] is the bank
 * whose cards they are when they are all one bank's ("We now list Northwind cards"), else null. Nothing is matched
 * until the user picks one ([UiSource.chooseProduct]) or says none of them ([UiSource.declineProducts]).
 */
data class NowListedOffer(val card: Instrument, val bank: Issuer?, val products: List<Product>)

/** What happened when the user added a card by hand. */
sealed interface AddCardResult {
    /**
     * The card is in the list now: a new one, or one the phone already had that was hidden, or that had no card from
     * the list chosen and now has the one picked.
     */
    data class Added(val id: InstrumentId) : AddCardResult

    /**
     * The phone already has a card with those digits that could be this one (found in messages, or added before), so
     * no second one was made: "You already have this card". [card] is that card as it is stored now. It may be under
     * another bank or kind than the one just given, and it has taken whatever the user just said that it had no value
     * for (never a different product).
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
 * Every flow emits the current value first. [events] are already deduplicated (UpiDeduplicator, then
 * CrossSenderDeduplicator), manual entries included. [entitlements] is the benefits engine's output for today's India date.
 */
interface UiSource {
    val instruments: Flow<List<Instrument>>

    /**
     * Cards that are gone because they became one with another, whoever found that out (a message, a new list, the
     * user's own answer): the id that is gone to the id the card has now. Since the app started.
     */
    val movedCards: Flow<Map<InstrumentId, InstrumentId>> get() = flowOf(emptyMap())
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
     * The banks "Add a card" and "Which card is this?" list: every issuer of the installed list of cards, with or
     * without a card on it, A to Z by short name. Empty before a list is installed.
     */
    val banks: Flow<List<BankChoice>>
        get() = catalog.map { bankChoices(it) }

    /**
     * "Now listed" offers, the card found most recently first; the screens show the first only. A card is offered
     * while it is unlisted and not hidden and the list has a card of its bank and kind, or one of its kind whose name
     * or other names contain the card name the user typed, that the user has not said no to. Empty with no list.
     */
    val nowListedOffers: Flow<List<NowListedOffer>>
        get() = combine(instruments, catalog) { cards, list -> nowListedOffers(cards, list) }

    /**
     * The network the messages about a card print beside its digits, for the cards that still need an answer (P76). It
     * only orders what "Which card is this?" offers; cards whose messages state none, or two, are not here.
     */
    val statedNetworks: Flow<Map<InstrumentId, Network>>
        get() = flowOf(emptyMap())

    /**
     * Adds a card the user holds. It works with no list of cards installed and offline. The same search a bank
     * message goes through runs first (phone-data-model.md 8.7), so a card the phone already has is given back as
     * [AddCardResult.AlreadyAdded] and a later message about this card joins it.
     *
     * Throws [IllegalArgumentException] for anything but four digits, a product or listed bank the installed list
     * does not hold, a kind that is not a card, a bank or card name that is too long (or a blank typed bank), a bill
     * date outside 1 to 31, or a credit limit on a debit card.
     */
    suspend fun addCard(spec: AddCardSpec): AddCardResult

    /** [addCard] for a card from the list. */
    @Deprecated("Use addCard(AddCardSpec.Listed(productId, last4)).", ReplaceWith("addCard(AddCardSpec.Listed(productId, last4))"))
    suspend fun addCard(productId: String, last4: String): AddCardResult = addCard(AddCardSpec.Listed(productId, last4))

    /**
     * "This is my card": maps card [id] to a product of the installed list and ends its "Which card is this?"
     * prompts. The card takes the product's bank, whatever bank its messages suggested; when the phone already has that
     * bank's card with the same kind and digits the two become one, with nothing the user entered and no message
     * lost. Returns the id the card has afterwards: [id], or the other card's when that one was kept. Returns [id],
     * changing nothing, when there is no such card.
     *
     * Throws [IllegalArgumentException] for a product the installed list does not hold, or a bank account.
     */
    suspend fun chooseProduct(id: InstrumentId, productId: String): InstrumentId

    /** Maps a card to a product ([chooseProduct], without the id), or with null takes its product away. */
    @Deprecated("Use chooseProduct(id, productId), which returns the card's id after a merge; markUnlisted for a card that is not listed.")
    suspend fun mapInstrument(id: InstrumentId, productId: String?)

    /**
     * "My card isn't listed" for card [id]: ends its "Which card is this?" prompts, and takes away a product chosen
     * before. [cardName] is the name on the card (null or blank keeps the stored one). [bank] is given when the user
     * named it: null keeps the bank the card has. A listed bank becomes the card's bank, which can make it one card with
     * another, as in [chooseProduct]; a typed name is stored, and replaces the bank its messages suggested unless it only
     * spells that bank differently (phone-data-model.md 8.7, "The user names another bank"). Returns the id the
     * card has afterwards. Returns [id], changing nothing, when there is no such card.
     *
     * Throws [IllegalArgumentException] for a bank account, a name that is too long, or a bank the list does not hold.
     */
    suspend fun markUnlisted(id: InstrumentId, cardName: String? = null, bank: BankRef? = null): InstrumentId

    /**
     * Saves "Card details" for card [id], see [CardDetails]. The bank is handled as in [markUnlisted], and later
     * messages still find the card. Returns the id the card
     * has afterwards, or [id], changing nothing, when there is no such card.
     *
     * Throws [IllegalArgumentException] for a name that is too long, a bank the list does not hold, a credit limit
     * that is not more than zero or not on a credit card, or a card name or network on a bank account.
     */
    suspend fun setCardDetails(id: InstrumentId, details: CardDetails): InstrumentId

    /**
     * The senders whose messages gave each card its payments, and which of them count (phone-data-model.md 8.7, "Own
     * reports"). [events] and everything worked out from it hold the counted ones only.
     */
    val cardReporters: Flow<Map<InstrumentId, List<CardReporter>>> get() = flowOf(emptyMap())

    /**
     * The user says sender [senderKey] is (or is not) card [id]'s bank, so its messages count (or stop counting). Changes
     * nothing on a card a listed sender reports on, for a sender with no message about the card, or when nobody would be
     * left to count.
     */
    suspend fun setSenderCounted(id: InstrumentId, senderKey: String, counted: Boolean): Unit =
        throw UnsupportedOperationException("choosing which senders count is not available from this source")

    suspend fun renameInstrument(id: InstrumentId, nickname: String?)
    suspend fun setStatementDayOverride(id: InstrumentId, day: Int?)

    /**
     * "Pay by": the day of the month (1 to 31) the user pays this card's bill by, or null to clear it. Used for an
     * expected bill's date only when nothing better is known (phone-data-model.md 8.3).
     */
    suspend fun setDueDayOverride(id: InstrumentId, day: Int?)

    /**
     * "None of these": the user was offered [productIds] for card [id] and said no. They are remembered on the card
     * and not offered for it again ([nowListedOffers]).
     */
    suspend fun declineProducts(id: InstrumentId, productIds: Collection<String>)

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

    /**
     * Keeps [amount] as the rupee value of transaction [eventId], which is in another currency, or forgets it when null
     * (phone-data-model.md 8.8). Stored on the phone only; [events] and every derived view then use it. Returns false,
     * changing nothing, when the event is not found or its rupees are known from the bank.
     */
    suspend fun setRupeeAmount(eventId: EventId, amount: Paise?): Boolean =
        throw UnsupportedOperationException("rupee amounts are not available from this source")
}
