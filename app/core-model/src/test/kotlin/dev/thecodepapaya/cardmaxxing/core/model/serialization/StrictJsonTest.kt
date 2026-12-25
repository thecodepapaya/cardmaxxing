package dev.thecodepapaya.cardmaxxing.core.model.serialization

import dev.thecodepapaya.cardmaxxing.core.model.catalog.SpendCategory
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

/** data-pack.md section 3, "Reading JSON". */
class StrictJsonTest {
    private fun refused(text: String) = refused(text.toByteArray())
    private fun refused(bytes: ByteArray) =
        assertThrows(IllegalArgumentException::class.java, { StrictJson.parse(bytes) }, bytes.toString(Charsets.UTF_8).take(60))

    @Test
    fun `it reads what the ordinary parser reads`() {
        for (text in listOf("{}", "[]", " [ 1 , -2 , 0 ] ", """{"a":{"b":[true,false,null]},"c":"é \u20b9 \"\\\/\b\f\n\r\t 😀 \ud83d\ude00"}""", "9007199254740991")) {
            assertEquals(Json.parseToJsonElement(text), StrictJson.parse(text.toByteArray()), text)
        }
        StrictJson.parse(("[".repeat(32) + "]".repeat(32)).toByteArray())
    }

    @Test
    fun `it refuses what the scraper and the server refuse`() {
        listOf(
            "", " ", "{", "[1", "[1,]", "{\"a\":1,}", "{\"a\" 1}", "[1] 2", "nul", "abc", "'a'", "{a:1}", "// c\n1",
            "{\"a\":1,\"a\":2}", "{\"é\":1}",
            "1.0", "1e3", "-", "01", "+1", "NaN", "9007199254740992", "-9007199254740992", "99999999999999999999",
            "\"\n\"", "\"\\x\"", "\"\\u12\"", "\"\\ud83d\"", "\"\\ude00\"", "\"a",
            "[".repeat(33) + "]".repeat(33),
        ).forEach(::refused)
        refused(byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + "{}".toByteArray())
        refused(byteArrayOf('"'.code.toByte(), 0xC3.toByte(), '"'.code.toByte()))
    }

    @Test
    fun `decoding takes no property too many, too few or of another type`() {
        fun decode(text: String) = StrictJson.decode(SpendCategory.serializer(), text.toByteArray())
        assertEquals(SpendCategory("fuel", "Fuel"), decode("""{"id":"fuel","name":"Fuel"}"""))
        for (text in listOf("""{"id":"fuel"}""", """{"id":"fuel","name":"Fuel","x":1}""", """{"id":"fuel","name":1}""", """{"id":"fuel","name":null}""", "[]")) {
            assertThrows(IllegalArgumentException::class.java, { decode(text) }, text)
        }
    }
}
