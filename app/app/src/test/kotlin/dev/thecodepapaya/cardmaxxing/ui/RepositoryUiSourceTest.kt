package dev.thecodepapaya.cardmaxxing.ui

import dev.thecodepapaya.cardmaxxing.core.model.Abroad
import dev.thecodepapaya.cardmaxxing.ui.source.MergeNotAgreed
import androidx.room3.useReaderConnection
import dev.thecodepapaya.cardmaxxing.ui.preview.FakeData
import dev.thecodepapaya.cardmaxxing.ui.preview.FakeUiSource
import dev.thecodepapaya.cardmaxxing.data.DataModule
import dev.thecodepapaya.cardmaxxing.data.TestDatabase
import dev.thecodepapaya.cardmaxxing.data.repository.RekeyResult
import dev.thecodepapaya.cardmaxxing.ui.source.AddCardResult
import dev.thecodepapaya.cardmaxxing.ui.source.AddCardSpec
import dev.thecodepapaya.cardmaxxing.ui.source.CardDetails
import dev.thecodepapaya.cardmaxxing.ui.source.CardEvidence
import dev.thecodepapaya.cardmaxxing.ui.source.instrumentKind
import dev.thecodepapaya.cardmaxxing.core.domain.SameCard
import dev.thecodepapaya.cardmaxxing.ui.source.RepositoryUiStore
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
import dev.thecodepapaya.cardmaxxing.core.domain.CardReporter
import dev.thecodepapaya.cardmaxxing.core.domain.DefaultBalanceTracker
import dev.thecodepapaya.cardmaxxing.core.domain.DefaultBillingCycleEstimator
import dev.thecodepapaya.cardmaxxing.core.domain.DefaultCrossSenderDeduplicator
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
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentKind
import dev.thecodepapaya.cardmaxxing.core.model.IssuerKeys
import dev.thecodepapaya.cardmaxxing.core.model.ManualEntry
import dev.thecodepapaya.cardmaxxing.core.model.OwnTransfer
import dev.thecodepapaya.cardmaxxing.core.model.Paise
import dev.thecodepapaya.cardmaxxing.core.model.ParseStatus
import dev.thecodepapaya.cardmaxxing.core.model.ParsedBy
import dev.thecodepapaya.cardmaxxing.core.model.ParserVersion
import dev.thecodepapaya.cardmaxxing.core.model.PaymentReceived
import dev.thecodepapaya.cardmaxxing.core.model.PaymentStep
import dev.thecodepapaya.cardmaxxing.core.model.Rail
import dev.thecodepapaya.cardmaxxing.core.model.RawSms
import dev.thecodepapaya.cardmaxxing.core.model.RawSmsId
import dev.thecodepapaya.cardmaxxing.core.model.ReviewItem
import dev.thecodepapaya.cardmaxxing.core.model.ReviewReason
import dev.thecodepapaya.cardmaxxing.core.model.UnprovenAccount
import dev.thecodepapaya.cardmaxxing.core.model.Refund
import dev.thecodepapaya.cardmaxxing.core.model.Spend
import dev.thecodepapaya.cardmaxxing.core.model.StatementGenerated
import dev.thecodepapaya.cardmaxxing.core.model.catalog.Issuer
import dev.thecodepapaya.cardmaxxing.core.model.catalog.Network
import dev.thecodepapaya.cardmaxxing.core.model.catalog.Sender
import dev.thecodepapaya.cardmaxxing.core.model.catalog.SenderKind
import dev.thecodepapaya.cardmaxxing.core.parsing.detect.BankSenderList
import dev.thecodepapaya.cardmaxxing.core.parsing.scrub.RuleScrubber
import dev.thecodepapaya.cardmaxxing.core.parsing.template.DefaultTemplateEngine
import dev.thecodepapaya.cardmaxxing.core.ports.BenefitsEngine
import dev.thecodepapaya.cardmaxxing.core.ports.IgnoreReason
import dev.thecodepapaya.cardmaxxing.core.ports.LlmAvailability
import dev.thecodepapaya.cardmaxxing.core.ports.LlmExtraction
import dev.thecodepapaya.cardmaxxing.core.ports.OnDeviceLlm
import dev.thecodepapaya.cardmaxxing.core.ports.ParseOutcome
import dev.thecodepapaya.cardmaxxing.core.ports.UpiDeduplicator
import dev.thecodepapaya.cardmaxxing.pack.TestPacks
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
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
import kotlinx.coroutines.withTimeout
import org.junit.After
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
    override suspend fun instruments() = instruments.value
    override suspend fun updateInstrument(id: InstrumentId, change: (Instrument) -> Instrument): Instrument? {
        val changed = instrument(id)?.let(change) ?: return null
        saveInstrument(changed)
        return changed
    }
    override suspend fun setProduct(id: InstrumentId, productId: String?) {
        instruments.update { l -> l.map { if (it.id == id) it.copy(productId = productId, unlisted = it.unlisted && productId == null) else it } }
    }
    /** In place only; merging is tested on the real database ([RepositoryUiSourceCardsTest]). */
    override suspend fun rekey(id: InstrumentId, issuerKey: String, remember: Boolean, cardKind: InstrumentKind?): RekeyResult {
        updateInstrument(id) { it.copy(issuerId = issuerKey) } ?: return RekeyResult.NotFound
        return RekeyResult.Rekeyed(id)
    }
    override suspend fun <T> transaction(block: suspend () -> T): T = block()
    override suspend fun setArchived(id: InstrumentId, archived: Boolean) {
        instruments.update { l -> l.map { if (it.id == id) it.copy(archived = archived) else it } }
    }
    override fun observeEvents(): Flow<List<Event>> = events
    override suspend fun saveManual(entry: ManualEntry) { writes += "manual ${entry.id.value}"; events.update { it + entry.event } }
    override suspend fun deleteManual(id: EventId) { writes += "unmark ${id.value}"; events.update { all -> all.filterNot { it.id == id } } }
    var takesRupees = true
    override suspend fun setRupees(id: EventId, amount: Paise?, at: Instant): Boolean {
        writes += "rupees ${id.value} ${amount?.value} $at"
        return takesRupees
    }
    val said = MutableStateFlow(emptySet<EventId>())
    override fun observeSaidSpends(): Flow<Set<EventId>> = said
    override suspend fun setSaidSpend(id: EventId, said: Boolean, at: Instant): Boolean {
        this.said.update { if (said) it + id else it - id }
        return events.value.any { it.id == id }
    }
    override fun observeOpenReview(): Flow<List<ReviewItem>> = review
    val answers = MutableStateFlow(emptyMap<UnprovenAccount, Boolean>())
    override fun observeAccountAnswers(): Flow<Map<UnprovenAccount, Boolean>> = answers
    override suspend fun reviewItem(id: RawSmsId) = review.value.firstOrNull { it.rawSmsId == id }
    override suspend fun rawSms(id: RawSmsId) = sms.firstOrNull { it.id == id }
    override suspend fun rawSms(ids: List<RawSmsId>) = sms.filter { it.id in ids }
    override suspend fun setReviewReason(id: RawSmsId, reason: ReviewReason) { writes += "reason ${id.value} $reason" }
    override suspend fun dismiss(id: RawSmsId, at: Instant) { writes += "dismiss ${id.value} $at" }
    override fun observeLastDailySyncAt(): Flow<Instant?> = flowOf(null)
    override suspend fun templateCount() = 3
    override fun packVersion() = 42L
    override fun packCreatedAt(): Instant = Instant.EPOCH
}

private class FakeHooks(var outcome: ParseOutcome? = null) : UiHooks {
    override val catalog = MutableStateFlow(FakeData.catalog)
    override val lounges = MutableStateFlow(FakeData.lounges)
    override val setupProgress = flowOf(SetupProgress(BackfillProgress.NotStarted))
    override val onboardingDone = flowOf(true)
    override fun startFirstLaunchSync() = Unit
    override fun startBackfill(again: Boolean) = Unit
    override fun syncNow() = Unit
    override suspend fun completeOnboarding() = Unit
    var refreshes = 0
    override suspend fun refreshDerivedViews() { refreshes++ }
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
        merchantCategories = merchantCategories, crossSenderDeduplicator = DefaultCrossSenderDeduplicator(),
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

    @Test fun aTypedRupeeAmountIsStoredAndTheStoredViewsFollow() = runTest(UnconfinedTestDispatcher()) {
        val store = FakeUiStore(FakeData.instruments, FakeData.events)
        val hooks = FakeHooks()
        val s = source(store, hooks, backgroundScope)
        assertTrue(s.setRupeeAmount(EventId("sms:x:0"), Paise(210_455)))
        assertEquals(listOf("rupees sms:x:0 210455 ${FakeData.NOW}"), store.writes)
        assertEquals(1, hooks.refreshes)
        store.takesRupees = false
        assertEquals("the bank has said it", false, s.setRupeeAmount(EventId("sms:x:0"), null))
        assertEquals(1, hooks.refreshes)
        assertTrue(runCatching { s.setRupeeAmount(EventId("sms:x:0"), Paise(0)) }.isFailure)
        assertEquals(2, store.writes.size)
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
        s.logBenefitUse(FakeData.AURORA, "nwb-aurora-credit.dom-lounge", BenefitType.DOMESTIC_AIRPORT_LOUNGE, FakeData.NOW)
        assertEquals(2, dedupeCalls)
        assertTrue(evaluations > evalsBefore)
    }

    @Test fun aMarkedUseCanBeTakenBack() = runTest(UnconfinedTestDispatcher()) {
        val store = FakeUiStore(FakeData.instruments, FakeData.events)
        val s = source(store, FakeHooks(), backgroundScope)
        val use = s.logBenefitUse(FakeData.AURORA, "nwb-aurora-credit.dom-lounge", BenefitType.DOMESTIC_AIRPORT_LOUNGE, FakeData.NOW)
        assertEquals(use, store.events.value.last().id)
        s.removeBenefitUse(use)
        assertEquals(FakeData.events, store.events.value)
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

    /** 8.2: a card bill paid from an account leaves the account and is in no spend total, unless the user says it was a spend. Hiding the card changes nothing: the messages still say so. */
    @Test fun aCardBillPaidFromAnOwnAccountIsNotSpent() = runTest(UnconfinedTestDispatcher()) {
        val paid = Spend(EventId("sms:t1:0"), FakeData.SAVINGS, at("2026-12-22T10:00:00Z"), src(31), Paise(77_700), Rail.UPI, "TEST BILLS", "test bills", null, "611100000001", null)
        val got = PaymentReceived(EventId("sms:t2:0"), FakeData.HARBOR, at("2026-12-22T10:00:05Z"), src(32), Paise(77_700), Rail.OTHER, null, step = PaymentStep.RECEIVED)
        val sms = listOf(message(31, "AD-MRBANK-S", "MRBANK", "2026-12-22T10:00:00Z"), message(32, "AD-LSBANK-S", "LSBANK", "2026-12-22T10:00:05Z"))
        val s = source(FakeUiStore(FakeData.instruments, listOf(paid, got), sms = sms), FakeHooks(), backgroundScope)
        suspend fun spent() = Ledger.totals(s.events.first(), null, Ledger.month(LocalDate.of(2026, 12, 23)), LocalDate.of(2026, 12, 23)).net
        assertEquals(FakeData.HARBOR, s.events.first().filterIsInstance<OwnTransfer>().single().to)
        assertEquals(Paise.ZERO, spent())
        // The user's word comes before the match, and can be taken back.
        assertTrue(s.setSaidSpend(paid.id, true))
        assertEquals(paid.copy(saidNotTo = FakeData.HARBOR), s.events.first().single { it.id == paid.id })
        assertEquals(Paise(77_700), spent())
        assertTrue(s.setSaidSpend(paid.id, false))
        assertEquals(Paise.ZERO, spent())
        assertFalse(s.setSaidSpend(EventId("sms:none:0"), true))
        s.archiveInstrument(FakeData.HARBOR, true)
        assertEquals(FakeData.HARBOR, s.events.first().filterIsInstance<OwnTransfer>().single().to)
        assertEquals(Paise.ZERO, spent())
        assertTrue(s.setSaidSpend(paid.id, true))
        assertEquals(Paise(77_700), spent())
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

    private fun message(n: Int, header: String, key: String, receivedAt: String) = RawSms(
        RawSmsId("%064x".format(n)), header, key, at(receivedAt), "synthetic", ParseStatus.PARSED, ParsedBy.STRUCTURAL, null, pv, null,
    )

    private fun spendFrom(n: Int, on: InstrumentId, occurredAt: String, amount: Long = 45_000, balance: BalanceReading? = null) =
        Spend(EventId("sms:c$n:0"), on, at(occurredAt), src(n), Paise(amount), Rail.CARD, "ACME STORE", "acme store", null, null, balance)

    private fun hooksListing(vararg senderKeys: String) = FakeHooks().apply {
        catalog.value = FakeData.catalog.copy(senders = senderKeys.map { Sender(it, "nwb", SenderKind.TRANSACTIONAL) })
    }

    /** 8.7: on a listed bank's card a shop's own message counts for nothing, whatever limit it states, and the page says so. */
    @Test fun aSecondSenderAddsNothingToAListedBanksCard() = runTest(UnconfinedTestDispatcher()) {
        val bank = spendFrom(41, FakeData.AURORA, "2026-12-22T10:00:00Z")
        val shop = spendFrom(42, FakeData.AURORA, "2026-12-22T10:00:00Z", balance = BalanceReading(BalanceKind.AVAILABLE_CREDIT_LIMIT, Paise(9_000_000)))
        val sms = listOf(
            message(41, "AD-NWBANK-S", "NWBANK", "2026-12-22T10:03:00Z"),
            message(42, "VM-ZZTEST-T", "ZZTEST", "2026-12-22T10:00:30Z"),
        )
        // The shop's message came first, but the listed bank's is the one kept.
        val s = source(FakeUiStore(FakeData.instruments, listOf(shop, bank), sms = sms), hooksListing("NWBANK"), backgroundScope)
        assertEquals(listOf(bank.id), s.events.first().map { it.id })
        assertTrue(s.balances.first().none { it.anchor.instrumentId == FakeData.AURORA })
        val told = listOf(CardReporter("NWBANK", listed = true, counts = true, messages = 1), CardReporter("ZZTEST", listed = false, counts = false, messages = 1))
        assertEquals(mapOf(FakeData.AURORA to told), s.cardReporters.first())
        // There is nothing for the user to choose on such a card.
        s.setSenderCounted(FakeData.AURORA, "ZZTEST", true)
        assertEquals(mapOf(FakeData.AURORA to told), s.cardReporters.first())
    }

    /** On a card no listed bank reports, the user says which other senders are the bank's; the last one cannot be taken away. */
    @Test fun theUserSaysWhoElseCounts() = runTest(UnconfinedTestDispatcher()) {
        val first = spendFrom(41, FakeData.AURORA, "2026-12-22T10:00:00Z")
        val second = spendFrom(42, FakeData.AURORA, "2026-12-23T10:00:00Z", amount = 9_900)
        val sms = listOf(message(41, "AD-TDWTRB-S", "TDWTRB", "2026-12-22T10:00:00Z"), message(42, "AD-TDWALT-S", "TDWALT", "2026-12-23T10:00:00Z"))
        val store = FakeUiStore(FakeData.instruments, listOf(first, second), sms = sms)
        val hooks = hooksListing()
        val s = source(store, hooks, backgroundScope)
        suspend fun counted() = s.events.first().map { it.id }
        assertEquals(listOf(first.id), counted())

        s.setSenderCounted(FakeData.AURORA, "TDWALT", true)
        assertEquals(listOf(first.id, second.id), counted())
        assertEquals("what is stored is worked out again", 1, hooks.refreshes)
        s.setSenderCounted(FakeData.AURORA, "TDWTRB", false)
        assertEquals(listOf(second.id), counted())
        s.setSenderCounted(FakeData.AURORA, "TDWALT", false)
        s.setSenderCounted(FakeData.AURORA, "NOBODY", true)
        assertEquals(listOf(second.id), counted())
        assertEquals(listOf("TDWALT"), store.instrument(FakeData.AURORA)!!.countedSenders)
    }

    /** Two taps in a row: the second starts from what the first stored, not from what the screens were last told. */
    @Test fun choicesMadeBeforeTheScreensHearOfTheLastOneAreAllKept() = runTest(UnconfinedTestDispatcher()) {
        val keys = listOf("TDWTRB", "TDWALT", "TDWNEW")
        val events = keys.indices.map { spendFrom(41 + it, FakeData.AURORA, "2026-12-2${2 + it}T10:00:00Z") }
        val sms = keys.mapIndexed { n, key -> message(41 + n, "AD-$key-S", key, "2026-12-2${2 + n}T10:00:00Z") }
        val base = FakeUiStore(FakeData.instruments, events, sms = sms)
        // The database tells a running flow about a write a moment later; here, not before the test ends.
        val late = object : UiStore by base {
            override fun observeInstruments(): Flow<List<Instrument>> = MutableStateFlow(FakeData.instruments)
        }
        val s = source(late, hooksListing(), backgroundScope)
        suspend fun stored() = base.instrument(FakeData.AURORA)!!.countedSenders

        s.setSenderCounted(FakeData.AURORA, "TDWALT", true)
        s.setSenderCounted(FakeData.AURORA, "TDWNEW", true)
        assertEquals(keys, stored())
        s.setSenderCounted(FakeData.AURORA, "TDWTRB", false)
        s.setSenderCounted(FakeData.AURORA, "TDWALT", false)
        assertEquals(listOf("TDWNEW"), stored())
        s.setSenderCounted(FakeData.AURORA, "TDWNEW", false)
        assertEquals("one always stays", listOf("TDWNEW"), stored())
    }

    /** N11: a list that no longer names a sender does not take what it reported out of the totals. */
    @Test fun aSenderALaterListDropsStillCounts() = runTest(UnconfinedTestDispatcher()) {
        val a = spendFrom(41, FakeData.AURORA, "2026-12-22T10:00:00Z")
        val b = spendFrom(42, FakeData.AURORA, "2026-12-23T10:00:00Z")
        val sms = listOf(message(41, "AD-NWBANK-S", "NWBANK", "2026-12-22T10:00:00Z"), message(42, "AD-NWBOLD-S", "NWBOLD", "2026-12-23T10:00:00Z"))
        val base = FakeUiStore(FakeData.instruments, listOf(a, b), sms = sms)
        val remembers = object : UiStore by base {
            override fun observeListedSenders(): Flow<Set<String>> = flowOf(setOf("NWBANK", "NWBOLD"))
        }
        assertEquals(listOf(a.id, b.id), source(remembers, hooksListing("NWBANK"), backgroundScope).events.first().map { it.id })
        assertEquals(listOf(a.id), source(base, hooksListing("NWBANK"), backgroundScope).events.first().map { it.id })
    }

    @Test fun twoListedSendersOrMessagesFarApartAreNeverOnePayment() = runTest(UnconfinedTestDispatcher()) {
        val a = spendFrom(41, FakeData.AURORA, "2026-12-22T10:00:00Z")
        val b = spendFrom(42, FakeData.AURORA, "2026-12-22T10:00:00Z")
        val near = listOf(message(41, "AD-NWBANK-S", "NWBANK", "2026-12-22T10:00:00Z"), message(42, "VM-ZZTEST-T", "ZZTEST", "2026-12-22T10:01:00Z"))
        val bothListed = source(FakeUiStore(FakeData.instruments, listOf(a, b), sms = near), hooksListing("NWBANK", "ZZTEST"), backgroundScope)
        assertEquals(listOf(a.id, b.id), bothListed.events.first().map { it.id })

        val far = listOf(message(41, "AD-NWBANK-S", "NWBANK", "2026-12-22T10:00:00Z"), message(42, "VM-ZZTEST-T", "ZZTEST", "2026-12-22T10:10:01Z"))
        // Neither is listed; the user counted both.
        val both = FakeData.instruments.map { if (it.id == FakeData.AURORA) it.copy(countedSenders = listOf("NWBANK", "ZZTEST")) else it }
        val apart = source(FakeUiStore(both, listOf(a, b), sms = far), hooksListing(), backgroundScope)
        assertEquals(listOf(a.id, b.id), apart.events.first().map { it.id })
        // One that never did is nobody's report of this card, however far apart (8.7).
        val shop = source(FakeUiStore(FakeData.instruments, listOf(a, b), sms = far), hooksListing("NWBANK"), backgroundScope)
        assertEquals(listOf(a.id), shop.events.first().map { it.id })

        // One sender repeating itself (two equal purchases) is two payments.
        val same = listOf(message(41, "AD-ZZTEST-S", "ZZTEST", "2026-12-22T10:00:00Z"), message(42, "VM-ZZTEST-T", "ZZTEST", "2026-12-22T10:01:00Z"))
        val repeated = source(FakeUiStore(FakeData.instruments, listOf(a, b), sms = same), FakeHooks(), backgroundScope)
        assertEquals(listOf(a.id, b.id), repeated.events.first().map { it.id })
    }

    /** With an empty list of cards no sender is listed: the earlier of two learned senders' reports is kept. */
    @Test fun withAnEmptyCatalogTheEarlierOfTwoReportsIsKept() = runTest(UnconfinedTestDispatcher()) {
        val a = spendFrom(41, FakeData.AURORA, "2026-12-22T10:00:00Z")
        val b = spendFrom(42, FakeData.AURORA, "2026-12-22T10:00:00Z")
        val sms = listOf(message(41, "AD-TDWTRB-S", "TDWTRB", "2026-12-22T10:02:00Z"), message(42, "VM-ZZTEST-T", "ZZTEST", "2026-12-22T10:01:00Z"))
        val hooks = FakeHooks().apply { catalog.value = TestPacks.noCatalog }
        val s = source(FakeUiStore(FakeData.instruments, listOf(a, b), sms = sms), hooks, backgroundScope)
        assertEquals(listOf(b.id), s.events.first().map { it.id })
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

    /** P105: also what the user answered while the phone had no bank for the sender. */
    @Test fun messagesAboutAnAccountThatIsNotTheUsersLeaveTheQueue() = runTest(UnconfinedTestDispatcher()) {
        val ids = listOf("7314", "2207").associateWith { RawSmsId("r-$it") }
        val at = at("2026-12-22T08:00:00Z")
        val store = FakeUiStore(
            FakeData.instruments, emptyList(),
            ids.map { (ending, id) -> ReviewItem(id, ReviewReason.INSTRUMENT_UNKNOWN, null, at, 1, null, null, UnprovenAccount("nwb", ending)) },
            ids.map { (ending, id) -> RawSms(id, "AD-NWBANK-S", "NWBANK", at, "INR 10.00 credited to A/c XX$ending", ParseStatus.IN_REVIEW, null, null, null, null) },
        )
        val s = source(store, FakeHooks(), backgroundScope)
        suspend fun waiting() = s.reviewQueue.first().map { it.item.account?.ending }
        assertEquals(listOf("7314", "2207"), waiting())
        for (issuer in listOf("nwb", "sender:NWBANK")) {
            store.answers.value = mapOf(UnprovenAccount(issuer, "7314") to false)
            assertEquals(listOf("2207"), waiting())
            assertEquals(listOf(UnprovenAccount(issuer, "7314")), s.notMyAccounts.first())
        }
        store.answers.value = mapOf(UnprovenAccount("nwb", "7314") to true)
        assertEquals(listOf("7314", "2207"), waiting())
        assertEquals(emptyList<UnprovenAccount>(), s.notMyAccounts.first())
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
        val e = RepositoryUiSource.manualUse(FakeData.AURORA, "nwb-aurora-credit.rail-lounge", BenefitType.RAILWAY_LOUNGE, FakeData.NOW, "u-1")
        assertEquals("manual:u-1", e.id.value)
        val ev = e.event as BenefitUsageLogged
        assertEquals(e.id, ev.id)
        assertEquals(EventSource.Manual, ev.source)
        assertEquals(1, ev.count)
        assertEquals(FakeData.NOW, ev.occurredAt)
        assertEquals(BenefitType.RAILWAY_LOUNGE, ev.benefitType)
        assertEquals("nwb-aurora-credit.rail-lounge", ev.ruleSeries)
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
        hooks.catalog.value = TestPacks.noCatalog.copy(spendCategories = emptyList())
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

/**
 * Adding and identifying cards of any bank (P34, P36; phone-data-model.md 8.7, ui-design.md "Add a card", "Which card
 * is this?", "Now listed"), over the real schema so a merge is the real one. Invented banks and senders only.
 */
class RepositoryUiSourceCardsTest {
    private val CARDS = listOf(InstrumentKind.CREDIT_CARD, InstrumentKind.DEBIT_CARD)
    private val db = TestDatabase.open()
    private val data = DataModule(db)
    private val hooks = FakeHooks()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val clock = Clock.fixed(FakeData.NOW, ZoneOffset.UTC)
    private val shipped = BankSenderList.of("tidewater-bank" to ("Tidewater" to listOf("TDWTRB")), "nwb" to ("Northwind" to listOf("NWBANK")))
    private val s = RepositoryUiSource(
        store = RepositoryUiStore(data), hooks = hooks, deduplicator = DefaultUpiDeduplicator(), balanceTracker = DefaultBalanceTracker(),
        cycleEstimator = DefaultBillingCycleEstimator(), benefitsEngine = DefaultBenefitsEngine(), templateEngine = DefaultTemplateEngine(),
        scrubber = RuleScrubber(), onDeviceLlm = NoLlm, scope = scope, clock = clock, today = flowOf(FakeData.TODAY),
        crossSenderDeduplicator = DefaultCrossSenderDeduplicator(),
        bankSenders = { shipped },
    )
    private val pv = ParserVersion(1, 120)
    private val t0 = Instant.parse("2026-12-01T06:00:00Z")
    private val tidewaterSender = IssuerKeys.forSender("TDWTRB")

    @After fun close() {
        scope.cancel()
        db.close()
    }

    private fun run(block: suspend () -> Unit) = runBlocking { block() }

    private suspend fun all() = data.instruments.getAll()

    /**
     * The first value of [flow] that passes [check]. The database tells its observers about a write a moment after the
     * write returns, so a flow read straight after one may still hold the value from before.
     */
    private suspend fun <T> settled(flow: Flow<T>, check: (T) -> Boolean): T = withTimeout(10_000) { flow.first(check) }

    private suspend fun offeredProducts(): List<List<String>> = s.nowListedOffers.first().map { o -> o.products.map { it.id } }
    private suspend fun offersBecome(vararg products: List<String>) =
        settled(s.nowListedOffers) { offers -> offers.map { o -> o.products.map { it.id } } == products.toList() }

    /** A card as a bank message leaves it: found in message "raw-<id>", with one purchase from it; the message itself is stored when [sender] is given. */
    private suspend fun fromMessages(
        id: String, issuer: String, last4: String, kind: InstrumentKind = InstrumentKind.CREDIT_CARD, at: Instant = t0, sender: String? = null,
    ): Instrument {
        if (sender != null) data.rawSms.insertIfAbsent(RawSms(RawSmsId("raw-$id"), "AD-$sender-S", sender, at, "synthetic", ParseStatus.PARSED, ParsedBy.STRUCTURAL, null, pv, at))
        val card = Instrument(InstrumentId(id), kind, issuer, last4, null, null, at, RawSmsId("raw-$id"), null, null, false)
        data.instruments.insert(card)
        data.events.replaceForRawSms(RawSmsId("raw-$id"), listOf(
            Spend(EventId("sms:raw-$id:0"), card.id, at, EventSource.Sms(RawSmsId("raw-$id"), pv), Paise(120_000), Rail.CARD, "ACME STORE", "acme store", null, null, null),
        ))
        return card
    }

    private suspend fun byHand(id: String, issuer: String, last4: String, kind: InstrumentKind = InstrumentKind.CREDIT_CARD, at: Instant = t0): Instrument {
        val card = Instrument(InstrumentId(id), kind, issuer, last4, null, null, at, null, null, null, false)
        data.instruments.insert(card)
        return card
    }

    private fun refused(block: suspend () -> Unit) {
        val thrown = runCatching { runBlocking { block() } }.exceptionOrNull()
        assertTrue("expected IllegalArgumentException, got $thrown", thrown is IllegalArgumentException)
    }

    // ------------------------------------------------------------------ choices made at the same time

    /** On the real database: each choice reads and writes in one transaction, so none made at the same moment is lost. */
    @Test fun choicesMadeAtTheSameTimeAreAllKept() = run {
        hooks.catalog.value = TestPacks.noCatalog
        val card = byHand("c1", "tidewater-bank", "4321")
        val keys = (0 until 12).map { "TDW" + ('A' + it) }
        keys.forEachIndexed { n, key ->
            val id = RawSmsId("%064x".format(n + 1))
            val at = t0.plusSeconds(60L * n)
            data.rawSms.insertIfAbsent(RawSms(id, "AD-$key-S", key, at, "synthetic", ParseStatus.PARSED, ParsedBy.STRUCTURAL, null, pv, null))
            data.events.replaceForRawSms(id, listOf(
                Spend(EventId("sms:${id.value}:0"), card.id, at, EventSource.Sms(id, pv), Paise(10_000), Rail.CARD, "ACME STORE", "acme store", null, null, null),
            ))
        }
        // The screens are listening, as on the phone.
        settled(s.cardReporters) { it[card.id]?.size == keys.size }
        suspend fun together(choices: List<suspend () -> Unit>) =
            withTimeout(30_000) { coroutineScope { choices.forEach { launch(Dispatchers.Default) { it() } } } }

        together(
            keys.drop(1).map { key -> suspend { s.setSenderCounted(card.id, key, true) } } +
                listOf(suspend { s.renameInstrument(card.id, "Travel") }, suspend { s.setDueDayOverride(card.id, 9) }, suspend { s.archiveInstrument(card.id, true) }),
        )
        val stored = data.instruments.get(card.id)!!
        assertEquals(keys.toSet(), stored.countedSenders.toSet())
        assertEquals(listOf("Travel", 9, true), listOf(stored.nickname, stored.dueDayOverride, stored.archived))

        together(keys.map { key -> suspend { s.setSenderCounted(card.id, key, false) } })
        assertEquals("one always stays", 1, data.instruments.get(card.id)!!.countedSenders.size)
    }

    // ------------------------------------------------------------------ adding with an empty list of cards

    @Test fun aCardIsAddedWithAnEmptyCatalogUnderABankTheAppShips() = run {
        hooks.catalog.value = TestPacks.noCatalog
        val spec = AddCardSpec.Unlisted(
            "tidewater-bank", InstrumentKind.CREDIT_CARD, "4321", cardName = " Summit ", network = Network.VISA,
            statementDay = 12, creditLimit = Paise(20_000_000),
        )
        val added = s.addCard(spec) as AddCardResult.Added
        val card = all().single()
        assertEquals(added.id, card.id)
        assertEquals("tidewater-bank", card.issuerId)
        assertEquals("Summit", card.cardName)
        assertEquals(Network.VISA, card.network)
        assertEquals(12, card.statementDayOverride)
        assertEquals(Paise(20_000_000), card.creditLimit)
        assertEquals(FakeData.NOW, card.discoveredAt)
        assertNull(card.discoveredFrom)
        assertNull(card.productId)
        assertTrue("the user said it is not listed, so nothing asks again", card.unlisted && !card.needsAnswer)
        offersBecome()

        // The same card again is the one already there.
        val again = s.addCard(AddCardSpec.Unlisted("tidewater-bank", InstrumentKind.CREDIT_CARD, "4321")) as AddCardResult.AlreadyAdded
        assertEquals(card, again.card)
        assertEquals(1, all().size)
        // The cycle estimate honours what was typed, with an empty list of cards.
        settled(s.billingCycles) { it.singleOrNull()?.statementDay == 12 }
        Unit
    }

    @Test fun whatCannotBeACardIsRefusedAndNothingIsStored() {
        hooks.catalog.value = TestPacks.noCatalog
        val ok = AddCardSpec.Unlisted("tidewater-bank", InstrumentKind.DEBIT_CARD, "4321")
        refused { s.addCard(ok.copy(cardName = "y".repeat(61))) }
        refused { s.addCard(ok.copy(kind = InstrumentKind.BANK_ACCOUNT)) }
        refused { s.addCard(ok.copy(creditLimit = Paise(5_000_000))) }
        refused { s.addCard(ok.copy(kind = InstrumentKind.CREDIT_CARD, creditLimit = Paise(0))) }
        refused { s.addCard(ok.copy(statementDay = 0)) }
        refused { s.addCard(ok.copy(statementDay = 32)) }
        refused { s.addCard(ok.copy(last4 = "432")) }
        // With no list there is no product, and only the banks the app ships.
        refused { s.addCard(AddCardSpec.Listed("nwb-aurora-credit", "4321")) }
        refused { s.addCard(ok.copy(issuerId = "lsb")) }
        hooks.catalog.value = FakeData.catalog
        refused { s.addCard(ok.copy(issuerId = "no-such-bank")) }
        refused { s.addCard(ok.copy(issuerId = tidewaterSender)) }
        refused { s.addCard(AddCardSpec.Listed("no-such-card", "4321")) }
        assertEquals(emptyList<Instrument>(), runBlocking { all() })
        // Sixty characters, counted in code points, is allowed.
        run { s.addCard(ok.copy(cardName = "\uD83C\uDFE6".repeat(60))) }
        assertEquals(1, runBlocking { all() }.size)
    }

    @Test fun aListedBankWithNoCardsOnTheListTakesAnUnlistedCard() = run {
        hooks.catalog.value = FakeData.catalog.copy(issuers = FakeData.catalog.issuers + Issuer("tdw", "Tidewater Bank Ltd", "Tidewater", null, citations = emptyList()))
        val added = s.addCard(AddCardSpec.Unlisted("tdw", InstrumentKind.DEBIT_CARD, "5566")) as AddCardResult.Added
        val card = all().single()
        assertEquals(added.id, card.id)
        assertEquals("tdw", card.issuerId)
        assertTrue(card.unlisted)
    }

    // ------------------------------------------------------------------ a card the phone already has

    @Test fun aCardFoundInMessagesIsOfferedBackNotMadeTwice() = run {
        hooks.catalog.value = TestPacks.noCatalog
        val found = fromMessages("cc:$tidewaterSender:4321", tidewaterSender, "4321")
        assertTrue(found.needsAnswer)
        // The user says debit; a parse with no template may have guessed the kind, so it is still this card.
        val spec = AddCardSpec.Unlisted("tidewater-bank", InstrumentKind.DEBIT_CARD, "4321", cardName = "Summit", statementDay = 9)
        val result = s.addCard(spec) as AddCardResult.AlreadyAdded
        val card = all().single()
        assertEquals(card, result.card)
        assertEquals(found.id, card.id)
        assertEquals("its bank is known now, and who reports on it", "tidewater-bank" to listOf("TDWTRB"), card.issuerId to card.countedSenders)
        assertEquals(InstrumentKind.CREDIT_CARD, card.kind)
        assertEquals("Summit", card.cardName)
        assertEquals(9, card.statementDayOverride)
        assertEquals(found.discoveredFrom, card.discoveredFrom)
        assertFalse("answering in Add a card ends the prompt too", card.needsAnswer)
        assertEquals(1, data.events.getAll().size)
    }

    @Test fun pickingAListedCardForOneFoundUnderASenderGivesItThatBankAndProduct() = run {
        val found = fromMessages("cc:$tidewaterSender:4321", tidewaterSender, "4321")
        val result = s.addCard(AddCardSpec.Listed("nwb-aurora-credit", "4321"))
        assertEquals(AddCardResult.Added(found.id), result)
        val card = all().single()
        assertEquals("nwb", card.issuerId)
        assertEquals("nwb-aurora-credit", card.productId)
        assertEquals(found.id, data.events.getAll().single().instrumentId)
        // Once more: it has a product now, so nothing changes.
        assertEquals(AddCardResult.AlreadyAdded(card), s.addCard(AddCardSpec.Listed("nwb-pulse-upi-credit", "4321")))
        assertEquals(listOf(card), all())
    }

    @Test fun aListedCardIsAddedWhenAnotherListedBanksCardHasTheSameDigits() = run {
        val lakeshore = fromMessages("cc:lsb:4321", "lsb", "4321")
        val added = s.addCard(AddCardSpec.Listed("nwb-aurora-credit", "4321")) as AddCardResult.Added
        assertEquals(setOf("lsb" to null, "nwb" to "nwb-aurora-credit"), all().map { it.issuerId to it.productId }.toSet())
        assertEquals("the other bank's card is untouched", lakeshore, all().single { it.id == lakeshore.id })
        assertTrue(added.id != lakeshore.id)
        assertEquals(0, hooks.refreshes)
    }

    @Test fun aCardAddedByHandBeforeTheListTakesItsProductLater() = run {
        hooks.catalog.value = TestPacks.noCatalog
        val first = (s.addCard(AddCardSpec.Unlisted("nwb", InstrumentKind.CREDIT_CARD, "4321", cardName = "Aurora")) as AddCardResult.Added).id
        hooks.catalog.value = FakeData.catalog
        assertEquals(AddCardResult.Added(first), s.addCard(AddCardSpec.Listed("nwb-aurora-credit", "4321")))
        val card = all().single()
        assertEquals(first, card.id)
        assertEquals("nwb", card.issuerId)
        assertEquals("nwb-aurora-credit", card.productId)
        assertFalse(card.unlisted)
        assertEquals("what was typed is kept", "Aurora", card.cardName)
    }

    @Test fun twoCardsWithTheDigitsAreNotGuessedBetweenAndAHiddenOneIsShownAgain() = run {
        fromMessages("cc:lsb:4321", "lsb", "4321")
        fromMessages("dc:mrb:4321", "mrb", "4321", InstrumentKind.DEBIT_CARD)
        val added = s.addCard(AddCardSpec.Listed("nwb-aurora-credit", "4321")) as AddCardResult.Added
        assertEquals(3, all().size)
        assertEquals("nwb", data.instruments.get(added.id)!!.issuerId)

        s.archiveInstrument(added.id, true)
        assertEquals(AddCardResult.Added(added.id), s.addCard(AddCardSpec.Listed("nwb-pulse-upi-credit", "4321")))
        val shown = data.instruments.get(added.id)!!
        assertFalse(shown.archived)
        assertEquals("its product is not replaced", "nwb-aurora-credit", shown.productId)
        assertEquals(3, all().size)
    }

    @Test fun aNewCardNeverTakesTheIdOfOneThatMoved() = run {
        hooks.catalog.value = TestPacks.noCatalog
        val first = (s.addCard(AddCardSpec.Unlisted("tidewater-bank", InstrumentKind.CREDIT_CARD, "4321")) as AddCardResult.Added).id
        // It moved to another bank, and still has the id its first one gave it.
        hooks.catalog.value = FakeData.catalog
        assertEquals(first, s.markUnlisted(first, "lsb"))
        val second = (s.addCard(AddCardSpec.Unlisted("tidewater-bank", InstrumentKind.CREDIT_CARD, "4321")) as AddCardResult.Added).id
        assertTrue(first != second)
        assertEquals(setOf("lsb", "tidewater-bank"), all().map { it.issuerId }.toSet())
    }

    // ------------------------------------------------------------------ "This is my card"

    @Test fun mappingACardUnderALocalKeyAdoptsTheProductsBankAndMerges() = run {
        // Northwind's own messages found the card; another sender's had found it before, and the user had described that one.
        val found = fromMessages("cc:nwb:4401", "nwb", "4401", at = t0.plusSeconds(3600))
        data.instruments.update(found.id) { it.copy(nickname = "Daily") }
        val typed = byHand("cc:$tidewaterSender:4401", tidewaterSender, "4401")
        data.instruments.update(typed.id) {
            it.copy(cardName = "Aurora", unlisted = true, statementDayOverride = 7, dueDayOverride = 25, creditLimit = Paise(30_000_000), declinedProductIds = listOf("nwb-pulse-upi-credit"))
        }
        s.logBenefitUse(typed.id, "nwb-aurora-credit.dom-lounge", BenefitType.DOMESTIC_AIRPORT_LOUNGE, t0)

        val now = s.chooseProduct(typed.id, "nwb-aurora-credit", mergeWith = found.id)
        val card = all().single()
        assertEquals(now, card.id)
        assertEquals("the older record keeps its id", typed.id, card.id)
        assertEquals("nwb", card.issuerId)
        assertEquals("nwb-aurora-credit", card.productId)
        assertFalse("mapping clears 'not listed'", card.unlisted)
        // Nothing the user entered is lost, whichever record it was on.
        assertEquals("Daily", card.nickname)
        assertEquals("Aurora", card.cardName)
        assertEquals(7, card.statementDayOverride)
        assertEquals(25, card.dueDayOverride)
        assertEquals(Paise(30_000_000), card.creditLimit)
        assertEquals(listOf("nwb-pulse-upi-credit"), card.declinedProductIds)
        assertEquals(found.discoveredFrom, card.discoveredFrom)
        // No message and no manual entry is lost either: all of them are on the one card.
        val events = data.events.getAll()
        assertEquals(2, events.size)
        assertTrue(events.all { it.instrumentId == card.id })
        assertEquals(1, hooks.refreshes)
        settled(s.instruments) { list -> list.map { it.id } == listOf(card.id) }
        settled(s.events) { list -> list.size == 2 && list.all { it.instrumentId == card.id } }
        Unit
    }

    /** P104: from then on its payments are foreign ones of a card here, so they are estimated at once, whichever way the bank was named. */
    @Test fun namingTheBankOfACardOfAnotherCountryWorksOutWhatIsStoredAgain() = run {
        val abroad = Abroad("AED", "Coralis AE")
        val ways: List<suspend (Instrument) -> Unit> = listOf(
            { s.addCard(AddCardSpec.Unlisted("tidewater-bank", InstrumentKind.CREDIT_CARD, it.last4)) },
            { s.markUnlisted(it.id, "tidewater-bank") },
            { s.chooseProduct(it.id, "nwb-aurora-credit") },
        )
        ways.forEachIndexed { n, name ->
            val card = fromMessages("cc:$tidewaterSender:432$n", tidewaterSender, "432$n")
            data.instruments.update(card.id) { it.copy(abroad = abroad) }
            name(data.instruments.get(card.id)!!)
            assertFalse(data.instruments.get(card.id)!!.isAbroad)
            assertEquals(n + 1, hooks.refreshes)
        }
    }

    @Test fun mappingClearsNotListedAndRekeysInPlaceWhenNoOtherCardIsThere() = run {
        val found = fromMessages("cc:$tidewaterSender:4321", tidewaterSender, "4321")
        assertEquals(found.id, s.markUnlisted(found.id, "tidewater-bank"))
        s.setCardDetails(found.id, CardDetails(cardName = "Harbor", network = null, creditLimit = null))
        assertTrue(all().single().unlisted)
        assertEquals(found.id, s.chooseProduct(found.id, "lsb-harbor-credit"))
        val card = all().single()
        assertEquals("lsb", card.issuerId)
        assertEquals("lsb-harbor-credit", card.productId)
        assertFalse(card.unlisted)
        assertEquals("Harbor", card.cardName)
        assertEquals(0, hooks.refreshes)

        // The product says the bank, whatever the card had.
        s.chooseProduct(found.id, "nwb-aurora-credit")
        assertEquals("nwb" to "nwb-aurora-credit", all().single().let { it.issuerId to it.productId })

        refused { s.chooseProduct(found.id, "no-such-card") }
        assertEquals(InstrumentId("gone"), s.chooseProduct(InstrumentId("gone"), "nwb-aurora-credit"))
        val account = fromMessages("acct:mrb:778", "mrb", "778", InstrumentKind.BANK_ACCOUNT)
        refused { s.chooseProduct(account.id, "mrb-compass-debit") }
        refused { s.markUnlisted(account.id, "mrb") }
    }

    // ------------------------------------------------------------------ "It's a different … card", "Card details"

    @Test fun aDifferentCardOfAnyKnownBankEndsThePrompt() = run {
        val found = fromMessages("cc:$tidewaterSender:4321", tidewaterSender, "4321")
        assertEquals(found.id, s.markUnlisted(found.id, "tidewater-bank"))
        var card = all().single()
        assertFalse(card.needsAnswer)
        assertEquals("its sender still counts", "tidewater-bank" to listOf("TDWTRB"), card.issuerId to card.countedSenders)

        // The user may think again: the last bank named stands, and a name they gave stays.
        s.setCardDetails(found.id, CardDetails(cardName = "Summit", network = null, creditLimit = null))
        assertEquals(found.id, s.markUnlisted(found.id, "mrb"))
        card = all().single()
        assertEquals(listOf("mrb", "Summit", true), listOf(card.issuerId, card.cardName, card.unlisted))
        assertEquals("no message was ever from the bank named before", emptyList<String>(), card.movedFrom)
        refused { s.markUnlisted(found.id, "no-such-bank") }
        refused { s.markUnlisted(found.id, tidewaterSender) }

        // A card with a product that the user now says is a different one loses it.
        s.chooseProduct(found.id, "mrb-compass-debit")
        s.markUnlisted(found.id, "mrb")
        card = all().single()
        assertNull(card.productId)
        assertTrue(card.unlisted)
        assertEquals("the kind stays unless another is given", InstrumentKind.DEBIT_CARD, card.kind)
        s.markUnlisted(found.id, "mrb", InstrumentKind.CREDIT_CARD)
        assertEquals(InstrumentKind.CREDIT_CARD, all().single().kind)
        assertEquals(InstrumentId("gone"), s.markUnlisted(InstrumentId("gone"), "mrb"))
    }

    /** What the sheet asks about before saving is exactly what saving does (D114). */
    @Test fun theAppKnowsBeforehandWhichAnswersMakeOneCardOfTwo() = run {
        val products = listOf("nwb-aurora-credit", "lsb-harbor-credit", "mrb-compass-debit")
        val byId = FakeData.catalog.products.associateBy { it.id }
        var merges = 0
        var cases = 0
        for (from in listOf(tidewaterSender, "nwb", "tidewater-bank")) for (kind in CARDS) for (there in listOf("nwb", "lsb", "mrb")) for (thereKind in CARDS) for (hidden in listOf(false, true)) for (n in 0 until 6) {
            if (from == there && kind == thereKind) continue
            // Digits of its own for each case, so the cards of the cases before are bystanders.
            val digits = (1000 + ++cases).toString()
            val card = byHand("asked$digits", from, digits, kind)
            val other = byHand("there$digits", there, digits, thereKind)
            val before = all().size
            if (hidden) s.archiveInstrument(other.id, true)
            val candidates = SameCard.candidates(card, all())
            val issuer: String
            val asKind: InstrumentKind
            if (n < 3) {
                val p = byId.getValue(products[n])
                issuer = p.issuerId
                asKind = p.instrumentKind()
            } else {
                issuer = listOf("nwb", "lsb", "mrb")[n - 3]
                asKind = CARDS[(n + merges) % 2]
            }
            val told = SameCard.of(candidates, issuer, asKind)
            val case = "$from $kind, there $there $thereKind hidden=$hidden, answer $issuer $asKind"
            suspend fun answer(with: InstrumentId?) = if (n < 3) s.chooseProduct(card.id, products[n], with) else s.markUnlisted(card.id, issuer, asKind, with)
            if (told != null) assertEquals(case, other.id, notAgreed { answer(null) })
            answer(told?.id)
            assertEquals(case, if (told == null) before else before - 1, all().size)
            if (told != null) {
                merges++
                assertEquals(case, other.id, told.id)
            }
        }
        assertTrue("$merges", merges > 20)
    }

    private suspend fun notAgreed(block: suspend () -> Unit): InstrumentId? = try {
        block()
        null
    } catch (e: MergeNotAgreed) {
        e.other
    }

    /** Every row of every table, as stored. */
    private suspend fun everything(): String = db.useReaderConnection { c ->
        val tables = c.usePrepared("SELECT name FROM sqlite_master WHERE type = 'table' ORDER BY name") { q -> buildList { while (q.step()) add(q.getText(0)) } }
        tables.map { t ->
            c.usePrepared("SELECT * FROM `$t`") { q ->
                buildList { while (q.step()) add((0 until q.getColumnCount()).joinToString("|") { if (q.isNull(it)) "null" else q.getText(it) }) }.sorted().joinToString("\n", "$t:\n")
            }
        }.joinToString("\n")
    }

    /**
     * The card with the same bank, kind and digits can turn up after the sheet looked and before the answer is saved:
     * the save looks again, and without the user's word for that very card nothing at all changes (D114).
     */
    @Test fun withoutTheUsersWordForThatCardNothingIsMergedAndNothingChanges() = run {
        val found = fromMessages("cc:$tidewaterSender:4321", tidewaterSender, "4321", sender = "TDWTRB")
        data.instruments.update(found.id) { it.copy(nickname = "Travel") }
        val late = fromMessages("cc:nwb:4321", "nwb", "4321", at = t0.plusSeconds(7200), sender = "NWBANK")
        val before = everything()
        assertTrue(before, "Travel" in before && "ACME STORE" in before)
        assertEquals(late.id, notAgreed { s.chooseProduct(found.id, "nwb-aurora-credit") })
        assertEquals(late.id, notAgreed { s.markUnlisted(found.id, "nwb") })
        assertEquals("agreed to another card", late.id, notAgreed { s.markUnlisted(found.id, "nwb", mergeWith = InstrumentId("cc:nwb:9999")) })
        assertEquals(before, everything())
        assertEquals(0, hooks.refreshes)
        assertEquals(emptyMap<InstrumentId, InstrumentId>(), s.movedCards.first())

        // With it, the payments of both are on the one card, each counted once.
        val kept = s.chooseProduct(found.id, "nwb-aurora-credit", mergeWith = late.id)
        assertEquals(listOf(kept to "Travel"), all().map { it.id to it.nickname })
        assertEquals(listOf("raw-${found.id.value}", "raw-${late.id.value}"), data.events.getAll().filter { it.instrumentId == kept }.map { (it.source as EventSource.Sms).rawSmsId.value })
        settled(s.events) { list -> list.isNotEmpty() && list.all { it.instrumentId == kept } && list.map { it.id }.distinct().size == list.size }
        Unit
    }

    /** Moving back to the bank a card left asks too, when that bank has a card with the digits by then (P76, D114). */
    @Test fun movingBackOntoACardOfTheFirstBankIsAskedAbout() = run {
        val found = fromMessages("cc:nwb:9087", "nwb", "9087", sender = "NWBANK")
        s.chooseProduct(found.id, "lsb-harbor-credit")
        val second = (s.addCard(AddCardSpec.Listed("nwb-pulse-upi-credit", "9087")) as AddCardResult.Added).id
        assertEquals("both are there", 2, all().size)
        assertEquals(second, notAgreed { s.chooseProduct(found.id, "nwb-aurora-credit") })
        assertEquals(listOf("nwb"), data.instruments.get(found.id)!!.movedFrom)
        val kept = s.chooseProduct(found.id, "nwb-aurora-credit", mergeWith = second)
        assertEquals(listOf(kept to emptyList<String>()), all().map { it.id to it.movedFrom })
        assertEquals("nwb-aurora-credit", all().single().productId)
    }

    /** The phone took the card for a debit card, the user adds it as credit: what they said no to is of the kind it is. */
    @Test fun aCardAlreadyThereDeclinesTheCardsOfItsOwnKind() = run {
        val found = fromMessages("dc:mrb:4321", "mrb", "4321", InstrumentKind.DEBIT_CARD)
        s.addCard(AddCardSpec.Unlisted("mrb", InstrumentKind.CREDIT_CARD, "4321")) as AddCardResult.AlreadyAdded
        val card = all().single()
        assertEquals(Triple(found.id, InstrumentKind.DEBIT_CARD, listOf("mrb-compass-debit")), Triple(card.id, card.kind, card.declinedProductIds))
        settled(s.instruments) { it.single().unlisted }
        assertEquals(emptyList<List<String>>(), offeredProducts())
    }

    @Test fun cardDetailsReplaceWhatWasTypedAndPayByIsStored() = run {
        hooks.catalog.value = TestPacks.noCatalog
        val id = (s.addCard(AddCardSpec.Unlisted("tidewater-bank", InstrumentKind.CREDIT_CARD, "4321", cardName = "Summit", network = Network.VISA)) as AddCardResult.Added).id
        s.setCardDetails(id, CardDetails("Summit Plus", Network.RUPAY, Paise(15_000_000)))
        var card = all().single()
        assertEquals(listOf<Any?>("Summit Plus", Network.RUPAY, Paise(15_000_000)), listOf(card.cardName, card.network, card.creditLimit))

        s.setCardDetails(id, CardDetails(cardName = "  ", network = null, creditLimit = null))
        card = all().single()
        assertEquals(listOf<Any?>(null, null, null), listOf(card.cardName, card.network, card.creditLimit))
        refused { s.setCardDetails(id, CardDetails(cardName = null, network = null, creditLimit = Paise(-1))) }

        s.setDueDayOverride(id, 5)
        s.setStatementDayOverride(id, 20)
        s.renameInstrument(id, "Travel")
        card = all().single()
        assertEquals(listOf(5, 20), listOf(card.dueDayOverride, card.statementDayOverride))
        assertEquals("Travel", card.nickname)
        // With no list of cards there are no grace days: the pay-by day gives the expected bill its date (8.3).
        val cycle = settled(s.billingCycles) { it.singleOrNull()?.statementDay == 20 }.single()
        assertNotNull(cycle.graceDays)
        s.setDueDayOverride(id, null)
        assertNull(all().single().dueDayOverride)
        refused { s.setDueDayOverride(id, 0) }
        refused { s.setDueDayOverride(id, 32) }

        val debit = (s.addCard(AddCardSpec.Unlisted("tidewater-bank", InstrumentKind.DEBIT_CARD, "5566")) as AddCardResult.Added).id
        refused { s.setCardDetails(debit, CardDetails(cardName = null, network = null, creditLimit = Paise(1_000_000))) }
    }

    // ------------------------------------------------------------------ "Now listed"

    @Test fun offersAreComputedAndDeclinedProductsAreNotOfferedAgain() = run {
        // A different Northwind card, said while the list had one: the newer card.
        fun products(vararg ids: String) = FakeData.catalog.copy(products = FakeData.catalog.products.filter { it.issuerId != "nwb" || it.id in ids })
        hooks.catalog.value = products("nwb-aurora-credit")
        val northwind = byHand("cc:nwb:7001", "nwb", "7001", at = t0.plusSeconds(60))
        s.markUnlisted(northwind.id, "nwb")
        // Still asking "Which card is this?": never offered. Hidden: never offered.
        fromMessages("cc:nwb:9087", "nwb", "9087")
        val hidden = byHand("cc:lsb:1111", "lsb", "1111")
        s.markUnlisted(hidden.id, "lsb")
        s.archiveInstrument(hidden.id, true)

        offersBecome()

        // The list gains another: only that one is offered.
        hooks.catalog.value = FakeData.catalog
        val offers = offersBecome(listOf("nwb-pulse-upi-credit"))
        assertEquals(listOf(northwind.id), offers.map { it.card.id })
        assertEquals("Northwind", offers.single().bank.shortName)

        // "It's a different Northwind credit card" is remembered; the row comes back only when the list gains another.
        s.markUnlisted(northwind.id, "nwb")
        offersBecome()
        val gained = FakeData.catalog.products.first { it.id == "nwb-aurora-credit" }.copy(id = "nwb-zenith-credit", name = "Northwind Zenith Credit Card", shortName = "Northwind Zenith Credit")
        hooks.catalog.value = FakeData.catalog.copy(products = FakeData.catalog.products + gained)
        offersBecome(listOf("nwb-zenith-credit"))
        // Each id is stored once.
        s.markUnlisted(northwind.id, "nwb")
        assertEquals(setOf("nwb-aurora-credit", "nwb-pulse-upi-credit", "nwb-zenith-credit") to 3, data.instruments.get(northwind.id)!!.declinedProductIds.let { it.toSet() to it.size })
        offersBecome()

        // Picking one ends the offer and keeps everything else.
        hooks.catalog.value = FakeData.catalog.copy(products = FakeData.catalog.products + gained + gained.copy(id = "nwb-apex-credit"))
        offersBecome(listOf("nwb-apex-credit"))
        s.chooseProduct(northwind.id, "nwb-apex-credit")
        offersBecome()
        Unit
    }

    @Test fun offersFollowTheBankAndKindAndTheNewestCardComesFirst() = run {
        hooks.catalog.value = TestPacks.noCatalog
        // Said with a list that had no cards: there was nothing to say no to.
        val older = byHand("cc:nwb:4321", "nwb", "4321").also { s.markUnlisted(it.id, "nwb") }
        val newer = byHand("cc:nwb:5566", "nwb", "5566", at = FakeData.NOW).also { s.markUnlisted(it.id, "nwb") }
        // The list has no Northwind debit card, and none of Tidewater's.
        val debit = byHand("dc:nwb:0778", "nwb", "0778", InstrumentKind.DEBIT_CARD).also { s.markUnlisted(it.id, "nwb") }
        val other = byHand("cc:tidewater-bank:1111", "tidewater-bank", "1111").also { s.markUnlisted(it.id, "tidewater-bank") }
        settled(s.instruments) { list -> list.count { it.unlisted } == listOf(older, newer, debit, other).size }
        assertEquals("no list, no offers", emptyList<List<String>>(), offeredProducts())

        hooks.catalog.value = FakeData.catalog
        val northwinds = listOf("nwb-aurora-credit", "nwb-pulse-upi-credit")
        assertEquals(listOf(newer.id, older.id), offersBecome(northwinds, northwinds).map { it.card.id })
    }

    // ------------------------------------------------------------------ the user names another bank (P76)

    @Test fun theBankTheUserPicksReplacesTheSuggestedOne() = run {
        val found = fromMessages("cc:tidewater-bank:4321", "tidewater-bank", "4321", sender = "TDWTRB")
        s.markUnlisted(found.id, "tidewater-bank")
        assertEquals("tidewater-bank" to emptyList<String>(), all().single().let { it.issuerId to it.movedFrom })

        s.markUnlisted(found.id, "mrb")
        assertEquals("mrb" to listOf("tidewater-bank"), all().single().let { it.issuerId to it.movedFrom })

        // Naming the first bank again gives the card back to it.
        s.markUnlisted(found.id, "tidewater-bank")
        assertEquals("tidewater-bank" to emptyList<String>(), all().single().let { it.issuerId to it.movedFrom })
        assertEquals("the card never changed its id", found.id, all().single().id)
    }

    @Test fun onlyTheBankTheMessagesAreFromIsRemembered() = run {
        suspend fun bank(id: InstrumentId) = data.instruments.get(id)!!.let { it.issuerId to it.movedFrom }
        val found = fromMessages("cc:nwb:9087", "nwb", "9087", sender = "NWBANK")
        s.chooseProduct(found.id, "lsb-harbor-credit")
        assertEquals("lsb" to listOf("nwb"), bank(found.id))
        s.markUnlisted(found.id, "tidewater-bank")
        assertEquals("a wrong pick leaves nothing behind", "tidewater-bank" to listOf("nwb"), bank(found.id))
        s.chooseProduct(found.id, "lsb-harbor-credit")
        s.chooseProduct(found.id, "nwb-aurora-credit")
        assertEquals("back where it was", "nwb" to emptyList<String>(), bank(found.id))

        // A card added by hand under the wrong bank: that bank's messages are about other cards.
        val hand = byHand("hand", "nwb", "7001")
        s.chooseProduct(hand.id, "lsb-harbor-credit")
        assertEquals("lsb" to emptyList<String>(), bank(hand.id))
    }

    @Test fun theMessagesSayTheNetworkAndWhetherTheKindIsAGuess() = run {
        fun sms(id: String, body: String, template: String? = null) =
            RawSms(RawSmsId(id), "AD-NWBANK-S", "NWBANK", t0, body, ParseStatus.PARSED, if (template == null) ParsedBy.STRUCTURAL else ParsedBy.TEMPLATE, template, pv, t0)
        data.rawSms.insertIfAbsent(sms("raw-cc:nwb:9087", "Rs 1,200.00 spent on Northwind RuPay Credit Card XX9087 at VISA CAFE."))
        val found = fromMessages("cc:nwb:9087", "nwb", "9087")
        assertEquals(mapOf(found.id to CardEvidence(Network.RUPAY, kindGuessed = true)), settled(s.cardEvidence) { it.isNotEmpty() })
        // A template says credit or debit for certain.
        data.rawSms.insertIfAbsent(sms("raw-cc:nwb:7001", "Rs 75.00 spent on card XX7001.", template = "nwb-spend"))
        val certain = fromMessages("cc:nwb:7001", "nwb", "7001")
        assertEquals(CardEvidence(null, kindGuessed = false), settled(s.cardEvidence) { certain.id in it }[certain.id])
        s.chooseProduct(found.id, "nwb-pulse-upi-credit")
        settled(s.cardEvidence) { found.id !in it }
        Unit
    }
}
