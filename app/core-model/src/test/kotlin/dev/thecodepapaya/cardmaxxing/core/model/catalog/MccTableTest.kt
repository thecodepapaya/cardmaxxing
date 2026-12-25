package dev.thecodepapaya.cardmaxxing.core.model.catalog

import dev.thecodepapaya.cardmaxxing.core.model.pack.BundledPack
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

/** The pack's `mcc` part, data-pack.md section 9. */
class MccTableTest {
    private fun code(code: String, category: String? = "fuel", main: Boolean = false, name: String = "A name") =
        """{"code":"$code","name":"$name","category":${category?.let { "\"$it\"" }},"main":$main}"""

    private fun range(from: String, to: String) = """{"from":"$from","to":"$to","name":"Airline","category":"travel","main":false}"""

    private fun table(vararg codes: String, ranges: List<String> = emptyList(), rest: String = "") =
        MccTable.parse("""{"format":1,"codes":[${codes.joinToString(",")}],"ranges":[${ranges.joinToString(",")}]$rest}""".toByteArray())

    @Test
    fun `a code is its own entry, else its range, else unknown`() {
        val table = table(code("3100", name = "One airline"), code("5541", main = true), ranges = listOf(range("3000", "3350")))
        assertEquals("One airline", table.lookup("3100")?.name)
        assertEquals("Airline", table.lookup("3000")?.name)
        assertEquals("Airline", table.lookup("3350")?.name)
        assertNull(table.lookup("3351"))
        assertEquals(listOf("One airline", "Airline"), table.overlapping("3050", "3100").map { it.name })
        assertEquals(emptyList<MccEntry>(), table.overlapping("3351", "5540"))
    }

    @Test
    fun `a table that breaks a rule is refused`() {
        fun refused(make: () -> MccTable) = assertThrows(IllegalArgumentException::class.java) { make() }
        table(code("8211", "education"), code("8220", "education"), rest = ""","core":{"education":["8211","8220"]}""")
        refused { table() }
        refused { table(code("554")) }
        refused { table(code("5542"), code("5541")) }
        refused { table(code("5541"), code("5541")) }
        refused { table(code("5541", name = "")) }
        refused { table(code("5541", name = "x".repeat(41))) }
        refused { table(code("5541", category = "Fuel")) }
        refused { table(code("5541", category = null, main = true)) }
        refused { table(code("5541"), ranges = listOf(range("3350", "3000"))) }
        refused { table(code("5541"), ranges = listOf(range("3000", "3350"), range("3350", "3400"))) }
        refused { table(code("8211", "education"), rest = ""","core":{"education":["8211"]}""") }
        refused { table(code("8211", "education"), code("8220"), rest = ""","core":{"education":["8211","8220"]}""") }
        refused { table(code("5541"), rest = ""","core":{}""") }
        refused { table(code("5541"), rest = ""","more":1""") }
    }

    @Test
    fun `the bundled table reads`() {
        assertEquals("fuel", MccTable.parse(BundledPack.read("mcc.json")).lookup("5541")?.category)
    }
}
