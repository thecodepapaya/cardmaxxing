package dev.thecodepapaya.cardmaxxing.it

import android.app.Instrumentation
import android.os.ParcelFileDescriptor
import android.util.Log
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.Configuration
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import dev.thecodepapaya.cardmaxxing.AppContainer
import dev.thecodepapaya.cardmaxxing.CardMaxxingApplication
import dev.thecodepapaya.cardmaxxing.net.CatalogKeys
import dev.thecodepapaya.cardmaxxing.pack.Pack
import dev.thecodepapaya.cardmaxxing.pack.PackManifest
import dev.thecodepapaya.cardmaxxing.pack.PackPart
import dev.thecodepapaya.cardmaxxing.pack.PackStore
import dev.thecodepapaya.cardmaxxing.core.model.RawSms
import dev.thecodepapaya.cardmaxxing.core.model.serialization.CoreJson
import dev.thecodepapaya.cardmaxxing.core.model.template.SmsTemplate
import dev.thecodepapaya.cardmaxxing.core.model.template.TemplateStatus
import dev.thecodepapaya.cardmaxxing.core.parsing.template.TemplatesPart
import java.io.FileInputStream
import java.io.FileOutputStream
import java.time.Instant
import java.util.Locale
import kotlin.random.Random
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue

/**
 * Shared helpers for the instrumented tests. Every SMS text here is synthetic: fictional bank "NWB" from the published
 * pack fixture (docs/specs/fixtures/pack), made-up merchants, made-up card digits. Nothing talks to a real API.
 */
object It {
    const val TAG = "CcIt"

    val instrumentation: Instrumentation get() = InstrumentationRegistry.getInstrumentation()
    val app: CardMaxxingApplication get() = ApplicationProvider.getApplicationContext()
    val container: AppContainer get() = app.container

    /** Registered, transactional sender of issuer "nwb" in the golden pack. */
    const val CARD_SENDER_KEY = "NWBCRD"
    const val CARD_SENDER_HEADER = "AD-NWBCRD"

    /** A promotional message (`-P`) of a sender of the same issuer: never stored. */
    const val PROMO_SENDER_HEADER = "AD-NWBOFR-P"

    /** Not in the catalog at all. */
    const val UNREGISTERED_SENDER_HEADER = "AD-SYNTHX"

    /** A letters-only token, so each test run's messages have distinct bodies (and RawSmsIds) and no extra digits. */
    fun token(n: Int = 6): String = (1..n).map { 'A' + Random.nextInt(26) }.joinToString("")

    /** Bytes of a file under docs/specs/fixtures, packaged as androidTest assets. */
    fun fixture(path: String): ByteArray = instrumentation.context.assets.open(path).use { it.readBytes() }

    val testKeys: CatalogKeys = CatalogKeys.of(mapOf(CatalogKeys.TEST_KEY_ID to CatalogKeys.TEST_PUBLIC_KEY_BASE64), allowTestKey = true)

    /** The golden pack (docs/specs/fixtures/pack): its signed file, as served. */
    val goldenSigned: ByteArray by lazy { fixture("pack/pack.json") }

    fun goldenPart(part: PackPart): ByteArray = fixture("pack/parts/${part.file}")

    /** Makes the golden pack the app's active one if it is not yet, so the sender registry knows NWBCRD. */
    suspend fun ensureCatalog() {
        container.warmUp()
        val manifest = PackManifest.verify(goldenSigned, testKeys)
        if (container.packs.pack.version == manifest.version) return
        packStore().activate(goldenSigned, Pack.of(manifest) { part, _ -> goldenPart(part) }.check())
    }

    /** A store over the app's own database and active pack. */
    fun packStore(): PackStore = PackStore(container.data, container.packs, testKeys)

    /** The packs as if just installed: none stored, the bundled one active, the golden pack's template not in use. */
    suspend fun forgetPacks() {
        container.warmUp()
        val bundled = Pack.bundled()
        val golden = TemplatesPart.parse(goldenPart(PackPart.TEMPLATES)).active
        container.data.templates.upsert(
            golden.filter { container.data.templates.get(it.id) != null }.map { it.copy(status = TemplateStatus.WITHDRAWN) },
            Instant.now(),
        )
        container.data.packs.keepOnly(emptyList(), emptySet())
        container.data.syncState.setPackVersion(bundled.version)
        container.data.syncState.setPackApplied(PackPart.entries.associate { it.id to bundled.sha256(it) })
        container.packs.switchTo(bundled)
    }

    /** The curated test template for NWB credit card spends, used by the receiver, backfill and LLM tests. */
    val baseSpendTemplate: SmsTemplate by lazy {
        spendTemplate(
            id = "it-nwb-cc-spend",
            version = 1,
            pattern = """^Spent INR (?<amt>[0-9,]+\.[0-9]{2}) on NWB Credit Card XX(?<card>[0-9]{4}) at (?<merchant>.+?) on (?<date>[0-9]{2}-[0-9]{2}-[0-9]{4})\.""",
            status = "active",
            origin = "curated",
        )
    }

    /** "Spent INR 1,234.50 on NWB Credit Card XX4821 at SYNTH SHOP ABCDEF on 21-12-2026. Not you? Call the bank." */
    fun baseSpendSms(merchant: String, amount: String = "1,234.50", card: String = "4821"): String =
        "Spent INR $amount on NWB Credit Card XX$card at $merchant on 21-12-2026. Not you? Call the bank."

    fun spendTemplate(id: String, version: Long, pattern: String, status: String, origin: String, sender: String = CARD_SENDER_KEY): SmsTemplate {
        val json = """
            {
              "format_version": 1,
              "id": "$id",
              "version": $version,
              "senders": ["$sender"],
              "event_type": "spend",
              "rail": "card",
              "funding_source": "credit_card",
              "pattern": ${CoreJson.encodeToString(kotlinx.serialization.serializer<String>(), pattern)},
              "fields": {
                "amount": {"group": "amt"},
                "card_last4": {"group": "card"},
                "merchant": {"group": "merchant"},
                "txn_date": {"group": "date", "format": "dd-MM-yyyy"}
              },
              "priority": 100,
              "status": "$status",
              "origin": "$origin",
              "description": "Instrumented-test template (synthetic)."
            }
        """.trimIndent()
        return CoreJson.decodeFromString(SmsTemplate.serializer(), json)
    }

    fun templateJson(t: SmsTemplate): String = CoreJson.encodeToString(SmsTemplate.serializer(), t)

    /** Stores the base template directly (not through a pack). */
    suspend fun ensureBaseTemplate() {
        val data = container.data
        if (data.templates.get(baseSpendTemplate.id) == null) data.templates.upsert(listOf(baseSpendTemplate), Instant.now())
    }

    suspend fun rawWithBody(body: String): RawSms? = container.data.rawSms.getAll().firstOrNull { it.body == body }

    /** Polls [block] until it returns non-null, or fails after [timeoutMs]. */
    suspend fun <T : Any> await(what: String, timeoutMs: Long = 20_000, block: suspend () -> T?): T {
        val end = System.currentTimeMillis() + timeoutMs
        while (true) {
            block()?.let { return it }
            if (System.currentTimeMillis() > end) throw AssertionError("timed out after ${timeoutMs}ms waiting for $what")
            delay(200)
        }
    }

    /** Runs a command as the shell user and returns its stdout. The command is split on spaces (no quoting). */
    fun shell(command: String): String =
        ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(command)).use {
            it.readBytes().toString(Charsets.UTF_8)
        }

    /** Runs [script] through `sh` as the shell user (stdin), so arguments can be quoted. Returns stdout + stderr. */
    fun shellScript(script: String): String {
        val (out, input, err) = instrumentation.uiAutomation.executeShellCommandRwe("sh")
        FileOutputStream(input.fileDescriptor).use { it.write(script.toByteArray()); it.flush() }
        input.close()
        val stdout = FileInputStream(out.fileDescriptor).use { it.readBytes().toString(Charsets.UTF_8) }
        val stderr = FileInputStream(err.fileDescriptor).use { it.readBytes().toString(Charsets.UTF_8) }
        out.close()
        err.close()
        return stdout + stderr
    }

    fun shellQuote(s: String): String = "'" + s.replace("'", "'\\''") + "'"

    /** A test WorkManager (synchronous executor) replaces the real one, so nothing runs unless a test drives it. */
    fun initTestWorkManager() {
        val config = Configuration.Builder()
            .setMinimumLoggingLevel(Log.DEBUG)
            .setExecutor(SynchronousExecutor())
            .build()
        WorkManagerTestInitHelper.initializeTestWorkManager(app, config)
    }

    fun grantSmsPermissions() {
        for (p in listOf("android.permission.RECEIVE_SMS", "android.permission.READ_SMS")) {
            shell("pm grant ${app.packageName} $p")
        }
        assertTrue(app.checkSelfPermission("android.permission.RECEIVE_SMS") == 0)
    }

    fun lower(s: String) = s.lowercase(Locale.ROOT)

    fun <T> blocking(block: suspend () -> T): T = runBlocking { block() }
}
