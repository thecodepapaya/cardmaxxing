package dev.thecodepapaya.cardmaxxing.ui.preview

import dev.thecodepapaya.cardmaxxing.ui.source.AddCardResult
import dev.thecodepapaya.cardmaxxing.ui.source.requireLast4
import dev.thecodepapaya.cardmaxxing.ui.source.BackfillProgress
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
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentId
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentKind
import dev.thecodepapaya.cardmaxxing.core.model.RawSmsId
import dev.thecodepapaya.cardmaxxing.core.model.Refund
import dev.thecodepapaya.cardmaxxing.core.model.Spend
import dev.thecodepapaya.cardmaxxing.core.model.ReviewResolution
import dev.thecodepapaya.cardmaxxing.core.model.catalog.CatalogSnapshot
import dev.thecodepapaya.cardmaxxing.core.model.catalog.ProductKind
import dev.thecodepapaya.cardmaxxing.core.model.catalog.SpendCategory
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
    catalog: CatalogSnapshot? = FakeData.catalog,
    instruments: List<Instrument> = FakeData.instruments,
    events: List<Event> = FakeData.events,
    balances: List<BalanceEstimate> = FakeData.balances,
    cycles: List<BillingCycleEstimate> = FakeData.cycles,
    entitlements: EntitlementState? = FakeData.entitlements,
    review: List<ReviewEntry> = FakeData.review,
    var llm: LlmAvailability = LlmAvailability.UNAVAILABLE,
) : UiSource {
    val actions = mutableListOf<String>()

    override val catalog = MutableStateFlow(catalog)
    override val instruments = MutableStateFlow(instruments)
    override val events = MutableStateFlow(events)
    override val balances = MutableStateFlow(balances)
    override val billingCycles = MutableStateFlow(cycles)
    override val entitlements = MutableStateFlow(entitlements)
    override val reviewQueue = MutableStateFlow(review)
    override val syncStatus = MutableStateFlow(SyncStatus(120, 36, 42, Instant.parse("2026-12-23T02:00:00Z"), null, false))
    override val setupProgress = MutableStateFlow(SetupProgress(catalogInstalled = true, templatesInstalled = true, backfill = BackfillProgress.Running(340, 1200)))
    override val onboardingDone = MutableStateFlow(false)

    /** What scrubPreview returns; defaults to a fixed synthetic scrub of the first review message. */
    var scrub: ScrubResult? = ScrubResult(
        "Txn of INR {AMT} on NWB card XX{CARD4} at {MERCHANT} on {DATE:dd-MMM-yy}. Avl lmt INR {BAL}",
        listOf(ScrubSpan(Placeholder.AMT, 11, 19, "{AMT}"), ScrubSpan(Placeholder.CARD4, 34, 38, "{CARD4}")),
    )

    override suspend fun llmAvailability(): LlmAvailability = llm

    private fun updateInstrument(id: InstrumentId, f: (Instrument) -> Instrument) =
        instruments.update { list -> list.map { if (it.id == id) f(it) else it } }

    override suspend fun addCard(productId: String, last4: String): AddCardResult {
        writeError?.let { throw it }
        requireLast4(last4)
        val product = requireNotNull(catalog.value?.products?.firstOrNull { it.id == productId }) { "unknown product" }
        val kind = if (product.kind == ProductKind.CREDIT) InstrumentKind.CREDIT_CARD else InstrumentKind.DEBIT_CARD
        val existing = instruments.value.firstOrNull { it.issuerId == product.issuerId && it.kind == kind && it.last4 == last4 }
        if (existing != null && existing.productId != null && !existing.archived) return AddCardResult.AlreadyAdded(existing)
        actions += "add $productId $last4"
        val id = existing?.id ?: InstrumentId("added:$productId:$last4")
        if (existing != null) {
            updateInstrument(id) { it.copy(productId = productId, archived = false) }
        } else {
            val base = FakeData.instruments.first()
            instruments.update {
                it + base.copy(
                    id = id, kind = kind, issuerId = product.issuerId, last4 = last4,
                    productId = productId, discoveredAt = FakeData.NOW,
                )
            }
        }
        return AddCardResult.Added(id)
    }

    override suspend fun mapInstrument(id: InstrumentId, productId: String?) {
        actions += "map ${id.value} $productId"; updateInstrument(id) { it.copy(productId = productId) }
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

    override suspend fun logBenefitUse(id: InstrumentId, type: BenefitType, at: Instant) {
        writeError?.let { throw it }
        actions += "log ${id.value} ${type.name} $at"
    }

    override suspend fun scrubPreview(id: RawSmsId): ScrubResult? { actions += "preview ${id.value}"; return scrub }

    private fun resolve(id: RawSmsId, resolution: ReviewResolution?) = reviewQueue.update { q ->
        q.map { if (it.item.rawSmsId == id && resolution != null) it.copy(item = it.item.copy(resolvedAt = FakeData.NOW, resolution = resolution)) else it }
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

    override val spendCategories: Flow<List<SpendCategory>> = this.catalog.map { it?.spendCategories.orEmpty() }

    /**
     * Recategorises every spend and refund of the event's merchant in [events], like the real source. Unknown
     * category ids throw, as there. Recorded as "category <eventId> <categoryId>".
     */
    override suspend fun setMerchantCategory(eventId: EventId, categoryId: String?): Boolean {
        writeError?.let { throw it }
        require(categoryId == null || catalog.value?.spendCategories?.any { it.id == categoryId } == true) {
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

    override fun startFirstLaunchSync() { actions += "firstSync" }
    override fun startBackfill(again: Boolean) { actions += "backfill" }
    override fun syncNow() { actions += "sync" }
    override suspend fun completeOnboarding() { actions += "onboarded"; onboardingDone.value = true }
}
