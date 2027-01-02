package dev.thecodepapaya.cardmaxxing.ui.preview

import dev.thecodepapaya.cardmaxxing.ui.source.AddCardResult
import dev.thecodepapaya.cardmaxxing.ui.source.AddCardSpec
import dev.thecodepapaya.cardmaxxing.ui.source.BackfillProgress
import dev.thecodepapaya.cardmaxxing.core.parsing.detect.BankSenderList
import dev.thecodepapaya.cardmaxxing.core.domain.SameCard
import dev.thecodepapaya.cardmaxxing.ui.source.CardEvidence
import dev.thecodepapaya.cardmaxxing.ui.source.MergeNotAgreed
import dev.thecodepapaya.cardmaxxing.ui.source.instrumentKind
import dev.thecodepapaya.cardmaxxing.ui.source.passedOver
import dev.thecodepapaya.cardmaxxing.ui.source.requireKnownBank
import dev.thecodepapaya.cardmaxxing.ui.source.CardDetails
import dev.thecodepapaya.cardmaxxing.ui.source.checkCard
import dev.thecodepapaya.cardmaxxing.ui.source.countsAsAdded
import dev.thecodepapaya.cardmaxxing.ui.source.describedBy
import dev.thecodepapaya.cardmaxxing.ui.source.filledFrom
import dev.thecodepapaya.cardmaxxing.ui.source.findExistingCard
import dev.thecodepapaya.cardmaxxing.ui.source.requireCreditLimit
import dev.thecodepapaya.cardmaxxing.ui.source.typedName
import dev.thecodepapaya.cardmaxxing.ui.source.ReviewEntry
import dev.thecodepapaya.cardmaxxing.ui.source.SetupProgress
import dev.thecodepapaya.cardmaxxing.ui.source.SyncStatus
import dev.thecodepapaya.cardmaxxing.ui.source.UiSource
import dev.thecodepapaya.cardmaxxing.ui.source.UploadResult
import dev.thecodepapaya.cardmaxxing.core.model.BalanceEstimate
import dev.thecodepapaya.cardmaxxing.core.model.BenefitType
import dev.thecodepapaya.cardmaxxing.core.model.BillingCycleEstimate
import dev.thecodepapaya.cardmaxxing.core.model.EntitlementState
import dev.thecodepapaya.cardmaxxing.core.model.Event
import dev.thecodepapaya.cardmaxxing.core.model.EventId
import dev.thecodepapaya.cardmaxxing.core.model.Instrument
import dev.thecodepapaya.cardmaxxing.core.domain.CardReporter
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentId
import dev.thecodepapaya.cardmaxxing.core.model.OwnTransfer
import dev.thecodepapaya.cardmaxxing.core.model.EventSource
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentKind
import dev.thecodepapaya.cardmaxxing.core.model.IssuerKeys
import dev.thecodepapaya.cardmaxxing.core.model.MoneyEvent
import dev.thecodepapaya.cardmaxxing.core.model.Paise
import dev.thecodepapaya.cardmaxxing.core.model.RawSmsId
import dev.thecodepapaya.cardmaxxing.core.model.UnprovenAccount
import dev.thecodepapaya.cardmaxxing.core.model.Refund
import dev.thecodepapaya.cardmaxxing.core.model.RupeeSource
import dev.thecodepapaya.cardmaxxing.core.model.Spend
import dev.thecodepapaya.cardmaxxing.core.model.ReviewResolution
import dev.thecodepapaya.cardmaxxing.core.model.catalog.CatalogSnapshot
import dev.thecodepapaya.cardmaxxing.core.model.catalog.Network
import dev.thecodepapaya.cardmaxxing.core.model.catalog.SpendCategory
import dev.thecodepapaya.cardmaxxing.core.model.estimated
import dev.thecodepapaya.cardmaxxing.core.model.withRupees
import dev.thecodepapaya.cardmaxxing.core.ports.LlmAvailability
import dev.thecodepapaya.cardmaxxing.core.ports.Placeholder
import dev.thecodepapaya.cardmaxxing.core.ports.ScrubResult
import dev.thecodepapaya.cardmaxxing.core.ports.ScrubSpan
import java.time.Instant
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update

/**
 * In-memory [UiSource] over [FakeData], for Compose previews and ViewModel tests. Writes update the flows and are
 * recorded in [actions] so tests can assert on them. Nothing here touches the network.
 */
class FakeUiSource(
    catalog: CatalogSnapshot = FakeData.catalog,
    instruments: List<Instrument> = FakeData.instruments,
    events: List<Event> = FakeData.events,
    balances: List<BalanceEstimate> = FakeData.balances,
    cycles: List<BillingCycleEstimate> = FakeData.cycles,
    entitlements: EntitlementState? = FakeData.entitlements,
    review: List<ReviewEntry> = FakeData.review,
    var llm: LlmAvailability = LlmAvailability.UNAVAILABLE,
    /** The banks the app ships, all invented. */
    private val bankSenders: BankSenderList = BANK_SENDERS,
) : UiSource {
    val actions = mutableListOf<String>()

    override val catalog = MutableStateFlow(catalog)
    override val lounges = MutableStateFlow(FakeData.lounges)
    override val instruments = MutableStateFlow(instruments)
    override val movedCards = MutableStateFlow(emptyMap<InstrumentId, InstrumentId>())
    override val events = MutableStateFlow(events)
    override val cardReporters = MutableStateFlow(emptyMap<InstrumentId, List<CardReporter>>())
    override val cardEvidence = MutableStateFlow(emptyMap<InstrumentId, CardEvidence>())

    override suspend fun setSenderCounted(id: InstrumentId, senderKey: String, counted: Boolean) {
        actions += "count ${id.value} $senderKey $counted"
        cardReporters.update { all -> all + (id to all[id].orEmpty().map { if (it.senderKey == senderKey) it.copy(counts = counted) else it }) }
    }
    override val balances = MutableStateFlow(balances)
    override val billingCycles = MutableStateFlow(cycles)
    override val entitlements = MutableStateFlow(entitlements)
    override val reviewQueue = MutableStateFlow(review)
    override val syncStatus = MutableStateFlow(SyncStatus(128, Instant.parse("2026-12-20T19:30:00Z"), 36, Instant.parse("2026-12-23T02:00:00Z"), null, false))
    override val setupProgress = MutableStateFlow(SetupProgress(BackfillProgress.Running(340, 1200)))
    override val onboardingDone = MutableStateFlow(false)

    /** What scrubPreview returns; defaults to a fixed synthetic scrub of the first review message. */
    var scrub: ScrubResult? = ScrubResult(
        "Txn of INR {AMT} on NWB card XX{CARD4} at {MERCHANT} on {DATE:dd-MMM-yy}. Avl lmt INR {BAL}",
        listOf(ScrubSpan(Placeholder.AMT, 11, 19, "{AMT}"), ScrubSpan(Placeholder.CARD4, 34, 38, "{CARD4}")),
    )

    override suspend fun llmAvailability(): LlmAvailability = llm

    private fun updateInstrument(id: InstrumentId, f: (Instrument) -> Instrument) =
        instruments.update { list -> list.map { if (it.id == id) f(it) else it } }

    /**
     * Gives card [id] the issuer key [issuerKey], like the real source: in place, or, when another card already has
     * that identity, as one card (the one with a product, else the older, keeps its id and both cards' values).
     * Returns the id the card has afterwards.
     */
    private fun rekey(id: InstrumentId, issuerKey: String, byUser: Boolean = false, cardKind: InstrumentKind? = null): InstrumentId {
        val stored = instruments.value.firstOrNull { it.id == id } ?: return id
        val moving = when (cardKind) {
            null, stored.kind -> stored
            InstrumentKind.CREDIT_CARD -> stored.copy(kind = cardKind)
            else -> stored.copy(kind = cardKind, creditLimit = null, statementDayOverride = null, dueDayOverride = null)
        }
        if (moving.issuerId == issuerKey && moving.kind == stored.kind) return id
        // Only the bank its messages are from: the first one, for a card found in them (RepositoryUiSource.messageBanks).
        val left = listOfNotNull(moving.issuerId).filter { byUser && !IssuerKeys.isLocal(it) && moving.discoveredFrom != null && moving.movedFrom.isEmpty() }
        val there = instruments.value.firstOrNull { it.id != id && it.issuerId == issuerKey && it.kind == moving.kind && it.last4 == moving.last4 }
        if (there == null) {
            updateInstrument(id) { moving.copy(issuerId = issuerKey, movedFrom = (moving.movedFrom + left).distinct() - issuerKey) }
            return id
        }
        val keep = when {
            (moving.productId != null) != (there.productId != null) -> if (moving.productId != null) moving else there
            else -> minOf(moving, there, compareBy<Instrument>({ it.discoveredAt }, { it.id.value }))
        }
        val drop = if (keep.id == moving.id) there else moving
        val product = keep.productId ?: drop.productId
        val one = keep.copy(
            issuerId = issuerKey, productId = product, nickname = keep.nickname ?: drop.nickname,
            discoveredAt = minOf(keep.discoveredAt, drop.discoveredAt), discoveredFrom = keep.discoveredFrom ?: drop.discoveredFrom,
            cardSince = keep.cardSince ?: drop.cardSince, statementDayOverride = keep.statementDayOverride ?: drop.statementDayOverride,
            archived = keep.archived && drop.archived, cardName = keep.cardName ?: drop.cardName,
            network = keep.network ?: drop.network, unlisted = product == null && (keep.unlisted || drop.unlisted),
            creditLimit = keep.creditLimit ?: drop.creditLimit, dueDayOverride = keep.dueDayOverride ?: drop.dueDayOverride,
            declinedProductIds = (keep.declinedProductIds + drop.declinedProductIds).distinct(),
            countedSenders = (keep.countedSenders + drop.countedSenders).distinct(),
            movedFrom = (keep.movedFrom + drop.movedFrom + left).distinct() - issuerKey,
        )
        instruments.update { list -> list.filterNot { it.id == drop.id }.map { if (it.id == keep.id) one else it } }
        return keep.id
    }

    /** Recorded as "add <productId> <last4>" for a card from the list, "add unlisted <issuer key> <last4>" otherwise. */
    override suspend fun addCard(spec: AddCardSpec): AddCardResult {
        writeError?.let { throw it }
        val checked = checkCard(spec, catalog.value) { bankSenders }
        val existing = findExistingCard(instruments.value, checked.issuerKey, checked.kind, checked.last4)?.card
        val action = if (checked.productId != null) "add ${checked.productId} ${checked.last4}" else "add unlisted ${checked.issuerKey} ${checked.last4}"
        if (existing == null) {
            actions += action
            val id = InstrumentId("added:${checked.productId ?: checked.issuerKey}:${checked.last4}")
            val base = FakeData.instruments.first()
            instruments.update {
                it + base.copy(id = id, kind = checked.kind, issuerId = checked.issuerKey, last4 = checked.last4, discoveredAt = FakeData.NOW)
                    .describedBy(checked)
            }
            return AddCardResult.Added(id)
        }
        val takesBank = !IssuerKeys.isLocal(checked.issuerKey) && existing.issuerId != checked.issuerKey
        val id = if (takesBank) rekey(existing.id, checked.issuerKey) else existing.id
        val before = instruments.value.first { it.id == id }
        val after = before.filledFrom(checked)
        updateInstrument(id) { after }
        if (!countsAsAdded(existing, after)) return AddCardResult.AlreadyAdded(after)
        actions += action
        return AddCardResult.Added(id)
    }

    private fun agreed(card: Instrument, issuerId: String, kind: InstrumentKind, mergeWith: InstrumentId?) {
        SameCard.of(SameCard.candidates(card, instruments.value), issuerId, kind)?.let { if (it.id != mergeWith) throw MergeNotAgreed(it.id) }
    }

    /** Recorded as "map <id> <productId>". */
    override suspend fun chooseProduct(id: InstrumentId, productId: String, mergeWith: InstrumentId?): InstrumentId {
        writeError?.let { throw it }
        val product = requireNotNull(catalog.value.products.firstOrNull { it.id == productId }) { "unknown product" }
        val card = instruments.value.firstOrNull { it.id == id } ?: return id
        require(card.isCard) { "bank accounts map to no product" }
        agreed(card, product.issuerId, product.instrumentKind(), mergeWith)
        actions += "map ${id.value} $productId"
        val now = rekey(id, product.issuerId, byUser = true, cardKind = product.instrumentKind())
        updateInstrument(now) { it.copy(productId = productId, unlisted = false) }
        return now
    }

    /** Recorded as "other <id> <issuerId>". */
    override suspend fun markUnlisted(id: InstrumentId, issuerId: String, kind: InstrumentKind?, mergeWith: InstrumentId?): InstrumentId {
        writeError?.let { throw it }
        requireKnownBank(issuerId, catalog.value) { bankSenders }
        val card = instruments.value.firstOrNull { it.id == id } ?: return id
        require(card.isCard) { "only a card can be not listed" }
        agreed(card, issuerId, kind ?: card.kind, mergeWith)
        actions += "other ${id.value} $issuerId"
        val count = instruments.value.size
        val now = rekey(id, issuerId, byUser = true, cardKind = kind)
        val merged = instruments.value.size < count
        updateInstrument(now) {
            if (merged && it.productId != null) it
            else it.copy(productId = null, unlisted = true, declinedProductIds = (it.declinedProductIds + passedOver(catalog.value, issuerId, it.kind)).distinct())
        }
        return now
    }

    /** Recorded as "details <id>". */
    override suspend fun setCardDetails(id: InstrumentId, details: CardDetails) {
        writeError?.let { throw it }
        val name = typedName(details.cardName)
        val card = instruments.value.firstOrNull { it.id == id } ?: return
        requireCreditLimit(details.creditLimit, card.kind)
        actions += "details ${id.value}"
        updateInstrument(id) { it.copy(cardName = name, network = details.network, creditLimit = details.creditLimit) }
    }

    /** Recorded as "dueday <id> <day>". */
    override suspend fun setDueDayOverride(id: InstrumentId, day: Int?) {
        writeError?.let { throw it }
        actions += "dueday ${id.value} $day"; updateInstrument(id) { it.copy(dueDayOverride = day) }
    }

    override suspend fun renameInstrument(id: InstrumentId, nickname: String?) {
        actions += "rename ${id.value} $nickname"; updateInstrument(id) { it.copy(nickname = nickname) }
    }

    override suspend fun setStatementDayOverride(id: InstrumentId, day: Int?) {
        actions += "override ${id.value} $day"; updateInstrument(id) { it.copy(statementDayOverride = day) }
    }

    override suspend fun archiveInstrument(id: InstrumentId, archived: Boolean) {
        actions += "archive ${id.value} $archived"; updateInstrument(id) { it.copy(archived = archived) }
    }

    /** When set, logBenefitUse, declineUpload and dismissReview throw it (tests of failure handling). */
    var writeError: Exception? = null

    override suspend fun logBenefitUse(id: InstrumentId, series: String, type: BenefitType, at: Instant): EventId {
        writeError?.let { throw it }
        actions += "log ${id.value} $series ${type.name} $at"
        return EventId("manual:" + actions.size)
    }

    override suspend fun removeBenefitUse(use: EventId) {
        writeError?.let { throw it }
        actions += "remove use ${use.value}"
    }

    override suspend fun scrubPreview(id: RawSmsId): ScrubResult? { actions += "preview ${id.value}"; return scrub }

    private fun resolve(id: RawSmsId, resolution: ReviewResolution?) = reviewQueue.update { q ->
        q.map { if (it.item.rawSmsId == id && resolution != null) it.copy(item = it.item.copy(resolvedAt = FakeData.NOW, resolution = resolution)) else it }
    }

    override val notMyAccounts = MutableStateFlow(emptyList<UnprovenAccount>())
    private val yes = mutableMapOf<UnprovenAccount, List<ReviewEntry>>()
    private val no = mutableMapOf<UnprovenAccount, List<ReviewEntry>>()

    /** Like the real source: an answer takes the messages that wait for [account] out of the queue, and taking it back returns them. */
    override suspend fun answerAccount(account: UnprovenAccount, mine: Boolean?) {
        writeError?.let { throw it }
        actions += "account ${account.issuerId} ${account.ending} $mine"
        notMyAccounts.update { (if (mine == false) listOf(account) else emptyList()) + (it - account) }
        val waiting = reviewQueue.value.filter { it.item.account == account } + yes.remove(account).orEmpty() + no.remove(account).orEmpty()
        if (mine != null) (if (mine) yes else no)[account] = waiting
        reviewQueue.update { q -> q.filterNot { it.item.account == account } + if (mine == null) waiting else emptyList() }
    }

    /** What approveUpload reports; set it in tests. Throws [approveError] instead when that is set. */
    var approveResult: UploadResult = UploadResult.PARSED
    var approveError: Exception? = null

    /** The text that came with the last approval. */
    var approvedText: String? = null

    override suspend fun approveUpload(id: RawSmsId, previewedText: String): UploadResult {
        actions += "approve ${id.value}"
        approvedText = previewedText
        approveError?.let { throw it }
        return approveResult
    }
    override suspend fun declineUpload(id: RawSmsId) { writeError?.let { throw it }; actions += "decline ${id.value}" }
    override suspend fun dismissReview(id: RawSmsId) {
        writeError?.let { throw it }
        actions += "dismiss ${id.value}"; resolve(id, ReviewResolution.DISMISSED)
    }

    override val spendCategories: Flow<List<SpendCategory>> = this.catalog.map { it.spendCategories }

    /**
     * Recategorises every spend and refund of the event's merchant in [events], like the real source. Unknown
     * category ids throw, as there. Recorded as "category <eventId> <categoryId>".
     */
    override suspend fun setMerchantCategory(eventId: EventId, categoryId: String?): Boolean {
        writeError?.let { throw it }
        require(categoryId == null || catalog.value.spendCategories.any { it.id == categoryId }) {
            "'$categoryId' is not a spend category of the installed catalog"
        }
        val key = when (val e = events.value.firstOrNull { it.id == eventId }) {
            is Spend -> e.merchantKey
            is Refund -> e.merchantKey
            else -> null
        } ?: return false
        actions += "category ${eventId.value} $categoryId"
        events.update { list ->
            list.map { e ->
                when {
                    e is Spend && e.merchantKey == key -> e.copy(category = categoryId)
                    e is Refund && e.merchantKey == key -> e.copy(category = categoryId)
                    else -> e
                }
            }
        }
        return true
    }

    override suspend fun setRupeeAmount(eventId: EventId, amount: Paise?): Boolean {
        writeError?.let { throw it }
        val e = events.value.firstOrNull { it.id == eventId } as? MoneyEvent ?: return false
        val foreign = e.foreign?.takeIf { !it.fromBank } ?: return false
        actions += "rupees ${eventId.value} ${amount?.value}"
        val plain = when (e) {
            is Spend -> e.copy(amount = Paise.ZERO, foreign = foreign.copy(rupees = null))
            is Refund -> e.copy(amount = Paise.ZERO, foreign = foreign.copy(rupees = null))
            else -> return false
        }
        val open = foreign.estimate?.let(plain::estimated) ?: plain
        events.update { list -> list.map { if (it.id != eventId) it else if (amount == null) open else open.withRupees(amount, RupeeSource.USER) } }
        return true
    }

    /** Turns the row between a transfer and a spend, like the real source. */
    override suspend fun setSaidSpend(eventId: EventId, said: Boolean): Boolean {
        writeError?.let { throw it }
        val e = events.value.firstOrNull { it.id == eventId }
        val accounts = instruments.value.filter { it.kind == InstrumentKind.BANK_ACCOUNT }.map { it.id }
        val next = when {
            said && e is OwnTransfer -> Spend(e.id, e.instrumentId, e.occurredAt, e.source, e.amount, e.rail, e.paidTo, e.paidTo?.lowercase(), null, null, e.balanceAfter, e.foreign, saidNotTo = e.to)
            said && e is Spend && e.loadedTo != null -> e.copy(loadedTo = null, saidNotTo = e.loadedTo)
            !said && e is Spend && e.saidNotTo != null ->
                if (e.instrumentId !in accounts) e.copy(loadedTo = e.saidNotTo, saidNotTo = null)
                else OwnTransfer(e.id, e.instrumentId, e.occurredAt, e.source, e.amount, e.rail, e.balanceAfter, e.saidNotTo!!, e.foreign, e.merchantRaw)
            else -> return false
        }
        actions += "spend ${eventId.value} $said"
        events.update { list -> list.map { if (it.id == eventId) next else it } }
        return true
    }

    override fun startFirstLaunchSync() { actions += "firstSync" }
    override fun startBackfill(again: Boolean) { actions += "backfill" }
    override fun syncNow() { actions += "sync" }
    override suspend fun completeOnboarding() { actions += "onboarded"; onboardingDone.value = true }

    companion object {
        /** A credit card of a listed bank that the user said is not listed, with what they typed. */
        val UNLISTED = InstrumentId("card-unlisted")

        /** A card found in messages from a sender the list has no bank for; it still needs an answer. */
        val FROM_MESSAGES = InstrumentId("cc:sender:TDWTRB:4321")

        /** A debit card added by hand, of a bank the list of cards does not have. */
        val OTHER_BANK = InstrumentId("dc:tidewater-bank:5566")

        /** The banks the app ships in previews: one invented bank that the list of cards does not have. */
        val BANK_SENDERS: BankSenderList = BankSenderList.of("tidewater-bank" to ("Tidewater" to listOf("TDWBNK")))

        private fun card(id: InstrumentId, kind: InstrumentKind, issuer: String, last4: String, at: String) =
            FakeData.instruments.first().copy(
                id = id, kind = kind, issuerId = issuer, last4 = last4, productId = null, discoveredAt = Instant.parse(at),
            )

        /** "Northwind Summit", credit: a bank on the list, a card that is not, bill and pay-by days and a limit typed. */
        val unlistedCard: Instrument = card(UNLISTED, InstrumentKind.CREDIT_CARD, "nwb", "7001", "2026-12-20T09:00:00Z").copy(
            unlisted = true, cardName = "Summit", network = Network.MASTERCARD,
            creditLimit = Paise(20_000_000), statementDayOverride = 12, dueDayOverride = 2,
        )

        /** Found in "TDWTRB" messages: no bank name, no card name, no product. */
        val cardFromMessages: Instrument =
            card(FROM_MESSAGES, InstrumentKind.CREDIT_CARD, IssuerKeys.forSender("TDWTRB"), "4321", "2026-12-22T08:15:00Z")

        /**
         * "Tidewater Harbour Debit", from the bank picked and the name typed. The name has the bank in it, so it reads
         * the same where a preview does not pass [BANK_SENDERS].
         */
        val otherBankCard: Instrument =
            card(OTHER_BANK, InstrumentKind.DEBIT_CARD, "tidewater-bank", "5566", "2026-12-19T09:00:00Z")
                .copy(unlisted = true, cardName = "Tidewater Harbour Debit")

        /** The usual sample with one more card, which the list does not have ([unlistedCard]). */
        fun withUnlistedCard(): FakeUiSource = FakeUiSource(instruments = FakeData.instruments + unlistedCard)

        /** The usual sample with two cards of banks the list lacks ([cardFromMessages], [otherBankCard]). */
        fun withUnknownBanks(): FakeUiSource = FakeUiSource(instruments = FakeData.instruments + cardFromMessages + otherBankCard)

        /** A list that has no banks and no cards in it: every picker has only the banks the app ships. */
        fun withEmptyCatalog(): FakeUiSource = FakeUiSource(
            catalog = FakeData.catalog.copy(
                issuers = emptyList(), products = emptyList(), benefitRules = emptyList(), cardProgrammes = emptyList(), senders = emptyList(),
            ),
            instruments = listOf(cardFromMessages, otherBankCard), events = emptyList(), balances = emptyList(),
            cycles = emptyList(), entitlements = null, review = emptyList(),
        )
    }
}
