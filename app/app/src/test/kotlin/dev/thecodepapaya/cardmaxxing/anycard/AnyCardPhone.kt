package dev.thecodepapaya.cardmaxxing.anycard

import android.app.Application
import dev.thecodepapaya.cardmaxxing.DirectoryCatalogStore
import dev.thecodepapaya.cardmaxxing.core.parsing.detect.BankSenderList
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
import dev.thecodepapaya.cardmaxxing.core.model.catalog.CatalogSnapshot
import dev.thecodepapaya.cardmaxxing.core.model.catalog.SignatureEnvelope
import dev.thecodepapaya.cardmaxxing.core.model.serialization.CoreJson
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
import dev.thecodepapaya.cardmaxxing.core.ports.SnapshotVerification
import dev.thecodepapaya.cardmaxxing.core.ports.TemplateBackend
import dev.thecodepapaya.cardmaxxing.core.ports.TemplateBackendResult
import dev.thecodepapaya.cardmaxxing.core.ports.TemplateRequest
import dev.thecodepapaya.cardmaxxing.core.ports.TemplateSync
import dev.thecodepapaya.cardmaxxing.core.ports.UploadConsent
import dev.thecodepapaya.cardmaxxing.data.DataModule
import dev.thecodepapaya.cardmaxxing.data.TestDatabase
import dev.thecodepapaya.cardmaxxing.net.Fixtures
import dev.thecodepapaya.cardmaxxing.net.RepositoryCatalogStore
import dev.thecodepapaya.cardmaxxing.net.SignedSnapshotVerifier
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
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.Signature
import java.security.spec.EdECPrivateKeySpec
import java.security.spec.NamedParameterSpec
import java.time.Clock
import java.time.ZoneOffset
import java.util.Base64
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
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
 * Lists of cards for the tests, as signed snapshot bytes: the shared sample snapshot (docs/specs/fixtures/catalog,
 * three invented banks with real rules) plus generated banks. A generated bank gets its sender keys and one card of
 * the list per card kind it issues, known by name only (P37: no fees, no rule), which is all a bank nobody has
 * written rules for can have. Nothing here is decoded and re-encoded through the app's types: the bytes are built as
 * JSON, so the app's own verifier is what says they are a valid snapshot.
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
                    "previous_version" -> put(key, JsonNull)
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

    private val testKey = KeyFactory.getInstance("Ed25519").generatePrivate(
        EdECPrivateKeySpec(
            NamedParameterSpec.ED25519,
            Base64.getDecoder().decode(
                CoreJson.parseToJsonElement(Fixtures.bytes("catalog/test-signing-key.json").toString(Charsets.UTF_8)).jsonObject["private_seed_base64"]!!.let { (it as JsonPrimitive).content },
            ),
        ),
    )

    /** The envelope the published TEST key gives [bytes] (catalog-schema.md 6). */
    fun envelope(bytes: ByteArray, version: Long): SignatureEnvelope {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        val signature = Signature.getInstance("Ed25519").run {
            initSign(testKey)
            update(digest)
            sign()
        }
        return Fixtures.envelope.copy(
            snapshotVersion = version,
            sizeBytes = bytes.size.toLong(),
            sha256 = SignedSnapshotVerifier.hex(digest),
            signature = Base64.getEncoder().encodeToString(signature),
        )
    }
}

/** Everything the four card screens show, computed as the ViewModels compute it, from one read of the phone. */
class Screens(
    val catalog: CatalogSnapshot?,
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
) {
    val names = Names(catalog, instruments)
}

/**
 * One phone for the property tests: the real database schema, repositories, sms graph (sender directory, admission
 * gate, structural extractor, resolver, merger, stored views) and UI source, wired as [dev.thecodepapaya.cardmaxxing.AppContainer]
 * wires them. Not real: the SMS inbox (a list), the network (a list of cards is verified with the app's verifier and
 * installed through the app's catalog store, not downloaded), WorkManager, and the phone's model (there is none).
 * The template backend records what it is asked and answers nothing, so every test can show nothing left the phone.
 */
class AnyCardPhone(app: Application) : AutoCloseable {
    val database = TestDatabase.open(app)
    val data = DataModule(database)
    val clock: Clock = Clock.fixed(WORLD_NOW, ZoneOffset.UTC)
    val uploads = mutableListOf<TemplateRequest>()
    private val merchants = CatalogMerchants()
    private val live = ImportLive(intervalMs = 0, now = { 0L })
    private val backend = object : TemplateBackend {
        override suspend fun requestTemplate(request: TemplateRequest): TemplateBackendResult {
            uploads += request
            return TemplateBackendResult.Unavailable(null)
        }

        override suspend fun fetchTemplates(sinceVersion: Long): TemplateSync = error("not used")
    }

    suspend fun activeCatalog(): CatalogSnapshot? {
        val stored = data.catalog.active() ?: return null
        return CoreJson.decodeFromString(CatalogSnapshot.serializer(), stored.bytes.toString(Charsets.UTF_8))
    }

    /** AppContainer.useCategories. */
    private suspend fun useCategories(catalog: CatalogSnapshot) {
        merchants.update(catalog)
        if (data.syncState.categoriesOfCatalog() == catalog.snapshotVersion) return
        data.events.recategorise(merchants::recategorised)
        data.syncState.setCategoriesOfCatalog(catalog.snapshotVersion)
    }

    val sms = SmsModule(
        context = app,
        data = data,
        engine = DefaultTemplateEngine(),
        detector = KeywordEventDetector(),
        llm = null,
        guard = LiteralExtractionGuard(),
        scrubber = RuleScrubber(),
        consent = UploadConsent { _, _, _, _ -> ConsentDecision.ASK_LATER },
        backend = backend,
        factory = DefaultEventFactory { merchants.normaliser },
        installedCatalogVersion = { data.syncState.catalogVersion() },
        loadSenders = { activeCatalog()?.also { useCategories(it) }?.senders },
        clock = clock,
        live = live,
        // Not the packaged header list: the headers of these tests are invented, and some are a real business's.
        headerClasses = { null },
        bankSenders = { BankSenderList.EMPTY },
    )

    private val verifier = SignedSnapshotVerifier(Fixtures.testKeys)
    private val catalogStore = DirectoryCatalogStore(RepositoryCatalogStore(data)) { sms.directoryChanged() }
    private val catalogFlow = MutableStateFlow<CatalogSnapshot?>(null)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val cursor = MemoryCursor()

    override fun close() {
        scope.cancel()
        database.close()
    }

    /**
     * A list of cards arrives: verified exactly as a downloaded one (signature, schema, cross references), stored, and
     * announced to the sms graph, which is what the daily sync does after its download.
     */
    suspend fun install(version: Long, banks: List<GenBank>): CatalogSnapshot {
        val bytes = GenCatalog.bytes(version, banks)
        val envelope = GenCatalog.envelope(bytes, version)
        val verified = verifier.verify(bytes, envelope, catalogStore.installedVersion())
        check(verified is SnapshotVerification.Valid) { "the generated list of cards was refused: $verified" }
        catalogStore.install(bytes, envelope, verified.snapshot, clock.instant())
        catalogFlow.value = activeCatalog()
        return verified.snapshot
    }

    /** The same for a list of cards that is already signed: one of the shared fixtures. */
    suspend fun installSigned(bytes: ByteArray, envelope: SignatureEnvelope): CatalogSnapshot {
        val verified = verifier.verify(bytes, envelope, catalogStore.installedVersion())
        check(verified is SnapshotVerification.Valid) { "the list of cards was refused: $verified" }
        catalogStore.install(bytes, envelope, verified.snapshot, clock.instant())
        catalogFlow.value = activeCatalog()
        return verified.snapshot
    }

    /** One message arrives, as the receiver hands it over. */
    suspend fun arrive(m: GenMessage): ParseOutcome = sms.onArrival(listOf(dev.thecodepapaya.cardmaxxing.core.ports.IncomingSms(m.header, m.body, m.at))).outcomes.single()

    /** The first import of an inbox holding [messages], oldest first, through the real backfill. */
    suspend fun import(messages: List<GenMessage>, batchSize: Int = 40): BackfillStats {
        val inbox = FakeInbox(messages.mapIndexed { i, m -> InboxMessage(i + 1L, dev.thecodepapaya.cardmaxxing.core.ports.IncomingSms(m.header, m.body, m.at)) })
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
        override val catalog: Flow<CatalogSnapshot?> = catalogFlow
        override val setupProgress = flowOf(SetupProgress(true, true, BackfillProgress.NotStarted))
        override val onboardingDone = flowOf(true)
        override fun startFirstLaunchSync() = Unit
        override fun startBackfill(again: Boolean) = Unit
        override fun syncNow() = Unit
        override suspend fun completeOnboarding() = Unit
        override suspend fun retryWithConsent(id: RawSmsId, previewedText: String): ConsentRetry = sms.retryWithConsent(id, previewedText)
        override suspend fun refreshDerivedViews() = sms.derived.refresh()
    }

    private object NoModel : OnDeviceLlm {
        override suspend fun availability() = LlmAvailability.UNAVAILABLE
        override suspend fun extract(canonicalText: String, hint: EventType?): LlmExtraction? = null
    }

    private fun source(scope: CoroutineScope) = RepositoryUiSource(
        store = RepositoryUiStore(data), hooks = hooks, deduplicator = DefaultUpiDeduplicator(), balanceTracker = DefaultBalanceTracker(),
        cycleEstimator = DefaultBillingCycleEstimator(), benefitsEngine = DefaultBenefitsEngine(), templateEngine = DefaultTemplateEngine(),
        scrubber = RuleScrubber(), onDeviceLlm = NoModel, scope = scope, clock = clock, today = flowOf(WORLD_TODAY),
        crossSenderDeduplicator = DefaultCrossSenderDeduplicator(),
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
                    cards = CardsPresenter.build(catalog, instruments, balances, now, WORLD_TODAY, events = events, cycles = cycles, entitlements = entitlements),
                    benefits = BenefitsPresenter.build(catalog, instruments, entitlements, "", WORLD_TODAY),
                    details = instruments.associate { it.id to CardDetailPresenter.build(it.id, catalog, instruments, events, balances, cycles, entitlements, now, WORLD_TODAY, reporters[it.id].orEmpty()) },
                    reporters = reporters,
                )
            }
        } finally {
            own.cancel()
        }
    }
}
