package dev.thecodepapaya.cardmaxxing.ui.source

import dev.thecodepapaya.cardmaxxing.core.domain.CardReporter
import dev.thecodepapaya.cardmaxxing.core.domain.CountedEvents
import dev.thecodepapaya.cardmaxxing.core.domain.EVENT_ORDER
import dev.thecodepapaya.cardmaxxing.core.domain.OwnReports
import dev.thecodepapaya.cardmaxxing.core.domain.SameCard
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
import dev.thecodepapaya.cardmaxxing.core.model.IssuerKeys
import dev.thecodepapaya.cardmaxxing.core.model.ManualEntry
import dev.thecodepapaya.cardmaxxing.core.model.Paise
import dev.thecodepapaya.cardmaxxing.core.model.ParsedBy
import dev.thecodepapaya.cardmaxxing.core.model.ParserVersion
import dev.thecodepapaya.cardmaxxing.core.model.RawSmsId
import dev.thecodepapaya.cardmaxxing.core.model.UnprovenAccount
import dev.thecodepapaya.cardmaxxing.core.model.ReviewReason
import dev.thecodepapaya.cardmaxxing.core.model.catalog.CatalogSnapshot
import dev.thecodepapaya.cardmaxxing.core.model.catalog.LoungeDirectory
import dev.thecodepapaya.cardmaxxing.core.model.catalog.Network
import dev.thecodepapaya.cardmaxxing.core.model.catalog.SpendCategory
import dev.thecodepapaya.cardmaxxing.core.model.serialization.INDIA
import dev.thecodepapaya.cardmaxxing.core.parsing.detect.BankSenderList
import dev.thecodepapaya.cardmaxxing.core.parsing.detect.PrintedNetwork
import dev.thecodepapaya.cardmaxxing.core.parsing.rules.Wording
import dev.thecodepapaya.cardmaxxing.core.ports.BalanceTracker
import dev.thecodepapaya.cardmaxxing.core.ports.BenefitsEngine
import dev.thecodepapaya.cardmaxxing.core.ports.BillingCycleEstimator
import dev.thecodepapaya.cardmaxxing.core.ports.CrossSenderDeduplicator
import dev.thecodepapaya.cardmaxxing.core.ports.EventOrigin
import dev.thecodepapaya.cardmaxxing.core.ports.IgnoreReason
import dev.thecodepapaya.cardmaxxing.core.ports.LlmAvailability
import dev.thecodepapaya.cardmaxxing.core.ports.OnDeviceLlm
import dev.thecodepapaya.cardmaxxing.core.ports.ParseOutcome
import dev.thecodepapaya.cardmaxxing.core.ports.ScrubResult
import dev.thecodepapaya.cardmaxxing.core.ports.Scrubber
import dev.thecodepapaya.cardmaxxing.core.ports.TemplateEngine
import dev.thecodepapaya.cardmaxxing.core.ports.UpiDeduplicator
import dev.thecodepapaya.cardmaxxing.data.repository.RekeyResult
import dev.thecodepapaya.cardmaxxing.pack.CurrentPack
import dev.thecodepapaya.cardmaxxing.sms.ConsentRetry
import dev.thecodepapaya.cardmaxxing.sms.StoreInstrumentResolver
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.cancellation.CancellationException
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
    /** The active data pack's catalog, decoded. */
    val catalog: Flow<CatalogSnapshot>
    /** Its lounges, decoded. */
    val lounges: Flow<LoungeDirectory>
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

    /** [UiSource.answerAccount]. */
    suspend fun answerAccount(account: UnprovenAccount, mine: Boolean?): Unit = throw UnsupportedOperationException("SMS processing is not set up")

    /**
     * Two cards have just become one: recompute what the app stores from the events (duplicate marks, balance
     * anchors), as after any parse. The screens do not wait on it; they compute their own views from the events.
     */
    suspend fun refreshDerivedViews() {}
}

/** The events that count, plus the balance readings the removed duplicates carried (phone-data-model 8.2). */
internal data class DedupedLedger(
    val counted: List<Event>,
    val forBalances: List<Event>,
    val reporters: Map<InstrumentId, List<CardReporter>>,
)

/**
 * [UiSource] over the app's storage ([UiStore], normally [RepositoryUiStore]) and the pure core ports. Derived views
 * are recomputed from the event table whenever it changes: the events that count (CountedEvents: a card's own bank's
 * reports, each payment once), balance estimates, billing-cycle estimates (BillingCycleEstimator, the
 * user's overrides included) and entitlements. Nothing derived is written back.
 *
 * Adding and identifying cards follows phone-data-model.md 8.7: it needs no list of cards, never makes a second card
 * for one the phone has, and merges two records of one card when the user's answer shows they are the same.
 *
 * The derived flows are shared in [scope] while anything collects them (5 s grace), so one database change runs
 * deduplication, cycle estimation and the benefits engine once however many screens listen. [today] re-emits at
 * India midnight, so the cycle estimates and entitlements move to the new date without a database change. A failure
 * reaches every collector and the next one to collect tries again ([shareWithFailures]).
 */
class RepositoryUiSource(
    private val store: UiStore,
    private val hooks: UiHooks,
    deduplicator: UpiDeduplicator,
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
    /** Removes a payment a second sender also reported (P34); null leaves such pairs in. */
    crossSenderDeduplicator: CrossSenderDeduplicator? = null,
    /** The banks' headers and names the app ships (D104), for a bank the installed list does not have. */
    private val bankSenders: () -> BankSenderList = { CurrentPack.shared.pack.bankSenders },
    private val wording: () -> Wording = { CurrentPack.shared.pack.wording },
) : UiSource {

    private val sharing = SharingStarted.WhileSubscribed(5_000)
    private fun <T> Flow<T>.shared(scope: CoroutineScope): Flow<T> = shareWithFailures(scope, sharing)

    private val today: Flow<LocalDate> = today.distinctUntilChanged().shared(scope)

    override val instruments: Flow<List<Instrument>> = store.observeInstruments().shared(scope)
    override val movedCards: Flow<Map<InstrumentId, InstrumentId>> =
        combine(store.observeMerges(), instruments) { merges, cards -> movedCards(merges, cards) }.distinctUntilChanged()
    override val catalog: Flow<CatalogSnapshot> = hooks.catalog.shared(scope)
    override val lounges: Flow<LoungeDirectory> = hooks.lounges.shared(scope)

    override val nowListedOffers: Flow<List<NowListedOffer>> =
        combine(instruments, catalog) { cards, list -> nowListedOffers(cards, list) }.distinctUntilChanged()

    /** What one stored message says of a card: the network beside its digits, and whether a template read it. */
    private class Said(val network: Network?, val byTemplate: Boolean)

    /** A message never changes and is read again only by a later parser, so each reading of one is looked at once. */
    private val said = ConcurrentHashMap<Triple<RawSmsId, String, ParserVersion?>, Said>()

    override val cardEvidence: Flow<Map<InstrumentId, CardEvidence>> = combine(instruments, store.observeEvents()) { cards, events ->
        val asking = cards.filter { it.isCard && it.productId == null }
        if (asking.isEmpty()) return@combine emptyMap()
        val byCard = events.groupBy { it.instrumentId }
        asking.mapNotNull { card ->
            val readBy = byCard[card.id].orEmpty().sortedWith(EVENT_ORDER.reversed())
                .mapNotNull { it.source as? EventSource.Sms }.associateTo(LinkedHashMap()) { it.rawSmsId to it.parserVersion }
            val keys = (listOfNotNull(card.discoveredFrom) + readBy.keys).distinct().take(EVIDENCE_MESSAGES).map { Triple(it, card.last4, readBy[it]) }
            val unread = keys.filterNot(said::containsKey).associateBy { it.first }
            if (unread.isNotEmpty()) {
                store.rawSms(unread.keys.toList()).forEach { said[unread.getValue(it.id)] = Said(PrintedNetwork.of(it.body, card.last4, wording().lexicon), it.templateId != null) }
            }
            val messages = keys.mapNotNull(said::get).ifEmpty { return@mapNotNull null }
            card.id to CardEvidence(messages.mapNotNullTo(HashSet()) { it.network }.singleOrNull(), kindGuessed = messages.none { it.byTemplate })
        }.toMap()
    }.distinctUntilChanged().shared(scope)

    /** Keys of the senders the installed list names, whatever their kind (EventOrigin.listed), or an earlier one named. */
    private val listedSenders: Flow<Set<String>> = combine(catalog, store.observeListedSenders()) { list, once ->
        listedKeys(list, once)
    }.distinctUntilChanged()

    private fun listedKeys(list: CatalogSnapshot, once: Set<String>): Set<String> =
        list.senders.mapTo(HashSet()) { it.key } + once

    /** Sender key and arrival time of a stored message; neither ever changes, so they are read once. */
    private val arrivals = ConcurrentHashMap<RawSmsId, Pair<String, Instant>>()

    private val counted = CountedEvents(deduplicator, crossSenderDeduplicator)

    private val ledger: Flow<DedupedLedger> = combine(store.observeEvents(), instruments, listedSenders, store.observeSaidSpends()) { all, inst, listed, said ->
        val originOf = originsOf(all, listed)
        val result = counted.of(all, inst, said, originOf)
        DedupedLedger(result.kept, result.kept + result.readingsFromRemoved, OwnReports.reporters(all, inst, originOf))
    }.shared(scope)

    /** Which message each of [events] came from: its sender, whether that is one of [listed], and when it arrived. */
    private suspend fun originsOf(events: List<Event>, listed: Set<String>): (EventId) -> EventOrigin? {
        val messages = events.mapNotNull { e -> (e.source as? EventSource.Sms)?.let { e.id to it.rawSmsId } }.toMap()
        val unread = messages.values.filterNot(arrivals::containsKey).distinct()
        if (unread.isNotEmpty()) arrivals += store.arrivals(unread)
        return { id -> messages[id]?.let(arrivals::get)?.let { (sender, at) -> EventOrigin(sender, sender in listed, at) } }
    }

    override val cardReporters: Flow<Map<InstrumentId, List<CardReporter>>> = ledger.map { it.reporters }.distinctUntilChanged()

    override suspend fun setSenderCounted(id: InstrumentId, senderKey: String, counted: Boolean) {
        val list = hooks.catalog.first()
        // Worked out from what is stored, in the write itself: [cardReporters] hears of a write a moment later, and a
        // second choice made from it before then would undo the first.
        val changed = store.transaction {
            val card = store.instrument(id)?.takeUnless { it.isWallet } ?: return@transaction false
            val events = store.events().filter { it.instrumentId == id }
            val reporters = OwnReports.reporters(events, listOf(card), originsOf(events, listedKeys(list, store.listedSenders())))[id].orEmpty()
            if (reporters.any { it.listed } || reporters.none { it.senderKey == senderKey }) return@transaction false
            val now = reporters.filter { it.counts }.map { it.senderKey }
            val next = if (counted) (now + senderKey).distinct() else now - senderKey
            if (next.isEmpty() || next == now) return@transaction false
            store.updateInstrument(id) { it.copy(countedSenders = next) } != null
        }
        if (changed) refreshStoredViews()
    }

    override val events: Flow<List<Event>> = ledger.map { it.counted }

    override val balances: Flow<List<BalanceEstimate>> = combine(ledger, instruments, this.today) { l, inst, day ->
        balanceTracker.estimateAll(inst.filterNot { it.archived }, l.forBalances, day)
    }.shared(scope)

    override val billingCycles: Flow<List<BillingCycleEstimate>> = combine(instruments, events, catalog, this.today) { inst, ev, cat, day ->
        estimateCycles(cycleEstimator, inst, ev, cat, day)
    }.shared(scope)

    override val entitlements: Flow<EntitlementState?> =
        combine(catalog, instruments, events, billingCycles, this.today) { cat, inst, ev, cycles, day ->
            benefitsEngine.evaluate(cat, inst, statementDays(inst, cycles), ev, day)
        }.shared(scope)

    override val reviewQueue: Flow<List<ReviewEntry>> = combine(store.observeOpenReview(), store.observeAccountAnswers()) { items, answers ->
        val sms = store.rawSms(items.map { it.rawSmsId }).associateBy { it.id }
        items.mapNotNull { item -> sms[item.rawSmsId]?.let { ReviewEntry(item, it) } }.filterNot { (item, sms) ->
            // The user said whose it is not. It may have been under the sender's own key then.
            item.account?.let { answers[it] ?: answers[it.copy(issuerId = IssuerKeys.forSender(sms.senderKey))] } == false
        }
    }

    override val notMyAccounts: Flow<List<UnprovenAccount>> =
        store.observeAccountAnswers().map { answers -> answers.filterValues { !it }.keys.toList() }.distinctUntilChanged()

    override suspend fun answerAccount(account: UnprovenAccount, mine: Boolean?) = hooks.answerAccount(account, mine)

    /**
     * Bumped after anything here that can store a template (an approved upload). Templates otherwise change only
     * through the daily sync, which updates the last-sync time; the data package has no template-count flow.
     */
    private val templatesTouched = MutableStateFlow(0)

    override val syncStatus: Flow<SyncStatus> = combine(
        store.observeLastDailySyncAt(), hooks.syncRunning, hooks.lastSyncError, catalog, templatesTouched,
    ) { last, running, error, _, _ ->
        SyncStatus(
            packVersion = store.packVersion(),
            packCreatedAt = store.packCreatedAt(),
            templateCount = store.templateCount(),
            lastSyncAt = last,
            lastError = error,
            running = running,
        )
    }

    override val spendCategories: Flow<List<SpendCategory>> =
        catalog.map { it.spendCategories }.distinctUntilChanged()

    override suspend fun setMerchantCategory(eventId: EventId, categoryId: String?): Boolean {
        val corrections = merchantCategories
            ?: throw UnsupportedOperationException("merchant category corrections are not wired")
        val event = store.observeEvents().first().firstOrNull { it.id == eventId } ?: return false
        val merchantKey = event.merchantKeyOrNull() ?: return false
        corrections.setCategory(merchantKey, categoryId)
        return true
    }

    override suspend fun setRupeeAmount(eventId: EventId, amount: Paise?): Boolean {
        require(amount == null || amount.value > 0) { "a rupee value is above zero" }
        return store.setRupees(eventId, amount, clock.instant()).also { if (it) refreshStoredViews() }
    }

    // Nothing stored depends on it (DerivedViewsRefresher), so there is nothing to refresh.
    override suspend fun setSaidSpend(eventId: EventId, said: Boolean): Boolean = store.setSaidSpend(eventId, said, clock.instant())

    override val setupProgress: Flow<SetupProgress> = hooks.setupProgress
    override val onboardingDone: Flow<Boolean> = hooks.onboardingDone

    override suspend fun llmAvailability(): LlmAvailability = onDeviceLlm.availability()

    override suspend fun addCard(spec: AddCardSpec): AddCardResult {
        val checked = checkCard(spec, hooks.catalog.first(), bankSenders)
        var refresh = false
        val result = store.transaction {
            val existing = findExistingCard(store.instruments(), checked.issuerKey, checked.kind, checked.last4)?.card
            if (existing == null) {
                val card = newCard(checked)
                store.saveInstrument(card)
                return@transaction AddCardResult.Added(card.id)
            }
            // 8.7 step 3: the listed bank the user names becomes the bank of a card that had none the list knows.
            val takesBank = !IssuerKeys.isLocal(checked.issuerKey) && existing.issuerId != checked.issuerKey
            val id = if (takesBank) store.rekey(existing.id, checked.issuerKey).also { refresh = existing.isAbroad || it is RekeyResult.Merged }.id ?: existing.id else existing.id
            val after = store.updateInstrument(id) { it.filledFrom(checked) } ?: existing
            if (countsAsAdded(existing, after)) AddCardResult.Added(id) else AddCardResult.AlreadyAdded(after)
        }
        if (refresh) refreshStoredViews()
        return result
    }

    /**
     * After two cards became one, a rupee value was typed, a sender was counted or left out, or a card of another country got a bank here. The change is stored and stands whatever happens here: what this recomputes are
     * caches, which the next parse recomputes anyway, so a failure is not the user's failed save.
     */
    private suspend fun refreshStoredViews() {
        try {
            hooks.refreshDerivedViews()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
        }
    }

    /**
     * A new card added by hand. Its id is the one a message about it would give it, so a rebuild finds the same card;
     * when a card that has since moved to another bank still has that id, the next free one.
     */
    private suspend fun newCard(checked: CheckedCard): Instrument {
        val base = StoreInstrumentResolver.idFor(checked.issuerKey, checked.kind, checked.last4)
        var id = base
        var n = 2
        while (store.instrument(id) != null) id = InstrumentId("${base.value}#${n++}")
        return Instrument(
            id = id,
            kind = checked.kind,
            issuerId = checked.issuerKey,
            last4 = checked.last4,
            productId = null,
            nickname = null,
            discoveredAt = clock.instant(),
            discoveredFrom = null,
            cardSince = null,
            statementDayOverride = null,
            archived = false,
        ).describedBy(checked)
    }

    /**
     * Inside a transaction: card [card] becomes a [kind] card of the bank the user named, [issuerId], whatever its
     * messages suggested (8.7, "The user names another bank"). Returns the id that holds the card now and whether two
     * cards became one. That is looked at here, where no other writer comes in between: the card it becomes one with
     * must be the one the user agreed to, [mergeWith] (D114).
     */
    private suspend fun takeBank(card: Instrument, issuerId: String, kind: InstrumentKind, list: CatalogSnapshot, mergeWith: InstrumentId?): Pair<InstrumentId, Boolean> {
        if (card.issuerId == issuerId && card.kind == kind) return card.id to false
        SameCard.of(SameCard.candidates(card, store.instruments()), issuerId, kind)?.let { if (it.id != mergeWith) throw MergeNotAgreed(it.id) }
        val result = store.rekey(card.id, issuerId, remember = card.issuerId in messageBanks(card, list), cardKind = kind)
        return (result.id ?: card.id) to (result is RekeyResult.Merged)
    }

    /**
     * The issuers whose senders wrote about [card]. Only such a bank is remembered when the user names another: one picked by
     * mistake, or for a card added by hand, never wrote about it, and its messages are about other cards.
     */
    private suspend fun messageBanks(card: Instrument, list: CatalogSnapshot): Set<String> {
        val messages = store.events().filter { it.instrumentId == card.id }.mapNotNullTo(HashSet()) { (it.source as? EventSource.Sms)?.rawSmsId }
        card.discoveredFrom?.let(messages::add)
        val senders = list.senders
        val issuers = bankSenders().under(senders) + senders.associate { it.key to it.issuerId }
        return store.arrivals(messages.toList()).values.mapNotNullTo(HashSet()) { (sender, _) -> issuers[sender] }
    }

    override suspend fun chooseProduct(id: InstrumentId, productId: String, mergeWith: InstrumentId?): InstrumentId {
        val list = hooks.catalog.first()
        val product = requireNotNull(list.products.firstOrNull { it.id == productId }) { "unknown product" }
        var refresh = false
        val now = store.transaction {
            val card = store.instrument(id) ?: return@transaction id
            require(card.isCard) { "bank accounts map to no product" }
            val (at, one) = takeBank(card, product.issuerId, product.instrumentKind(), list, mergeWith)
            refresh = one || card.isAbroad
            store.setProduct(at, productId)
            at
        }
        if (refresh) refreshStoredViews()
        return now
    }

    override suspend fun markUnlisted(id: InstrumentId, issuerId: String, kind: InstrumentKind?, mergeWith: InstrumentId?): InstrumentId {
        val list = hooks.catalog.first()
        requireKnownBank(issuerId, list, bankSenders)
        var refresh = false
        val now = store.transaction {
            val card = store.instrument(id) ?: return@transaction id
            require(card.isCard) { "only a card can be not listed" }
            val (at, one) = takeBank(card, issuerId, kind ?: card.kind, list, mergeWith)
            refresh = one || card.isAbroad
            store.updateInstrument(at) {
                // The card it has just become one with may have a product the user chose earlier: that answer stands.
                if (one && it.productId != null) it
                else it.copy(productId = null, unlisted = true, declinedProductIds = (it.declinedProductIds + passedOver(list, issuerId, it.kind)).distinct())
            }
            at
        }
        if (refresh) refreshStoredViews()
        return now
    }

    override suspend fun setCardDetails(id: InstrumentId, details: CardDetails) {
        val name = typedName(details.cardName)
        store.updateInstrument(id) {
            requireCreditLimit(details.creditLimit, it.kind)
            it.copy(cardName = name, network = details.network, creditLimit = details.creditLimit)
        }
    }

    override suspend fun renameInstrument(id: InstrumentId, nickname: String?) {
        store.updateInstrument(id) { it.copy(nickname = nickname) }
    }

    override suspend fun setStatementDayOverride(id: InstrumentId, day: Int?) {
        store.updateInstrument(id) { it.copy(statementDayOverride = day) }
    }

    override suspend fun setDueDayOverride(id: InstrumentId, day: Int?) {
        require(day == null || day in 1..31) { "the pay-by day is a day from 1 to 31" }
        store.updateInstrument(id) { it.copy(dueDayOverride = day) }
    }

    override suspend fun archiveInstrument(id: InstrumentId, archived: Boolean) = store.setArchived(id, archived)

    override suspend fun logBenefitUse(id: InstrumentId, series: String, type: BenefitType, at: Instant): EventId {
        val entry = manualUse(id, series, type, at, UUID.randomUUID().toString())
        store.saveManual(entry)
        return entry.id
    }

    override suspend fun removeBenefitUse(use: EventId) = store.deleteManual(use)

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
        /** How many of a card's messages [cardEvidence] looks at: the one it was found in and the latest. */
        private const val EVIDENCE_MESSAGES = 20

        /** Each card of [merges] that is gone, with the card it is now: followed to the end when that one merged too. */
        fun movedCards(merges: Map<InstrumentId, InstrumentId>, cards: List<Instrument>): Map<InstrumentId, InstrumentId> {
            val there = cards.mapTo(HashSet()) { it.id }
            return merges.keys.filter { it !in there }.mapNotNull { gone ->
                var at: InstrumentId = gone
                repeat(merges.size) { if (at !in there) at = merges[at] ?: at }
                if (at in there) gone to at else null
            }.toMap()
        }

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

        /** One estimate per instrument (phone-data-model 8.3; none for one of another country, P104), with the issuer's typical grace days from the catalog. */
        fun estimateCycles(
            estimator: BillingCycleEstimator,
            instruments: List<Instrument>,
            events: List<Event>,
            catalog: CatalogSnapshot,
            today: LocalDate,
        ): List<BillingCycleEstimate> {
            val issuers = catalog.issuers.associateBy { it.id }
            return instruments.filterNot { it.archived || it.isAbroad }.map { i -> estimator.estimate(i, events, i.issuerId?.let(issuers::get), today) }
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
        fun manualUse(id: InstrumentId, series: String, type: BenefitType, at: Instant, uuid: String): ManualEntry {
            val eventId = EventId("manual:$uuid")
            return ManualEntry(eventId, at, BenefitUsageLogged(eventId, id, at, EventSource.Manual, type, 1, series))
        }
    }
}
