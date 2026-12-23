@file:UseSerializers(InstantIso::class, LocalDateIso::class)

package dev.thecodepapaya.cardmaxxing.core.model

import dev.thecodepapaya.cardmaxxing.core.model.catalog.CatalogSnapshot
import dev.thecodepapaya.cardmaxxing.core.model.catalog.SignatureEnvelope
import dev.thecodepapaya.cardmaxxing.core.model.serialization.CoreJson
import dev.thecodepapaya.cardmaxxing.core.model.serialization.InstantIso
import dev.thecodepapaya.cardmaxxing.core.model.serialization.LocalDateIso
import dev.thecodepapaya.cardmaxxing.core.model.template.SmsTemplate
import java.io.File
import java.time.LocalDate
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.UseSerializers
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.TestFactory

/** phone-data-model.md section 9: the test-side fixture class. */
@Serializable
data class BenefitsFixture(
    val name: String,
    val description: String,
    @SerialName("as_of") @Serializable(with = LocalDateIso::class) val asOf: LocalDate,
    val catalog: CatalogSnapshot,
    val instruments: List<Instrument>,
    @SerialName("statement_days") val statementDays: Map<InstrumentId, Int>,
    val events: List<Event>,
    val expected: EntitlementState,
)

/**
 * The contract of phone-data-model.md: every benefits fixture, the sample snapshot and every template object
 * decodes into the core-model types and re-encodes to the same JSON.
 */
class FixtureRoundTripTest {
    private val fixtures = File(requireNotNull(System.getProperty("fixtures.dir")) { "fixtures.dir not set" })

    private fun files(sub: String): List<File> =
        fixtures.resolve(sub).listFiles { f -> f.name.endsWith(".json") }.orEmpty().sortedBy { it.name }

    private fun <T> assertRoundTrip(serializer: KSerializer<T>, json: JsonElement) {
        val decoded = CoreJson.decodeFromJsonElement(serializer, json)
        val reencoded = CoreJson.encodeToJsonElement(serializer, decoded)
        assertEquals(json, reencoded)
        assertEquals(decoded, CoreJson.decodeFromJsonElement(serializer, reencoded))
    }

    @TestFactory
    fun benefitsFixtures(): List<DynamicTest> {
        val all = files("benefits")
        assertTrue(all.isNotEmpty(), "no benefits fixtures under $fixtures")
        return all.map { f ->
            DynamicTest.dynamicTest(f.name) {
                assertRoundTrip(BenefitsFixture.serializer(), CoreJson.parseToJsonElement(f.readText()))
            }
        }
    }

    @TestFactory
    fun templateObjects(): List<DynamicTest> {
        val all = files("templates")
        assertTrue(all.isNotEmpty(), "no template fixtures under $fixtures")
        return all.flatMap { f ->
            val root = CoreJson.parseToJsonElement(f.readText()).jsonObject
            root["templates"]!!.jsonArray.mapIndexed { i, t ->
                DynamicTest.dynamicTest("${f.name}#$i") { assertRoundTrip(SmsTemplate.serializer(), t) }
            }
        }
    }

    @TestFactory
    fun catalogSnapshots(): List<DynamicTest> =
        listOf("sample-snapshot.json", "sample-snapshot.tampered.json")
            .map { fixtures.resolve("catalog/$it") }
            .filter { it.exists() }
            .map { f ->
                DynamicTest.dynamicTest(f.name) {
                    assertRoundTrip(CatalogSnapshot.serializer(), CoreJson.parseToJsonElement(f.readText()))
                }
            }

    @TestFactory
    fun signatureEnvelope(): List<DynamicTest> =
        listOf(fixtures.resolve("catalog/sample-snapshot.sig.json")).filter { it.exists() }.map { f ->
            DynamicTest.dynamicTest(f.name) {
                val json = CoreJson.parseToJsonElement(f.readText())
                assertTrue(json is JsonObject)
                assertRoundTrip(SignatureEnvelope.serializer(), json)
            }
        }
}
