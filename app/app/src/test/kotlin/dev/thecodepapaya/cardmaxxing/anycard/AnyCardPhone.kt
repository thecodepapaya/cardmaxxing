package dev.thecodepapaya.cardmaxxing.anycard

import android.app.Application
import dev.thecodepapaya.cardmaxxing.core.benefits.DefaultBenefitsEngine
import dev.thecodepapaya.cardmaxxing.core.domain.CardReporter
import dev.thecodepapaya.cardmaxxing.core.domain.DefaultBalanceTracker
import dev.thecodepapaya.cardmaxxing.core.domain.DefaultBillingCycleEstimator
import dev.thecodepapaya.cardmaxxing.core.domain.DefaultCrossSenderDeduplicator
import dev.thecodepapaya.cardmaxxing.core.domain.DefaultUpiDeduplicator
import dev.thecodepapaya.cardmaxxing.core.model.BalanceEstimate
import dev.thecodepapaya.cardmaxxing.core.model.BillingCycleEstimate
import dev.thecodepapaya.cardmaxxing.core.model.EntitlementState
import dev.thecodepapaya.cardmaxxing.core.model.Event
import dev.thecodepapaya.cardmaxxing.core.model.EventType
import dev.thecodepapaya.cardmaxxing.core.model.Instrument
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentId
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentKind
import dev.thecodepapaya.cardmaxxing.core.model.RawSmsId
import dev.thecodepapaya.cardmaxxing.core.model.UnprovenAccount
import dev.thecodepapaya.cardmaxxing.core.model.catalog.CatalogSnapshot
import dev.thecodepapaya.cardmaxxing.core.model.serialization.CoreJson
import dev.thecodepapaya.cardmaxxing.core.parsing.detect.BankSenderList
import dev.thecodepapaya.cardmaxxing.core.parsing.detect.KeywordEventDetector
import dev.thecodepapaya.cardmaxxing.core.parsing.pipeline.DefaultEventFactory
import dev.thecodepapaya.cardmaxxing.core.parsing.scrub.RuleScrubber
import dev.thecodepapaya.cardmaxxing.core.parsing.template.DefaultTemplateEngine
import dev.thecodepapaya.cardmaxxing.core.parsing.template.LiteralExtractionGuard
import dev.thecodepapaya.cardmaxxing.core.ports.ConsentDecision
import dev.thecodepapaya.cardmaxxing.core.ports.LlmAvailability
import dev.thecodepapaya.cardmaxxing.core.ports.LlmExtraction
import dev.thecodepapaya.cardmaxxing.core.ports.OnDeviceLlm
import dev.thecodepapaya.cardmaxxing.core.ports.ParseOutcome
import dev.thecodepapaya.cardmaxxing.core.ports.TemplateBackend
import dev.thecodepapaya.cardmaxxing.core.ports.TemplateBackendResult
import dev.thecodepapaya.cardmaxxing.core.ports.TemplateRequest
import dev.thecodepapaya.cardmaxxing.core.ports.UploadConsent
import dev.thecodepapaya.cardmaxxing.data.DataModule
import dev.thecodepapaya.cardmaxxing.data.TestDatabase
import dev.thecodepapaya.cardmaxxing.net.Fixtures
import dev.thecodepapaya.cardmaxxing.pack.CurrentPack
import dev.thecodepapaya.cardmaxxing.pack.Pack
import dev.thecodepapaya.cardmaxxing.pack.PackPart
import dev.thecodepapaya.cardmaxxing.pack.TestPacks
import dev.thecodepapaya.cardmaxxing.sms.BackfillStats
import dev.thecodepapaya.cardmaxxing.sms.CatalogMerchants
import dev.thecodepapaya.cardmaxxing.sms.ConsentRetry
import dev.thecodepapaya.cardmaxxing.sms.FakeInbox
import dev.thecodepapaya.cardmaxxing.sms.ImportLive
import dev.thecodepapaya.cardmaxxing.sms.InboxBackfill
import dev.thecodepapaya.cardmaxxing.sms.InboxMessage
import dev.thecodepapaya.cardmaxxing.sms.MemoryCursor
import dev.thecodepapaya.cardmaxxing.sms.SmsModule
import dev.thecodepapaya.cardmaxxing.ui.benefits.BenefitsPresenter
import dev.thecodepapaya.cardmaxxing.ui.benefits.BenefitsUiState
import dev.thecodepapaya.cardmaxxing.ui.carddetail.CardDetailPresenter
import dev.thecodepapaya.cardmaxxing.ui.carddetail.CardDetailUiState
import dev.thecodepapaya.cardmaxxing.ui.cards.CardsPresenter
import dev.thecodepapaya.cardmaxxing.ui.cards.CardsUiState
import dev.thecodepapaya.cardmaxxing.ui.common.Names
import dev.thecodepapaya.cardmaxxing.ui.home.HomePresenter
import dev.thecodepapaya.cardmaxxing.ui.home.HomeUiState
import dev.thecodepapaya.cardmaxxing.ui.source.BackfillProgress
import dev.thecodepapaya.cardmaxxing.ui.source.NowListedOffer
import dev.thecodepapaya.cardmaxxing.ui.source.RepositoryUiSource
import dev.thecodepapaya.cardmaxxing.ui.source.RepositoryUiStore
import dev.thecodepapaya.cardmaxxing.ui.source.ReviewEntry
import dev.thecodepapaya.cardmaxxing.ui.source.SetupProgress
import dev.thecodepapaya.cardmaxxing.ui.source.UiHooks
import dev.thecodepapaya.cardmaxxing.ui.source.UiSource
import java.time.Clock
import java.time.ZoneOffset
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

/** A card the generated list of cards holds for a generated bank. */
data class GenProduct(val id: String, val bank: GenBank, val kind: InstrumentKind, val shortName: String)

/**
 * Lists of cards for the tests, as snapshot bytes: the shared sample snapshot (docs/specs/fixtures/catalog,
 * three invented banks with real rules) plus generated banks. A generated bank gets its sender keys and one card of
 * the list per card kind it issues, known by name only (P37: no fees, no rule), which is all a bank nobody has
 * written rules for can have. Nothing here is decoded and re-encoded through the app's types: the bytes are built as
 * JSON, so the app's own reader is what says they are a valid snapshot.
 */
object GenCatalog {
    private val base: JsonObject by lazy { CoreJson.parseToJsonElement(Fixtures.snapshotBytes.toString(Charsets.UTF_8)).jsonObject }
    private val citation: JsonElement by lazy { base["issuers"]!!.jsonArray.first().jsonObject["citations"]!!.jsonArray.first() }

    /** The sender keys the sample snapshot already lists; generated banks must not use them. */
    val sampleKeys: Set<String> by lazy { base["senders"]!!.jsonArray.mapTo(HashSet()) { it.jsonObject["key"]!!.let { k -> (k as JsonPrimitive).content } } }

    fun products(bank: GenBank): List<GenProduct> = bank.cards.map { it.kind }.distinct().filter { it != InstrumentKind.BANK_ACCOUNT }.map { kind ->
        val word = if (kind == InstrumentKind.CREDIT_CARD) "credit" else "debit"
        GenProduct("${bank.issuerId}-meadow-$word", bank, kind, "${bank.shortName} Meadow ${word.replaceFirstChar { it.uppercase() }}")
    }

    /** Version [version] of the list: the sample's banks and [banks], with every sender key of each. */
    fun bytes(version: Long, banks: List<GenBank>): ByteArray {
        val tree = buildJsonObject {
            for ((key, value) in base) {
                when (key) {
                    "snapshot_version" -> put(key, version)
                    "previous_version" -> Unit
                    "issuers" -> put(key, JsonArray(value.jsonArray + banks.map(::issuer)))
                    "products" -> put(key, JsonArray(value.jsonArray + banks.flatMap(::products).map(::product)))
                    "senders" -> put(key, JsonArray(value.jsonArray + banks.flatMap { b -> b.keys.map { sender(it, b) } }))
                    else -> put(key, value)
                }
            }
        }
        return (tree.toString() + "\n").toByteArray(Charsets.UTF_8)
    }

    private fun issuer(bank: GenBank) = buildJsonObject {
        put("id", bank.issuerId)
        put("name", bank.name)
        put("short_name", bank.shortName)
        put("typical_grace_days", JsonNull)
        put("citations", buildJsonArray { add(citation) })
    }

    private fun product(p: GenProduct) = buildJsonObject {
        put("id", p.id)
        put("issuer_id", p.bank.issuerId)
        put("name", "${p.shortName} Card")
        put("short_name", p.shortName)
        put("kind", if (p.kind == InstrumentKind.CREDIT_CARD) "credit" else "debit")
        put("network", "visa")
        put("digital_only", false)
        put("upi_capable", false)
        put("co_brand", JsonNull)
        put("status", "active")
        put("aliases", buildJsonArray { })
        put("citations", buildJsonArray { add(citation) })
    }

    private fun sender(key: String, bank: GenBank) = buildJsonObject {
        put("key", key)
        put("issuer_id", bank.issuerId)
        put("kind", "transactional")
    }
}

/** Everything the four card screens show, computed as the ViewModels compute it, from one read of the phone. */
class Screens(
    val catalog: CatalogSnapshot,
    val instruments: List<Instrument>,
    val events: List<Event>,
    val balances: List<BalanceEstimate>,
    val cycles: List<BillingCycleEstimate>,
    val entitlements: EntitlementState?,
    val review: List<ReviewEntry>,
    val offers: List<NowListedOffer>,
    val home: HomeUiState,
    val cards: CardsUiState,
    val benefits: BenefitsUiState,
    val details: Map<InstrumentId, CardDetailUiState>,
    val reporters: Map<InstrumentId, List<CardReporter>>,
    val names: Names,
)

/**
 * One phone for the property tests: the real database schema, repositories, sms graph (sender directory, admission
 * gate, structural extractor, resolver, merger, stored views) and UI source, wired as [dev.thecodepapaya.cardmaxxing.AppContainer]
 * wires them. Not real: the SMS inbox (a list), the network (a list of cards arrives in
 * a pack made here, read by the app's own readers and not downloaded), WorkManager, and the phone's model (there is none).
 * The template backend records what it is asked and answers nothing, so every test can show nothing left the phone.
 */
class AnyCardPhone(
    app: Application,
    /** Banks the user can pick although the list of cards lacks them: the app knows their names, and none of their headers. */
    private val pickable: () -> List<GenBank> = { emptyList() },
    /** The active pack; the private inbox report runs on the one in the app. */
    pack: Pack = TestPacks.pack(1),
    val clock: Clock = Clock.fixed(WORLD_NOW, ZoneOffset.UTC),
) : AutoCloseable {
    val database = TestDatabase.open(app)
    val data = DataModule(database)
    val uploads = mutableListOf<TemplateRequest>()
    private val live = ImportLive(intervalMs = 0, now = { 0L })
    private val backend = TemplateBackend { request ->
        uploads += request
        TemplateBackendResult.Unavailable(null)
    }

    val current = CurrentPack(pack)
    private val merchants = CatalogMerchants { current.pack }

    val sms = SmsModule(
        context = app,
        data = data,
        engine = DefaultTemplateEngine(),
        detector = KeywordEventDetector(TestPacks.wording),
        llm = null,
        guard = LiteralExtractionGuard(TestPacks.wording.lexicon),
        scrubber = RuleScrubber(),
        consent = UploadConsent { _, _, _, _ -> ConsentDecision.ASK_LATER },
        backend = backend,
        factory = DefaultEventFactory({ TestPacks.wording }) { merchants.normaliser },
        pack = { current.pack },
        clock = clock,
        live = live,
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val cursor = MemoryCursor()

    override fun close() {
        scope.cancel()
        database.close()
    }

    /** A pack with another list of cards arrives. The app's own reader checks the list, then what the daily sync sets off is done. */
    suspend fun install(version: Long, banks: List<GenBank>): CatalogSnapshot = install(GenCatalog.bytes(version, banks))

    suspend fun install(catalog: ByteArray): CatalogSnapshot {
        val pack = TestPacks.pack(current.pack.version + 1, TestPacks.parts(parts = mapOf(PackPart.CATALOG to catalog))).check()
        current.switchTo(pack)
        data.syncState.setPackVersion(pack.version)
        data.events.recategorise(merchants::recategorised)
        sms.directoryChanged()
        return pack.catalog
    }

    /** One message arrives, as the receiver hands it over. */
    suspend fun arrive(m: GenMessage): ParseOutcome = sms.onArrival(listOf(dev.thecodepapaya.cardmaxxing.core.ports.IncomingSms(m.header, m.body, m.at))).outcomes.single()

    /** The first import of an inbox holding [messages], oldest first, through the real backfill. */
    suspend fun import(messages: List<GenMessage>, batchSize: Int = 40): BackfillStats =
        importRows(messages.mapIndexed { i, m -> InboxMessage(i + 1L, dev.thecodepapaya.cardmaxxing.core.ports.IncomingSms(m.header, m.body, m.at)) }, batchSize)

    /** Reads an inbox of [rows] from where the last read stopped, as the import and the daily catch-up do. */
    suspend fun importRows(rows: List<InboxMessage>, batchSize: Int = 40): BackfillStats {
        val inbox = FakeInbox(rows)
        val backfill = InboxBackfill(inbox, sms.senders.filter, sms.pipeline, cursor, sms.derived, sms.senders::knownKeys, { true }, batchSize = batchSize, clock = clock, live = live, isLearned = sms.senders::isLearned)
        sms.senders.refresh()
        val run = backfill.run()
        check(run.finished) { "the import did not finish: $run" }
        return run
    }

    /** As an update from 0.1.0 finds it: the inbox was read to its end, by an app that kept listed senders only. */
    fun updatedFrom010() {
        cursor.keys = null
    }

    private val hooks = object : UiHooks {
        override val catalog: Flow<CatalogSnapshot> = current.flow.map { it.catalog }
        override val lounges = current.flow.map { it.lounges }
        override val setupProgress = flowOf(SetupProgress(BackfillProgress.NotStarted))
        override val onboardingDone = flowOf(true)
        override fun startFirstLaunchSync() = Unit
        override fun startBackfill(again: Boolean) = Unit
        override fun syncNow() = Unit
        override suspend fun completeOnboarding() = Unit
        override suspend fun retryWithConsent(id: RawSmsId, previewedText: String): ConsentRetry = sms.retryWithConsent(id, previewedText)
        override suspend fun answerAccount(account: UnprovenAccount, mine: Boolean?) = sms.answerAccount(account, mine)
        override suspend fun refreshDerivedViews() = sms.derived.refresh()
    }

    private object NoModel : OnDeviceLlm {
        override suspend fun availability() = LlmAvailability.UNAVAILABLE
        override suspend fun extract(canonicalText: String, hint: EventType?): LlmExtraction? = null
    }

    /** A header no message comes from, one for each bank: "ZZAAAB" for the second. */
    private fun shippedHeader(n: Int) = "ZZ" + (3 downTo 0).map { 'A' + (n / listOf(1, 26, 676, 17_576)[it]) % 26 }.joinToString("")

    private val banks: () -> BankSenderList = {
        BankSenderList.of(*pickable().map { it.issuerId to (it.shortName to listOf(shippedHeader(it.index))) }.toTypedArray())
    }

    private fun source(scope: CoroutineScope) = RepositoryUiSource(
        store = RepositoryUiStore(data), hooks = hooks, deduplicator = DefaultUpiDeduplicator(), balanceTracker = DefaultBalanceTracker(),
        cycleEstimator = DefaultBillingCycleEstimator(), benefitsEngine = DefaultBenefitsEngine(), templateEngine = DefaultTemplateEngine(),
        scrubber = RuleScrubber(), onDeviceLlm = NoModel, scope = scope, clock = clock, today = flowOf(WORLD_TODAY),
        crossSenderDeduplicator = DefaultCrossSenderDeduplicator(), bankSenders = banks,
    )

    /** What the user does goes through this: the app's own UI source over the real database. */
    val ui: UiSource = source(scope)

    /**
     * The screens as they are now. Read through a source of its own, started after every write so far, so nothing it
     * shows is a value from before a write (the database tells a running flow about a write a moment later).
     */
    suspend fun screens(): Screens {
        val own = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val s = source(own)
            return withTimeout(20_000) {
                val catalog = s.catalog.first()
                val instruments = s.instruments.first()
                val events = s.events.first()
                val balances = s.balances.first()
                val cycles = s.billingCycles.first()
                val entitlements = s.entitlements.first()
                val review = s.reviewQueue.first()
                val offers = s.nowListedOffers.first()
                val reporters = s.cardReporters.first()
                val now = clock.instant()
                Screens(
                    catalog, instruments, events, balances, cycles, entitlements, review, offers,
                    home = HomePresenter.build(
                        catalog, instruments, events, cycles, entitlements, HomePresenter.needingTheUser(review), WORLD_TODAY,
                        readingMessages = false, notCounted = HomePresenter.notCountedThisMonth(review, WORLD_TODAY), offers = offers,
                    ),
                    cards = CardsPresenter.build(catalog, instruments, balances, now, WORLD_TODAY, events = events, cycles = cycles, entitlements = entitlements, bankSenders = banks),
                    benefits = BenefitsPresenter.build(catalog, current.pack.lounges, instruments, entitlements, WORLD_TODAY),
                    details = instruments.associate { it.id to CardDetailPresenter.build(it.id, catalog, instruments, events, balances, cycles, entitlements, now, WORLD_TODAY, reporters[it.id].orEmpty(), bankSenders = banks, directory = current.pack.lounges) },
                    reporters = reporters,
                    names = Names(catalog, instruments) { banks().names[it] },
                )
            }
        } finally {
            own.cancel()
        }
    }
}
