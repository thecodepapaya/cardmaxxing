package dev.thecodepapaya.cardmaxxing.net

import dev.thecodepapaya.cardmaxxing.core.model.EntitlementState
import dev.thecodepapaya.cardmaxxing.core.model.Event
import dev.thecodepapaya.cardmaxxing.core.model.Instrument
import dev.thecodepapaya.cardmaxxing.core.model.catalog.CatalogSnapshot
import dev.thecodepapaya.cardmaxxing.core.model.catalog.SignatureEnvelope
import dev.thecodepapaya.cardmaxxing.core.model.serialization.CoreJson
import dev.thecodepapaya.cardmaxxing.core.model.template.SmsTemplate
import dev.thecodepapaya.cardmaxxing.core.ports.SnapshotVerification
import dev.thecodepapaya.cardmaxxing.core.ports.TemplateBackendResult
import dev.thecodepapaya.cardmaxxing.core.ports.TemplateRequest
import java.io.File
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.Signature
import java.security.spec.EdECPrivateKeySpec
import java.security.spec.NamedParameterSpec
import java.util.Base64
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * Catalog and template JSON is strict about types: a property the specs declare as a number must be a JSON number,
 * not a quoted one (the decoder alone accepts "7" for 7). Every contract fixture still passes.
 */
class StrictJsonTypesTest {
    private val testPrivateKey = KeyFactory.getInstance("Ed25519").generatePrivate(
        EdECPrivateKeySpec(NamedParameterSpec.ED25519, Base64.getDecoder().decode("6znYwnJCF3qOklbfqgPPRZ3tb8Lf2c1OZuTWEHaHj0c=")),
    )
    private val server = MockApiServer()

    @After
    fun tearDown() = server.close()

    private fun sha(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes)

    /** Signs [bytes] with the published test key, as the scraper would, so only the content can be refused. */
    private fun signed(bytes: ByteArray, version: Long): SignatureEnvelope {
        val sig = Signature.getInstance("Ed25519").run { initSign(testPrivateKey); update(sha(bytes)); sign() }
        return Fixtures.envelope.copy(
            snapshotVersion = version,
            sizeBytes = bytes.size.toLong(),
            sha256 = SignedSnapshotVerifier.hex(sha(bytes)),
            signature = Base64.getEncoder().encodeToString(sig),
        )
    }

    private fun snapshotWith(edit: (MutableMap<String, kotlinx.serialization.json.JsonElement>) -> Unit): ByteArray {
        val root = CoreJson.parseToJsonElement(Fixtures.snapshotBytes.toString(Charsets.UTF_8)).jsonObject.toMutableMap()
        edit(root)
        return JsonObject(root).toString().toByteArray()
    }

    @Test
    fun aSignedSnapshotWithAQuotedSnapshotVersionIsRefused() {
        val version = Fixtures.envelope.snapshotVersion
        val bytes = snapshotWith { it["snapshot_version"] = JsonPrimitive(version.toString()) }
        val result = SignedSnapshotVerifier(Fixtures.testKeys).verify(bytes, signed(bytes, version), installedVersion = null)
        val reason = (result as SnapshotVerification.Invalid).reason
        assertTrue(reason, reason.contains("$.snapshot_version must be a JSON number"))

        // The same document with the number unquoted, signed the same way, is accepted: only the type was wrong.
        val plain = snapshotWith { it["snapshot_version"] = JsonPrimitive(version) }
        assertTrue(SignedSnapshotVerifier(Fixtures.testKeys).verify(plain, signed(plain, version), null) is SnapshotVerification.Valid)
    }

    @Test
    fun nestedNumbersStringsAndBooleansAreCheckedToo() {
        val descriptor = CatalogSnapshot.serializer().descriptor
        val fixture = CoreJson.parseToJsonElement(Fixtures.snapshotBytes.toString(Charsets.UTF_8)).jsonObject

        fun withFirst(listKey: String, key: String, value: JsonPrimitive): JsonObject {
            val list = fixture.getValue(listKey) as JsonArray
            val first = JsonObject(list.first().jsonObject + (key to value))
            return JsonObject(fixture + (listKey to JsonArray(listOf(first) + list.drop(1))))
        }

        val datasets = fixture.getValue("datasets").jsonObject
        val cardRules = JsonObject(datasets.getValue("card_rules").jsonObject + ("version" to JsonPrimitive("3")))
        val quotedDataset = JsonObject(fixture + ("datasets" to JsonObject(datasets + ("card_rules" to cardRules))))
        assertEquals("$.datasets.card_rules.version must be a JSON number", JsonTypeCheck.firstProblem(descriptor, quotedDataset))

        assertEquals("$.issuers[0].id must be a JSON string", JsonTypeCheck.firstProblem(descriptor, withFirst("issuers", "id", JsonPrimitive(7))))
        assertEquals(
            "$.products[0].digital_only must be a JSON boolean",
            JsonTypeCheck.firstProblem(descriptor, withFirst("products", "digital_only", JsonPrimitive("false"))),
        )
        assertEquals(
            "$.benefit_rules[0].upi_spend_counts must be a JSON boolean",
            JsonTypeCheck.firstProblem(descriptor, withFirst("benefit_rules", "upi_spend_counts", JsonPrimitive("true"))),
        )
    }

    @Test
    fun everyContractFixtureHasTheDeclaredTypes() {
        assertNull(JsonTypeCheck.firstProblem(CatalogSnapshot.serializer().descriptor, CoreJson.parseToJsonElement(Fixtures.snapshotBytes.toString(Charsets.UTF_8))))
        assertNull(JsonTypeCheck.firstProblem(CatalogSnapshot.serializer().descriptor, CoreJson.parseToJsonElement(Fixtures.tamperedBytes.toString(Charsets.UTF_8))))
        assertNull(JsonTypeCheck.firstProblem(SignatureEnvelope.serializer().descriptor, CoreJson.parseToJsonElement(Fixtures.envelopeJson)))

        val root = Fixtures.dir
        val templates = File(root, "templates").listFiles { f -> f.name.endsWith(".json") }!!.sorted()
        assertTrue(templates.size > 30)
        for (f in templates) {
            val fixture = CoreJson.parseToJsonElement(f.readText()).jsonObject
            (fixture["templates"] as JsonArray).forEach { t ->
                assertNull(f.name, JsonTypeCheck.firstProblem(SmsTemplate.serializer().descriptor, t))
            }
        }
        val benefits = File(root, "benefits").listFiles { f -> f.name.endsWith(".json") }!!.sorted()
        assertTrue(benefits.size > 10)
        for (f in benefits) {
            val fixture = CoreJson.parseToJsonElement(f.readText()).jsonObject
            assertNull(f.name, JsonTypeCheck.firstProblem(CatalogSnapshot.serializer().descriptor, fixture.getValue("catalog")))
            assertNull(f.name, JsonTypeCheck.firstProblem(ListSerializer(Instrument.serializer()).descriptor, fixture.getValue("instruments")))
            assertNull(f.name, JsonTypeCheck.firstProblem(ListSerializer(Event.serializer()).descriptor, fixture.getValue("events")))
            assertNull(f.name, JsonTypeCheck.firstProblem(EntitlementState.serializer().descriptor, fixture.getValue("expected")))
        }
    }

    @Test
    fun aQuotedNumberInsideAnEventIsFoundThroughTheTypeDiscriminator() {
        val event = """{"type":"spend","id":"sms:x:0","instrument_id":"card-1","occurred_at":"2026-12-01T10:00:00Z",
            "source":{"type":"manual"},"amount":"1000","rail":"card","merchant_raw":null,"merchant_key":null,
            "category":null,"upi_ref":null,"balance_after":null}"""
        val problem = JsonTypeCheck.firstProblem(Event.serializer().descriptor, CoreJson.parseToJsonElement(event))
        assertEquals("$.amount must be a JSON number", problem)
    }

    @Test
    fun templatesFromTheApiWithQuotedNumbersAreRefused() {
        val quoted = Templates.json("tst-generated-1", 77, status = "candidate").replace("\"version\":77", "\"version\":\"77\"")
        assertTrue(quoted.contains("\"version\":\"77\""))
        server.on("POST", "/v1/templates/generate") { MockApiServer.Reply.json(200, """{"template":$quoted,"cached":false}""") }
        val backend = HttpTemplateBackend(server.client())
        val result = runBlocking { backend.requestTemplate(TemplateRequest("TSTBNK", "Paid Rs.{AMT} on card XX{CARD4} at {MERCHANT}", null)) }
        assertEquals(TemplateBackendResult.Refused("malformed_response"), result)

        server.on("GET", "/v1/templates") { MockApiServer.Reply.json(200, Templates.page(5, 5, false, quoted)) }
        try {
            runBlocking { backend.fetchTemplates(0) }
            fail("a quoted template version was accepted")
        } catch (expected: ApiProtocolException) {
        }

        server.on("GET", "/v1/templates") { MockApiServer.Reply.json(200, """{"max_version":"5","next_since_version":5,"has_more":false,"templates":[]}""") }
        try {
            runBlocking { backend.fetchTemplates(0) }
            fail("a quoted page version was accepted")
        } catch (expected: ApiProtocolException) {
        }
    }
}
