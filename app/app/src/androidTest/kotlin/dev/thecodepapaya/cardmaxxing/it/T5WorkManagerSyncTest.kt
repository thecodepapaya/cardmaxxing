package dev.thecodepapaya.cardmaxxing.it

import android.content.Context
import android.content.ContextWrapper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.ListenableWorker
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.testing.WorkManagerTestInitHelper
import dev.thecodepapaya.cardmaxxing.net.CatalogKeys
import dev.thecodepapaya.cardmaxxing.net.CatalogSyncResult
import dev.thecodepapaya.cardmaxxing.net.DailySyncWorker
import dev.thecodepapaya.cardmaxxing.net.NetBuildConfig
import dev.thecodepapaya.cardmaxxing.net.NetGraph
import dev.thecodepapaya.cardmaxxing.net.RepositoryCatalogStore
import dev.thecodepapaya.cardmaxxing.net.RepositorySyncStateStore
import dev.thecodepapaya.cardmaxxing.net.RepositoryTemplateStore
import dev.thecodepapaya.cardmaxxing.net.SyncCoordinator
import dev.thecodepapaya.cardmaxxing.net.SyncGraphProvider
import dev.thecodepapaya.cardmaxxing.net.TemplateSyncResult
import dev.thecodepapaya.cardmaxxing.sms.SmsWork
import dev.thecodepapaya.cardmaxxing.core.model.ParseStatus
import dev.thecodepapaya.cardmaxxing.core.model.ParsedBy
import dev.thecodepapaya.cardmaxxing.core.model.Paise
import dev.thecodepapaya.cardmaxxing.core.model.Spend
import dev.thecodepapaya.cardmaxxing.core.ports.IncomingSms
import dev.thecodepapaya.cardmaxxing.core.ports.ParseOutcome
import java.security.MessageDigest
import java.time.Instant
import java.util.Base64
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Test 5: the daily sync worker against a mock API, and the backlog worker (SmsBatchWorker) driven by WorkManager's
 * test driver. The sync stores newer templates, refuses a snapshot whose signature does not verify, and the
 * template change enqueues the D54 re-parse, which parses a stored message no template matched before.
 */
@RunWith(AndroidJUnit4::class)
class T5WorkManagerSyncTest {
    private lateinit var api: MockApi

    @Before
    fun setUp() = It.blocking {
        It.initTestWorkManager()
        It.ensureCatalog()
        It.ensureBaseTemplate()
        api = MockApi()
    }

    @After
    fun tearDown() = api.close()

    /** The worker reaches the sync graph through its application context; this one points it at the mock API. */
    private class SyncHost(base: Context, private val coordinator: SyncCoordinator) : ContextWrapper(base), SyncGraphProvider {
        override fun getApplicationContext(): Context = this
        override fun syncCoordinator(): SyncCoordinator = coordinator
    }

    @Test
    fun dailySyncStoresNewTemplatesRejectsBadSignatureAndTriggersReparse() = It.blocking {
        val app = It.app
        val data = It.container.data
        val run = It.token()

        // A likely-event message no template matches yet: stored and queued (consent not given, no on-device model).
        val body = "Txn of INR 2,500.00 done on NWB Credit Card XX4821 at SYNTH CAFE $run on 20-12-2026."
        val arrival = It.container.sms!!.onArrival(listOf(IncomingSms(It.CARD_SENDER_HEADER, body, Instant.now())))
        val queued = arrival.outcomes.single()
        assertTrue("expected Queued, got $queued", queued is ParseOutcome.Queued)
        assertEquals(0, api.requests.size)

        // The feed: one new template, version above the dataset version the phone holds.
        val since = data.syncState.templateSetVersion()
        val template = It.spendTemplate(
            id = "it-nwb-cc-txn-${It.lower(run)}",
            version = since + 1,
            pattern = """^Txn of INR (?<amt>[0-9,]+\.[0-9]{2}) done on NWB Credit Card XX(?<card>[0-9]{4}) at (?<merchant>.+?) on (?<date>[0-9]{2}-[0-9]{2}-[0-9]{4})\.""",
            status = "active",
            origin = "curated",
        )
        api.route("GET /v1/templates") {
            api.json(200, """{"max_version":${since + 1},"next_since_version":${since + 1},"has_more":false,"templates":[${It.templateJson(template)}]}""")
        }
        // The catalog: a "newer" snapshot whose bytes, size and sha256 are right but whose signature is not.
        val installed = data.catalog.active()!!.version
        val (bytes, envelope) = It.sampleSnapshot()
        val sig = Base64.getDecoder().decode(envelope.signature).also { it[0] = (it[0].toInt() xor 0x01).toByte() }
        val newVersion = installed + 1
        val sha = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        api.route("GET /v1/catalog/latest") {
            api.json(
                200,
                """{"format":1,"algorithm":"ed25519-sha256","key_id":"${CatalogKeys.TEST_KEY_ID}","snapshot_version":$newVersion,""" +
                    """"size_bytes":${bytes.size},"sha256":"$sha","signature":"${Base64.getEncoder().encodeToString(sig)}",""" +
                    """"schema_version":1,"published_at":"2026-12-23T00:00:00Z","url":"/v1/catalog/$newVersion"}""",
            )
        }
        api.route("GET /v1/catalog/$newVersion") { api.bytes(bytes) }

        val graph = NetGraph(
            config = NetBuildConfig(apiBaseUrl = api.baseUrl, appToken = "it-token", catalogKeys = "${CatalogKeys.TEST_KEY_ID}=${CatalogKeys.TEST_PUBLIC_KEY_BASE64}", debug = true),
            catalogStore = RepositoryCatalogStore(data),
            templateStore = RepositoryTemplateStore(data),
            syncState = RepositorySyncStateStore(data),
            onTemplatesChanged = { SmsWork.enqueueReparse(app) }, // as AppContainer wires it
        )
        val worker = TestListenableWorkerBuilder<DailySyncWorker>(SyncHost(app, graph.coordinator)).build()
        val result = worker.doWork()
        assertTrue("daily sync result: $result", result is ListenableWorker.Result.Success)

        // What went over the wire.
        val paths = api.paths()
        assertTrue(paths.toString(), "GET /v1/templates" in paths && "GET /v1/catalog/latest" in paths && "GET /v1/catalog/$newVersion" in paths)
        assertEquals("$since", api.requests.first { it.url.encodedPath == "/v1/templates" }.url.queryParameter("since_version"))
        assertTrue("no upload during sync", paths.none { it.startsWith("POST") })
        // Newer template stored, dataset version moved; the bad snapshot was not installed; the sync is recorded.
        assertNotNull(data.templates.get(template.id))
        assertEquals(since + 1, data.syncState.templateSetVersion())
        assertEquals(installed, data.catalog.active()!!.version)
        assertEquals(installed, data.syncState.catalogVersion())
        assertNotNull(data.syncState.lastDailySyncAt())
        // The reason, from a second run of the same job body: templates up to date, snapshot rejected at the signature.
        val again = graph.coordinator.runOnce()
        assertTrue(again.templates is TemplateSyncResult.Applied && (again.templates as TemplateSyncResult.Applied).changed.isEmpty())
        assertEquals(CatalogSyncResult.Rejected(newVersion, "bad signature"), again.catalog)

        // The template change enqueued the re-parse (charging constraint). Run it through the test driver.
        val wm = WorkManager.getInstance(app)
        val reparse = wm.getWorkInfosForUniqueWork(SmsWork.REPARSE_WORK).get().single()
        assertEquals(WorkInfo.State.ENQUEUED, reparse.state)
        assertTrue(reparse.constraints.requiresCharging())
        WorkManagerTestInitHelper.getTestDriver(app)!!.setAllConstraintsMet(reparse.id)
        val done = It.await("the re-parse batch to finish", 30_000) {
            wm.getWorkInfoById(reparse.id).get()?.takeIf { it.state.isFinished }
        }
        assertEquals("batch output ${done.outputData.keyValueMap}", WorkInfo.State.SUCCEEDED, done.state)

        val raw = data.rawSms.get((queued as ParseOutcome.Queued).rawSmsId)!!
        assertEquals(ParseStatus.PARSED, raw.status)
        assertEquals(ParsedBy.TEMPLATE, raw.parsedBy)
        assertEquals(template.id, raw.templateId)
        assertEquals(Paise(250_000), (data.events.forRawSms(raw.id).single() as Spend).amount)
        assertEquals(null, data.reviewQueue.get(raw.id)?.takeIf { it.resolvedAt == null })
    }
}
