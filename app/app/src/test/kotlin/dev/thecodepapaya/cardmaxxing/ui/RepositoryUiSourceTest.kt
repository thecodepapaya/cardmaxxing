package dev.thecodepapaya.cardmaxxing.ui

import dev.thecodepapaya.cardmaxxing.ui.preview.FakeData
import dev.thecodepapaya.cardmaxxing.ui.preview.FakeUiSource
import dev.thecodepapaya.cardmaxxing.ui.source.AddCardResult
import dev.thecodepapaya.cardmaxxing.ui.source.BackfillProgress
import dev.thecodepapaya.cardmaxxing.ui.source.MerchantCategories
import dev.thecodepapaya.cardmaxxing.ui.source.RepositoryUiSource
import dev.thecodepapaya.cardmaxxing.ui.source.SetupProgress
import dev.thecodepapaya.cardmaxxing.ui.source.UiHooks
import dev.thecodepapaya.cardmaxxing.ui.source.UiStore
import dev.thecodepapaya.cardmaxxing.ui.source.UploadResult
import dev.thecodepapaya.cardmaxxing.sms.ConsentRetry
import dev.thecodepapaya.cardmaxxing.ui.common.Ledger
import dev.thecodepapaya.cardmaxxing.core.benefits.DefaultBenefitsEngine
import dev.thecodepapaya.cardmaxxing.core.domain.DefaultBalanceTracker
import dev.thecodepapaya.cardmaxxing.core.domain.DefaultBillingCycleEstimator
import dev.thecodepapaya.cardmaxxing.core.domain.DefaultUpiDeduplicator
import dev.thecodepapaya.cardmaxxing.core.model.BalanceKind
import dev.thecodepapaya.cardmaxxing.core.model.BalanceReading
import dev.thecodepapaya.cardmaxxing.core.model.BenefitType
import dev.thecodepapaya.cardmaxxing.core.model.BenefitUsageLogged
import dev.thecodepapaya.cardmaxxing.core.model.BillingCycleEstimate
import dev.thecodepapaya.cardmaxxing.core.model.BillingCycleMethod
import dev.thecodepapaya.cardmaxxing.core.model.EntitlementState
import dev.thecodepapaya.cardmaxxing.core.model.Event
import dev.thecodepapaya.cardmaxxing.core.model.EventId
import dev.thecodepapaya.cardmaxxing.core.model.EventSource
import dev.thecodepapaya.cardmaxxing.core.model.EventType
import dev.thecodepapaya.cardmaxxing.core.model.Instrument
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentId
import dev.thecodepapaya.cardmaxxing.core.model.ManualEntry
import dev.thecodepapaya.cardmaxxing.core.model.Paise
import dev.thecodepapaya.cardmaxxing.core.model.ParseStatus
import dev.thecodepapaya.cardmaxxing.core.model.ParsedBy
import dev.thecodepapaya.cardmaxxing.core.model.ParserVersion
import dev.thecodepapaya.cardmaxxing.core.model.Rail
import dev.thecodepapaya.cardmaxxing.core.model.RawSms
import dev.thecodepapaya.cardmaxxing.core.model.RawSmsId
import dev.thecodepapaya.cardmaxxing.core.model.ReviewItem
import dev.thecodepapaya.cardmaxxing.core.model.ReviewReason
import dev.thecodepapaya.cardmaxxing.core.model.Refund
import dev.thecodepapaya.cardmaxxing.core.model.Spend
import dev.thecodepapaya.cardmaxxing.core.model.StatementGenerated
import dev.thecodepapaya.cardmaxxing.core.model.catalog.CatalogSnapshot
import dev.thecodepapaya.cardmaxxing.core.parsing.scrub.RuleScrubber
import dev.thecodepapaya.cardmaxxing.core.parsing.template.DefaultTemplateEngine
import dev.thecodepapaya.cardmaxxing.core.ports.BenefitsEngine
import dev.thecodepapaya.cardmaxxing.core.ports.IgnoreReason
import dev.thecodepapaya.cardmaxxing.core.ports.LlmAvailability
import dev.thecodepapaya.cardmaxxing.core.ports.LlmExtraction
import dev.thecodepapaya.cardmaxxing.core.ports.OnDeviceLlm
import dev.thecodepapaya.cardmaxxing.core.ports.ParseOutcome
import dev.thecodepapaya.cardmaxxing.core.ports.UpiDeduplicator
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** In-memory [UiStore]; writes update the flows and are recorded. */
private class FakeUiStore(
    instruments: List<Instrument>,
    events: List<Event>,
    review: List<ReviewItem> = emptyList(),
    private val sms: List<RawSms> = emptyList(),
) : UiStore {
    val instruments = MutableStateFlow(instruments)
    val events = MutableStateFlow(events)
    val review = MutableStateFlow(review)
    val writes = mutableListOf<String>()

    override fun observeInstruments(): Flow<List<Instrument>> = instruments
    override suspend fun instrument(id: InstrumentId) = instruments.value.firstOrNull { it.id == id }
    override suspend fun saveInstrument(instrument: Instrument) {
        instruments.update { l -> if (l.any { it.id == instrument.id }) l.map { if (it.id == instrument.id) instrument else it } else l + instrument }
    }
    override suspend fun setProduct(id: InstrumentId, productId: String?) {
        instruments.update { l -> l.map { if (it.id == id) it.copy(productId = productId) else it } }
    }
    override suspend fun setArchived(id: InstrumentId, archived: Boolean) {
        instruments.update { l -> l.map { if (it.id == id) it.copy(archived = archived) else it } }
    }
    override fun observeEvents(): Flow<List<Event>> = events
    override suspend fun saveManual(entry: ManualEntry) { writes += "manual ${entry.id.value}"; events.update { it + entry.event } }
    override fun observeOpenReview(): Flow<List<ReviewItem>> = review
    override suspend fun reviewItem(id: RawSmsId) = review.value.firstOrNull { it.rawSmsId == id }
    override suspend fun rawSms(id: RawSmsId) = sms.firstOrNull { it.id == id }
    override suspend fun rawSms(ids: List<RawSmsId>) = sms.filter { it.id in ids }
    override suspend fun setReviewReason(id: RawSmsId, reason: ReviewReason) { writes += "reason ${id.value} $reason" }
    override suspend fun dismiss(id: RawSmsId, at: Instant) { writes += "dismiss ${id.value} $at" }
    override fun observeLastDailySyncAt(): Flow<Instant?> = flowOf(null)
    override suspend fun templateSetVersion() = 7L
    override suspend fun templateCount() = 3
    override suspend fun catalogVersion() = 42L
}

private class FakeHooks(var outcome: ParseOutcome? = null) : UiHooks {
    override val catalog = MutableStateFlow<CatalogSnapshot?>(FakeData.catalog)
    override val setupProgress = flowOf(SetupProgress(true, true, BackfillProgress.NotStarted))
    override val onboardingDone = flowOf(true)
    override fun startFirstLaunchSync() = Unit
    override fun startBackfill(again: Boolean) = Unit
    override fun syncNow() = Unit
    override suspend fun completeOnboarding() = Unit
    var retries = 0
    /** Reported instead of [outcome] when set. */
    var refusal: ConsentRetry? = null
    var sentText: String? = null
    override suspend fun retryWithConsent(id: RawSmsId, previewedText: String): ConsentRetry {
        retries++
        sentText = previewedText
        return refusal ?: ConsentRetry.Ran(outcome)
    }
}

private object NoLlm : OnDeviceLlm {
    override suspend fun availability() = LlmAvailability.UNAVAILABLE
    override suspend fun extract(canonicalText: String, hint: EventType?): LlmExtraction? = null
}

@OptIn(ExperimentalCoroutinesApi::class)
class RepositoryUiSourceTest {
    private val pv = ParserVersion(1, 120)
    private fun src(n: Int) = EventSource.Sms(RawSmsId("%064x".format(n)), pv)
    private fun at(s: String) = Instant.parse(s)
    private val clock = Clock.fixed(FakeData.NOW, ZoneOffset.UTC)

    private var dedupeCalls = 0
    private val countingDedup = UpiDeduplicator { e, i -> dedupeCalls++; DefaultUpiDeduplicator().dedupe(e, i) }
    private var lastStatementDays: Map<InstrumentId, Int>? = null
    private var lastAsOf: LocalDate? = null
    private var evaluations = 0
    private val recordingEngine = BenefitsEngine { c, i, days, e, asOf ->
        evaluations++; lastStatementDays = days; lastAsOf = asOf
        DefaultBenefitsEngine().evaluate(c, i, days, e, asOf)
    }

    private fun source(
        store: UiStore,
        hooks: UiHooks,
        scope: CoroutineScope,
        today: Flow<LocalDate> = flowOf(FakeData.TODAY),
        merchantCategories: MerchantCategories? = null,
    ) = RepositoryUiSource(
        store = store, hooks = hooks, deduplicator = countingDedup, balanceTracker = DefaultBalanceTracker(),
        cycleEstimator = DefaultBillingCycleEstimator(), benefitsEngine = recordingEngine, templateEngine = DefaultTemplateEngine(),
        scrubber = RuleScrubber(), onDeviceLlm = NoLlm, scope = scope, clock = clock, today = today,
        merchantCategories = merchantCategories,
    )

    /** Three synthetic statement SMS on the 5th: the estimator must find statement day 5. */
    private val statements = listOf(
        StatementGenerated(EventId("sms:st10:0"), FakeData.AURORA, at("2026-10-05T05:00:00Z"), src(21), LocalDate.of(2026, 10, 5), Paise(500_000), Paise(25_000), LocalDate.of(2026, 10, 23)),
        StatementGenerated(EventId("sms:st11:0"), FakeData.AURORA, at("2026-11-05T05:00:00Z"), src(22), LocalDate.of(2026, 11, 5), Paise(600_000), Paise(30_000), LocalDate.of(2026, 11, 23)),
    )

    @Test fun statementSmsProduceABillingCycleThatReachesTheBenefitsEngine() = runTest(UnconfinedTestDispatcher()) {
        val store = FakeUiStore(FakeData.instruments, FakeData.events + statements)
        val s = source(store, FakeHooks(), backgroundScope)
        val cycles = s.billingCycles.first()
        val aurora = cycles.first { it.instrumentId == FakeData.AURORA }
        assertEquals(5, aurora.statementDay)
        assertEquals(BillingCycleMethod.STATEMENT_HISTORY, aurora.method)
        assertEquals(18, aurora.graceDays)
        // Debit cards and accounts get an estimate with method NONE, and are not given a statement day.
        assertEquals(BillingCycleMethod.NONE, cycles.first { it.instrumentId == FakeData.COMPASS }.method)
        assertNotNull(s.entitlements.first())
        assertEquals(5, lastStatementDays!![FakeData.AURORA])
        assertNull(lastStatementDays!![FakeData.COMPASS])
    }

    /** The encrypted database may fail to open: every screen must see that, and "Try again" must read again. */
    @Test fun aStoreFailureReachesEachCollectorAndTheNextOneTriesAgain() = runTest(UnconfinedTestDispatcher()) {
        val uncaught = mutableListOf<Throwable>()
        val scope = CoroutineScope(backgroundScope.coroutineContext + SupervisorJob() + CoroutineExceptionHandler { _, e -> uncaught += e })
        val good = FakeUiStore(FakeData.instruments, FakeData.events)
        var broken = true
        val store = object : UiStore by good {
            override fun observeInstruments() = flow { if (broken) error("cannot open"); emitAll(good.observeInstruments()) }
        }
        val s = source(store, FakeHooks(), scope)
        val seen = mutableListOf<String>()
        val first = launch { s.instruments.catch { seen += "instruments" }.collect {} }
        val second = launch { s.entitlements.catch { seen += "entitlements" }.collect {} }
        first.join()
        second.join()
        assertEquals(listOf("entitlements", "instruments"), seen.sorted())
        assertTrue(runCatching { s.events.first() }.isFailure)

        broken = false
        assertEquals(FakeData.instruments, s.instruments.first())
        assertNotNull(s.entitlements.first())
        assertEquals(FakeData.instruments.size, s.instruments.first().size)
        assertTrue("nothing escaped into the app's scope: $uncaught", uncaught.isEmpty())
    }

    @Test fun addingACardByHandCreatesItOnceAndNamesOneAlreadySeen() = runTest(UnconfinedTestDispatcher()) {
        val store = FakeUiStore(FakeData.instruments, FakeData.events)
        val s = source(store, FakeHooks(), backgroundScope)
        val first = s.addCard("lsb-harbor-credit", "1234")
        val added = store.instruments.value.single { it.last4 == "1234" }
        assertEquals(AddCardResult.Added(added.id), first)
        assertEquals("lsb-harbor-credit", added.productId)
        assertEquals("lsb", added.issuerId)
        assertEquals(AddCardResult.AlreadyAdded(added), s.addCard("lsb-harbor-credit", "1234"))
        // The card an SMS already found is named, not doubled.
        assertEquals(AddCardResult.Added(FakeData.NEW_CARD), s.addCard("nwb-pulse-upi-credit", "9087"))
        assertEquals("nwb-pulse-upi-credit", store.instruments.value.single { it.last4 == "9087" }.productId)
        assertEquals(FakeData.instruments.size + 1, store.instruments.value.size)
    }

    @Test fun addingACardWithTheDigitsOfAnotherReturnsTheOneThatIsThere() = runTest(UnconfinedTestDispatcher()) {
        val store = FakeUiStore(FakeData.instruments, FakeData.events)
        val s = source(store, FakeHooks(), backgroundScope)
        // Aurora 4401 is in the list; the user picks another card of the same bank with the same digits.
        val result = s.addCard("nwb-pulse-upi-credit", "4401") as AddCardResult.AlreadyAdded
        assertEquals(FakeData.AURORA, result.card.id)
        assertEquals("nwb-aurora-credit", result.card.productId)
        assertEquals("nothing is overwritten", "nwb-aurora-credit", store.instruments.value.single { it.id == FakeData.AURORA }.productId)
    }

    @Test fun addingACardNeedsExactlyFourDigits() = runTest(UnconfinedTestDispatcher()) {
        val store = FakeUiStore(FakeData.instruments, FakeData.events)
        val s = source(store, FakeHooks(), backgroundScope)
        for (bad in listOf("", "123", "12345", "12a4", " 123", "१२३४")) {
            val thrown = runCatching { s.addCard("lsb-harbor-credit", bad) }.exceptionOrNull()
            assertTrue("'$bad' must be refused", thrown is IllegalArgumentException)
        }
        assertEquals(FakeData.instruments, store.instruments.value)
    }

    @Test fun overrideChangesTheCycleWithoutAnyCacheWrite() = runTest(UnconfinedTestDispatcher()) {
        val store = FakeUiStore(FakeData.instruments, FakeData.events)
        val s = source(store, FakeHooks(), backgroundScope)
        val seen = mutableListOf<List<BillingCycleEstimate>>()
        backgroundScope.launch { s.billingCycles.collect { seen += it } }
        assertNull(seen.last().first { it.instrumentId == FakeData.NEW_CARD }.statementDay)
        s.setStatementDayOverride(FakeData.NEW_CARD, 20)
        val c = seen.last().first { it.instrumentId == FakeData.NEW_CARD }
        assertEquals(20, c.statementDay)
        assertEquals(BillingCycleMethod.USER_OVERRIDE, c.method)
    }

    @Test fun derivedFlowsShareOneDedupPerLedgerChange() = runTest(UnconfinedTestDispatcher()) {
        val store = FakeUiStore(FakeData.instruments, FakeData.events)
        val s = source(store, FakeHooks(), backgroundScope)
        backgroundScope.launch { s.events.collect {} }
        backgroundScope.launch { s.balances.collect {} }
        backgroundScope.launch { s.entitlements.collect {} }
        backgroundScope.launch { s.billingCycles.collect {} }
        assertEquals(1, dedupeCalls)
        val evalsBefore = evaluations
        s.logBenefitUse(FakeData.AURORA, BenefitType.DOMESTIC_AIRPORT_LOUNGE, FakeData.NOW)
        assertEquals(2, dedupeCalls)
        assertTrue(evaluations > evalsBefore)
    }

    @Test fun entitlementsMoveToTheNewDateAtMidnight() = runTest(UnconfinedTestDispatcher()) {
        val today = MutableStateFlow(FakeData.TODAY)
        val s = source(FakeUiStore(FakeData.instruments, FakeData.events), FakeHooks(), backgroundScope, today)
        val seen = mutableListOf<EntitlementState?>()
        backgroundScope.launch { s.entitlements.collect { seen += it } }
        assertEquals(FakeData.TODAY, seen.last()!!.asOf)
        today.value = LocalDate.of(2027, 1, 1)
        assertEquals(LocalDate.of(2027, 1, 1), seen.last()!!.asOf)
        assertEquals(LocalDate.of(2027, 1, 1), lastAsOf)
    }

    @Test fun indiaDatesStartWithTodayInIndia() = runTest {
        // 2026-12-23T20:00Z is already 24 Dec in India.
        val d = RepositoryUiSource.indiaDates(Clock.fixed(at("2026-12-23T20:00:00Z"), ZoneOffset.UTC)).first()
        assertEquals(LocalDate.of(2026, 12, 24), d)
    }

    @Test fun removedUpiDuplicatesStillCarryTheirBalanceReading() = runTest(UnconfinedTestDispatcher()) {
        // One synthetic UPI payment from a savings account seen on the card and on the account, same ref and amount.
        val onCard = Spend(EventId("sms:x1:0"), FakeData.HARBOR, at("2026-12-22T10:00:00Z"), src(31), Paise(77_700), Rail.UPI,
            "TEST MERCHANT", "test merchant", null, "611100000001", null)
        val onAccount = Spend(EventId("sms:x2:0"), FakeData.SAVINGS, at("2026-12-22T10:00:05Z"), src(32), Paise(77_700), Rail.UPI,
            "TEST MERCHANT", "test merchant", null, "611100000001", BalanceReading(BalanceKind.AVAILABLE_BALANCE, Paise(1_234_500)))
        val s = source(FakeUiStore(FakeData.instruments, listOf(onCard, onAccount)), FakeHooks(), backgroundScope)
        assertEquals(listOf(onCard.id), s.events.first().map { it.id })
        val savings = s.balances.first().single { it.anchor.instrumentId == FakeData.SAVINGS }
        assertEquals(Paise(1_234_500), savings.amount)
    }

    @Test fun aPaymentAlsoSeenOnAHiddenCardStillCountsOnce() = runTest(UnconfinedTestDispatcher()) {
        val onCard = Spend(EventId("sms:x1:0"), FakeData.HARBOR, at("2026-12-22T10:00:00Z"), src(31), Paise(77_700), Rail.UPI,
            "TEST MERCHANT", "test merchant", null, "611100000001", null)
        val onAccount = Spend(EventId("sms:x2:0"), FakeData.SAVINGS, at("2026-12-22T10:00:05Z"), src(32), Paise(77_700), Rail.UPI,
            "TEST MERCHANT", "test merchant", null, "611100000001", null)
        val store = FakeUiStore(FakeData.instruments, listOf(onCard, onAccount))
        val s = source(store, FakeHooks(), backgroundScope)
        s.archiveInstrument(FakeData.HARBOR, true)
        val counted = Ledger.counted(s.events.first(), s.instruments.first())
        assertEquals(listOf(onAccount.id), counted.map { it.id })
    }

    @Test fun reviewQueueJoinsOpenItemsWithTheirMessages() = runTest(UnconfinedTestDispatcher()) {
        val a = RawSmsId("r-a")
        val gone = RawSmsId("r-gone")
        val sms = RawSms(a, "AD-NWBANK-S", "NWBANK", at("2026-12-22T08:00:00Z"), "Txn of INR 10.00 on NWB card XX0000 at TEST SHOP",
            ParseStatus.IN_REVIEW, null, null, null, null)
        val items = listOf(
            ReviewItem(a, ReviewReason.AWAITING_UPLOAD_CONSENT, EventType.SPEND, at("2026-12-22T08:00:00Z"), 0, null, null),
            ReviewItem(gone, ReviewReason.INSTRUMENT_UNKNOWN, null, at("2026-12-21T08:00:00Z"), 1, null, null),
        )
        val s = source(FakeUiStore(FakeData.instruments, emptyList(), items, listOf(sms)), FakeHooks(), backgroundScope)
        val q = s.reviewQueue.first()
        assertEquals(listOf(a), q.map { it.item.rawSmsId })
        assertEquals(sms, q.single().sms)
        // The preview is the scrubbed canonical text: the card digits do not survive.
        val preview = s.scrubPreview(a)!!
        assertTrue(!preview.scrubbedText.contains("0000"))
        assertNull(s.scrubPreview(gone))
    }

    @Test fun declineChangesOnlyTheReasonAndDismissUsesTheClock() = runTest(UnconfinedTestDispatcher()) {
        val store = FakeUiStore(FakeData.instruments, emptyList())
        val s = source(store, FakeHooks(), backgroundScope)
        s.declineUpload(RawSmsId("r1"))
        s.dismissReview(RawSmsId("r2"))
        assertEquals(listOf("reason r1 UPLOAD_DECLINED", "dismiss r2 ${FakeData.NOW}"), store.writes)
    }

    @Test fun approveReportsWhatThePipelineDid() = runTest(UnconfinedTestDispatcher()) {
        val hooks = FakeHooks()
        val id = RawSmsId("r1")
        val sms = RawSms(id, "AD-NWBANK-S", "NWBANK", at("2026-12-22T08:00:00Z"), "Txn of INR 10.00 on NWB card XX0000 at TEST SHOP",
            ParseStatus.IN_REVIEW, null, null, null, null)
        val s = source(FakeUiStore(FakeData.instruments, emptyList(), emptyList(), listOf(sms)), hooks, backgroundScope)
        val shown = s.scrubPreview(id)!!.scrubbedText
        fun queued(r: ReviewReason) = ParseOutcome.Queued(id, ReviewItem(id, r, null, FakeData.NOW, 1, null, null))
        hooks.outcome = ParseOutcome.Parsed(id, ParsedBy.BACKEND_TEMPLATE, "t1", emptyList())
        assertEquals(UploadResult.PARSED, s.approveUpload(id, shown))
        // Read without a new template: nothing was sent or learned, and the result says so.
        hooks.outcome = ParseOutcome.Parsed(id, ParsedBy.ON_DEVICE_LLM, null, emptyList())
        assertEquals(UploadResult.PARSED_ON_PHONE, s.approveUpload(id, shown))
        hooks.outcome = ParseOutcome.Parsed(id, ParsedBy.TEMPLATE, "t1", emptyList())
        assertEquals(UploadResult.PARSED_ON_PHONE, s.approveUpload(id, shown))
        hooks.outcome = queued(ReviewReason.TEMPLATE_TEST_FAILED)
        assertEquals(UploadResult.STILL_QUEUED, s.approveUpload(id, shown))
        hooks.outcome = queued(ReviewReason.BACKEND_UNAVAILABLE)
        assertEquals(UploadResult.BACKEND_UNAVAILABLE, s.approveUpload(id, shown))
        hooks.outcome = ParseOutcome.Ignored(IgnoreReason.entries.first())
        assertEquals(UploadResult.NOT_PROCESSED, s.approveUpload(id, shown))
        hooks.outcome = null
        assertEquals(UploadResult.NOT_PROCESSED, s.approveUpload(id, shown))
        // Skipped or read elsewhere while the approved send ran: the copy may have gone, so "nothing to send" is wrong.
        hooks.outcome = ParseOutcome.Ignored(IgnoreReason.ALREADY_STORED)
        assertEquals(UploadResult.SETTLED_MEANWHILE, s.approveUpload(id, shown))
        // Refused on the way down: nothing went out.
        hooks.refusal = ConsentRetry.Busy
        assertEquals(UploadResult.BUSY, s.approveUpload(id, shown))
        hooks.refusal = ConsentRetry.Changed
        assertEquals(UploadResult.CHANGED, s.approveUpload(id, shown))
    }

    /** Only the text the user was shown may go: any other one is refused before the pipeline is asked. */
    @Test fun approvalCoversOnlyTheTextThatWasShown() = runTest(UnconfinedTestDispatcher()) {
        val id = RawSmsId("r-a")
        val sms = RawSms(id, "AD-NWBANK-S", "NWBANK", at("2026-12-22T08:00:00Z"), "Txn of INR 10.00 on NWB card XX0000 at TEST SHOP",
            ParseStatus.IN_REVIEW, null, null, null, null)
        val hooks = FakeHooks(ParseOutcome.Parsed(id, ParsedBy.BACKEND_TEMPLATE, "t1", emptyList()))
        val s = source(FakeUiStore(FakeData.instruments, emptyList(), emptyList(), listOf(sms)), hooks, backgroundScope)
        val shown = s.scrubPreview(id)!!.scrubbedText
        assertEquals(UploadResult.CHANGED, s.approveUpload(id, "$shown more"))
        assertEquals(UploadResult.NOT_PROCESSED, s.approveUpload(RawSmsId("gone"), shown))
        assertEquals(0, hooks.retries)
        assertEquals(UploadResult.PARSED, s.approveUpload(id, shown))
        assertEquals(1, hooks.retries)
        assertEquals("the approval carries the text that was shown", shown, hooks.sentText)
    }

    @Test fun statementDaysPreferOverrideAndSkipMethodNone() {
        val cycles = FakeData.cycles + BillingCycleEstimate(FakeData.COMPASS, null, BillingCycleMethod.NONE, 0.0, 0, 0, null, null, null)
        val instruments = FakeData.instruments.map { if (it.id == FakeData.HARBOR) it.copy(statementDayOverride = 28) else it }
        assertEquals(mapOf(FakeData.AURORA to 5, FakeData.HARBOR to 28), RepositoryUiSource.statementDays(instruments, cycles))
    }

    @Test fun manualUseIsAManualBenefitUsageEvent() {
        val e = RepositoryUiSource.manualUse(FakeData.AURORA, BenefitType.RAILWAY_LOUNGE, FakeData.NOW, "u-1")
        assertEquals("manual:u-1", e.id.value)
        val ev = e.event as BenefitUsageLogged
        assertEquals(e.id, ev.id)
        assertEquals(EventSource.Manual, ev.source)
        assertEquals(1, ev.count)
        assertEquals(FakeData.NOW, ev.occurredAt)
        assertEquals(BenefitType.RAILWAY_LOUNGE, ev.benefitType)
    }

    // ---------------------------------------------------------------- merchant categories (P1)

    private class RecordingCategories : MerchantCategories {
        val calls = mutableListOf<Pair<String, String?>>()
        override suspend fun setCategory(merchantKey: String, category: String?): Int {
            require(category == null || category in setOf("dining", "groceries", "travel")) { "unknown category" }
            calls += merchantKey to category
            return 1
        }
    }

    @Test fun spendCategoriesAreTheInstalledCatalogs() = runTest(UnconfinedTestDispatcher()) {
        val hooks = FakeHooks()
        val s = source(FakeUiStore(FakeData.instruments, FakeData.events), hooks, backgroundScope)
        assertEquals(listOf("dining", "groceries", "travel"), s.spendCategories.first().map { it.id })
        hooks.catalog.value = null
        assertEquals(emptyList<String>(), s.spendCategories.first().map { it.id })
    }

    @Test fun settingATransactionsCategoryCorrectsItsMerchant() = runTest(UnconfinedTestDispatcher()) {
        val categories = RecordingCategories()
        val s = source(FakeUiStore(FakeData.instruments, FakeData.events), FakeHooks(), backgroundScope, merchantCategories = categories)

        assertTrue(s.setMerchantCategory(EventId("sms:a2:0"), "dining"))
        assertTrue(s.setMerchantCategory(EventId("sms:a3:0"), null))
        assertEquals(listOf("acme store" to "dining", "acme store" to null), categories.calls)

        // Not a transaction with a merchant, or not there: nothing is stored.
        assertFalse(s.setMerchantCategory(EventId("sms:a4:0"), "dining"))
        assertFalse(s.setMerchantCategory(EventId("sms:none:0"), "dining"))
        assertEquals(2, categories.calls.size)

        try {
            s.setMerchantCategory(EventId("sms:a2:0"), "not-a-category")
            fail("unknown category accepted")
        } catch (expected: IllegalArgumentException) {
        }
    }

    @Test fun theFakeSourceRecategorisesEveryTransactionOfTheMerchant() = runTest(UnconfinedTestDispatcher()) {
        val fake = FakeUiSource()
        assertEquals(listOf("dining", "groceries", "travel"), fake.spendCategories.first().map { it.id })
        assertTrue(fake.setMerchantCategory(EventId("sms:a2:0"), "dining"))
        val acme = fake.events.value.filter { (it as? Spend)?.merchantKey == "acme store" || (it as? Refund)?.merchantKey == "acme store" }
        assertEquals(2, acme.size)
        assertTrue(acme.all { (it as? Spend)?.category ?: (it as Refund).category == "dining" })
        assertEquals("category sms:a2:0 dining", fake.actions.last())
        assertFalse(fake.setMerchantCategory(EventId("sms:a4:0"), "dining"))
        try {
            fake.setMerchantCategory(EventId("sms:a2:0"), "not-a-category")
            fail("unknown category accepted")
        } catch (expected: IllegalArgumentException) {
        }
    }
}
