package dev.thecodepapaya.cardmaxxing.core.benefits

import dev.thecodepapaya.cardmaxxing.core.model.EntitlementState
import dev.thecodepapaya.cardmaxxing.core.model.serialization.CoreJson
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestFactory

/** Every file in docs/specs/fixtures/benefits must be reproduced exactly, explanations included. */
class FixtureConformanceTest {
    private val engine = DefaultBenefitsEngine()

    @Test
    fun `all fixture files are present`() {
        // The README lists 17 cases; more may be added, none may disappear unnoticed.
        assertTrue(Fixtures.files().size >= 17, "found ${Fixtures.files().map { it.name }}")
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

    private fun encode(s: EntitlementState): String {
        val pretty = kotlinx.serialization.json.Json(CoreJson) { prettyPrint = true }
        return pretty.encodeToString(EntitlementState.serializer(), s)
    }
}
