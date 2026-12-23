package app.cccompare.android.ui.preview

import app.cccompare.android.ui.source.BackfillProgress
import app.cccompare.android.ui.source.ReviewEntry
import app.cccompare.android.ui.source.SetupProgress
import app.cccompare.android.ui.source.SyncStatus
import app.cccompare.android.ui.source.UiSource
import app.cccompare.android.ui.source.UploadResult
import app.cccompare.core.model.BalanceEstimate
import app.cccompare.core.model.BenefitType
import app.cccompare.core.model.BillingCycleEstimate
import app.cccompare.core.model.EntitlementState
import app.cccompare.core.model.Event
import app.cccompare.core.model.Instrument
import app.cccompare.core.model.InstrumentId
import app.cccompare.core.model.RawSmsId
import app.cccompare.core.model.ReviewResolution
import app.cccompare.core.model.catalog.CatalogSnapshot
import app.cccompare.core.ports.LlmAvailability
import app.cccompare.core.ports.Placeholder
import app.cccompare.core.ports.ScrubResult
import app.cccompare.core.ports.ScrubSpan
import java.time.Instant
import kotlinx.coroutines.flow.MutableStateFlow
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

    override suspend fun approveUpload(id: RawSmsId): UploadResult {
        actions += "approve ${id.value}"
        approveError?.let { throw it }
        return approveResult
    }
    override suspend fun declineUpload(id: RawSmsId) { writeError?.let { throw it }; actions += "decline ${id.value}" }
    override suspend fun dismissReview(id: RawSmsId) {
        writeError?.let { throw it }
        actions += "dismiss ${id.value}"; resolve(id, ReviewResolution.DISMISSED)
    }

    override fun startFirstLaunchSync() { actions += "firstSync" }
    override fun startBackfill() { actions += "backfill" }
    override fun syncNow() { actions += "sync" }
    override suspend fun completeOnboarding() { actions += "onboarded"; onboardingDone.value = true }
}
