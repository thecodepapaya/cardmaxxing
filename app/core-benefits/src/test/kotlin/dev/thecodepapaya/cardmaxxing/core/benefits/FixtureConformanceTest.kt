package dev.thecodepapaya.cardmaxxing.core.benefits

import dev.thecodepapaya.cardmaxxing.core.model.EntitlementState
import dev.thecodepapaya.cardmaxxing.core.model.Instrument
import dev.thecodepapaya.cardmaxxing.core.model.catalog.CatalogSnapshot
import dev.thecodepapaya.cardmaxxing.core.model.serialization.CoreJson
import java.time.LocalDate
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestFactory

/** The files 01 to 18 in docs/specs/fixtures/benefits must be reproduced exactly, explanations included. */
class FixtureConformanceTest {
    private val engine = DefaultBenefitsEngine()

    @Test
    fun `all fixture files are present`() {
        assertEquals(18, Fixtures.files().size, "found ${Fixtures.files().map { it.name }}")
        assertTrue(Fixtures.later().size >= 14, "found ${Fixtures.later().map { it.name }}")
    }

    @TestFactory
    fun fixtures(): List<DynamicTest> = Fixtures.files().map { file ->
        DynamicTest.dynamicTest(file.nameWithoutExtension) {
            val f = Fixtures.load(file)
            val actual = engine.evaluate(f.catalog, f.instruments, f.statementDays, f.events, f.asOf)
            // Compare the JSON form first: on failure the diff is readable.
            assertEquals(encode(f.expected), encode(actual), f.description)
            assertEquals(f.expected, actual)
        }
    }

    /** A catalog with the later shapes may reach this app: what the engine cannot state it leaves out, and it never fails. */
    @TestFactory
    fun laterShapes(): List<DynamicTest> = Fixtures.later().map { file ->
        DynamicTest.dynamicTest(file.nameWithoutExtension) {
            val f = CoreJson.parseToJsonElement(file.readText()).jsonObject
            val catalog = CoreJson.decodeFromJsonElement(CatalogSnapshot.serializer(), f.getValue("catalog"))
            val instruments = CoreJson.decodeFromJsonElement(ListSerializer(Instrument.serializer()), f.getValue("instruments"))
            val shown = engine.evaluate(catalog, instruments, emptyMap(), emptyList(), LocalDate.parse(f.getValue("as_of").jsonPrimitive.content))
            val rules = catalog.benefitRules.associateBy { it.id }
            for (e in shown.entitlements) {
                val r = rules.getValue(e.ruleId)
                assertTrue(r.period != null && !r.unlimited && r.quotaLimit == null && r.spendRegion == null && r.spendGate?.months == null, r.id)
            }
        }
    }

    private fun encode(s: EntitlementState): String {
        val pretty = kotlinx.serialization.json.Json(CoreJson) { prettyPrint = true }
        return pretty.encodeToString(EntitlementState.serializer(), s)
    }
}
