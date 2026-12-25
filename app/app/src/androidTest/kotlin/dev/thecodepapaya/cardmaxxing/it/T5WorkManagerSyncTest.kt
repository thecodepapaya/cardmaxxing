package dev.thecodepapaya.cardmaxxing.it

import android.content.Context
import android.content.ContextWrapper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.ListenableWorker
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.testing.WorkManagerTestInitHelper
import dev.thecodepapaya.cardmaxxing.core.model.Paise
import dev.thecodepapaya.cardmaxxing.core.model.ParseStatus
import dev.thecodepapaya.cardmaxxing.core.model.ParsedBy
import dev.thecodepapaya.cardmaxxing.core.model.Spend
import dev.thecodepapaya.cardmaxxing.core.ports.IncomingSms
import dev.thecodepapaya.cardmaxxing.core.ports.ParseOutcome
import dev.thecodepapaya.cardmaxxing.net.CatalogKeys
import dev.thecodepapaya.cardmaxxing.net.DailySyncWorker
import dev.thecodepapaya.cardmaxxing.net.NetBuildConfig
import dev.thecodepapaya.cardmaxxing.net.NetGraph
import dev.thecodepapaya.cardmaxxing.net.PackSync
import dev.thecodepapaya.cardmaxxing.net.PackSyncResult
import dev.thecodepapaya.cardmaxxing.net.SyncGraphProvider
import dev.thecodepapaya.cardmaxxing.pack.Pack
import dev.thecodepapaya.cardmaxxing.pack.PackManifest
import dev.thecodepapaya.cardmaxxing.pack.PackPart
import dev.thecodepapaya.cardmaxxing.sms.SmsWork
import java.time.Instant
import kotlin.random.Random
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Test 5: the daily sync worker against a mock API, and the backlog worker (SmsBatchWorker) driven by WorkManager's test
 * driver. The sync installs the golden data pack, refuses one whose signature does not verify, and the pack's new
 * template enqueues the D54 re-parse, which parses a stored message no template matched before.
 */
@RunWith(AndroidJUnit4::class)
class T5WorkManagerSyncTest {
    private lateinit var api: MockApi

    @Before
    fun setUp() = It.blocking {
        It.initTestWorkManager()
        It.forgetPacks()
        It.ensureBaseTemplate() // names NWBCRD, which no bundled part does
        It.container.sms!!.directoryChanged()
        api = MockApi()
    }

    @After
    fun tearDown() = api.close()

    /** The worker reaches the sync graph through its application context; this one points it at the mock API. */
    private class SyncHost(base: Context, private val sync: PackSync) : ContextWrapper(base), SyncGraphProvider {
        override fun getApplicationContext(): Context = this
        override fun packSync(): PackSync = sync
    }

    @Test
    fun dailySyncInstallsThePackRejectsABadSignatureAndTriggersReparse() = It.blocking {
        val app = It.app
        val data = It.container.data
        val packs = It.container.packs

        // A likely-event message no template matches yet: stored and queued (consent not given, no on-device model).
        val body = "Rs.2,500.00 spent on Northwind card XX4821 at SYNTH CAFE ${It.token()} on 20-12-2026"
        val queued = It.container.sms!!.onArrival(listOf(IncomingSms(It.CARD_SENDER_HEADER, body, Instant.now()))).outcomes.single()
        assertTrue("expected Queued, got $queued", queued is ParseOutcome.Queued)
        assertEquals(0, api.requests.size)

        val manifest = PackManifest.verify(It.goldenSigned, It.testKeys)
        api.route("GET /v1/pack/manifest") { api.bytes(It.goldenSigned) }
        for ((part, entry) in manifest.select()) api.route("GET /v1/pack/parts/${entry.sha256}") { api.bytes(It.goldenPart(part)) }

        val sync = NetGraph(
            config = NetBuildConfig(apiBaseUrl = api.baseUrl, appToken = "it-token", catalogKeys = "${CatalogKeys.TEST_KEY_ID}=${CatalogKeys.TEST_PUBLIC_KEY_BASE64}", debug = true),
            current = packs,
            store = It.packStore(),
            state = data.syncState,
            onInstalled = { It.container.warmUp() }, // follows a new pack up, as AppContainer wires it
        ).packSync
        val result = TestListenableWorkerBuilder<DailySyncWorker>(SyncHost(app, sync)).build().doWork()
        assertTrue("daily sync result: $result", result is ListenableWorker.Result.Success)

        // The manifest and every part went over the wire, and nothing else did.
        assertEquals(1 + PackPart.entries.size, api.requests.size)
        assertTrue("no upload during sync", api.paths().none { it.startsWith("POST") })
        assertEquals(manifest.version, packs.pack.version)
        assertEquals(manifest.version, data.syncState.packVersion())
        assertNotNull(data.templates.get(GOLDEN_TEMPLATE))
        assertNotNull(data.syncState.lastDailySyncAt())

        // A "newer" pack whose signature is not over its manifest: refused, and the active one stays.
        api.route("GET /v1/pack/manifest") { api.bytes(It.fixture("pack/pack.tampered.json")) }
        val refused = sync.run()
        assertTrue("$refused", refused is PackSyncResult.Refused && "signature" in refused.reason)
        assertEquals(manifest.version, packs.pack.version)
        assertEquals(manifest.version, data.syncState.packVersion())

        // The new template enqueued the re-parse (charging constraint). Run it through the test driver.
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
        assertEquals(GOLDEN_TEMPLATE, raw.templateId)
        assertEquals(Paise(250_000), (data.events.forRawSms(raw.id).single() as Spend).amount)
        assertEquals(null, data.reviewQueue.get(raw.id)?.takeIf { it.resolvedAt == null })
    }

    /** The largest part a manifest allows, through SQLCipher and Android's 2 MB cursor window (data-pack.md section 8). */
    @Test
    fun aPartOfEightMebibytesIsStoredAndReadBack() = It.blocking {
        val packs = It.container.data.packs
        val part = Random(1).nextBytes(8 * 1024 * 1024)
        val sha256 = Pack.sha256(part)
        packs.put(2, It.goldenSigned, mapOf(sha256 to part), Instant.now())
        assertArrayEquals(part, packs.part(sha256))
        packs.keepOnly(emptyList(), emptySet())
        assertEquals(null, packs.part(sha256))
    }

    private companion object {
        const val GOLDEN_TEMPLATE = "nwb-cc-spend-v1"
    }
}
