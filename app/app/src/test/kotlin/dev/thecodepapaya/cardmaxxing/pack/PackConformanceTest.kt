package dev.thecodepapaya.cardmaxxing.pack

import dev.thecodepapaya.cardmaxxing.core.merchant.DefaultMerchantNormaliser
import dev.thecodepapaya.cardmaxxing.core.model.serialization.CoreJson
import dev.thecodepapaya.cardmaxxing.net.CatalogKeys
import dev.thecodepapaya.cardmaxxing.net.Fixtures
import java.time.Instant
import java.time.LocalDate
import java.util.Base64
import kotlin.time.measureTime
import kotlin.time.measureTimedValue
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** The golden pack, docs/specs/fixtures/pack/README.md: this reader accepts and refuses what the scraper's does. */
class PackConformanceTest {
    private val keys = Fixtures.testKeys
    private val golden = TestPacks.golden

    private fun read(signed: ByteArray, parts: (PackPart) -> ByteArray? = golden::get): Pack =
        runBlocking { Pack.of(PackManifest.verify(signed, keys)) { part, _ -> parts(part) } }.check()

    private fun refused(reason: String, what: String = reason, read: () -> Unit) =
        assertEquals(what, reason, assertThrows(what, PackException::class.java) { read() }.reason)

    /** Changes one property of the signed file. */
    private fun file(key: String, value: JsonPrimitive?): ByteArray {
        val tree = CoreJson.parseToJsonElement(TestPacks.goldenSigned.toString(Charsets.UTF_8)).jsonObject
        return JsonObject(if (value == null) tree - key else tree + (key to value)).toString().toByteArray()
    }

    @Test
    fun `the golden pack verifies and says what its README says`() {
        val pack = read(TestPacks.goldenSigned)
        assertEquals("2026-12-25T21:40:05Z", pack.createdAt.toString())
        assertEquals(3, pack.senderHeaders.size)
        for (key in listOf("ACMESH", "ORCHSC", "ZEDHSP")) assertTrue(key, pack.senderHeaders.classOf(key) != null)
        assertNull(pack.senderHeaders.classOf("NWBTXN"))
        assertEquals(mapOf("LKSALT" to "lsb", "NWBALT" to "nwb", "NWBTXN" to "nwb"), pack.bankSenders.issuers)
        assertEquals(listOf("nwb-cc-spend-v1"), pack.templates.active.map { it.id })
        assertEquals(setOf("nwb-cc-spend-old"), pack.templates.withdrawn)
        assertEquals(128L, pack.catalog.snapshotVersion)

        fun rate(currency: String, day: String) = pack.fxRates.latest(currency, LocalDate.parse(day))?.let { it.micros to it.on.toString() }
        assertEquals(94_000_000L to "2026-12-24", rate("USD", "2026-12-24"))
        assertEquals(94_000_000L to "2026-12-24", rate("USD", "2026-12-31"))
        assertNull(rate("USD", "2027-01-01"))
        assertEquals(99_000_000L to "2026-12-23", rate("EUR", "2026-12-24"))

        assertEquals(listOf("blr-t1-sky-lounge", "blr-t2-intl-horizon", "del-t3-cedar-lounge", "ndls-railrest"), pack.lounges.lounges.map { it.id })
        assertEquals(listOf("Bengaluru", "Bengaluru", "New Delhi", "New Delhi"), pack.lounges.lounges.map { pack.lounges.place(it).city })
        assertEquals(4, pack.lounges.programmes.size)
        assertTrue(pack.catalog.cardProgrammes.isNotEmpty() && pack.lounges.programmes.map { it.id }.containsAll(pack.catalog.cardProgrammes.map { it.programmeId }))

        fun code(code: String) = pack.mcc.lookup(code)?.let { it.category to it.main }
        assertEquals("fuel" to true, code("5541"))
        assertEquals("dining" to false, code("5814"))
        assertEquals(null to false, code("8999"))
        assertEquals("travel" to false, code("3150"))
        assertNull(code("9999"))

        assertEquals(listOf("lantern-cash", "orchard-money"), pack.wallets.providersFor("SHPPAY").map { it.id })
        assertEquals("Orchard Money", pack.wallets.match("SHPPAY", "Rs 40 added to Orchard Money")?.name)

        val spend = "Rs 500 spent on Card XX4321 at ACME STORE"
        val read = pack.wording.structural.extract(spend, Instant.parse("2026-12-24T10:00:00Z"), pack.wording.detector.detect("NWBANK", spend).type)
        assertEquals(listOf("500", "4321", "ACME STORE"), read?.fields?.map { it.raw })
    }

    @Test
    fun `a pack signed here is signed as the scraper signs`() {
        val manifest = CoreJson.parseToJsonElement(TestPacks.goldenSigned.toString(Charsets.UTF_8)).jsonObject.getValue("manifest") as JsonPrimitive
        assertArrayEquals(TestPacks.goldenSigned.toString(Charsets.UTF_8).trim().toByteArray(), TestPacks.sign(manifest.content.toByteArray()))
    }

    @Test
    fun `another key, a tampered manifest and every changed bit of the signature are refused`() {
        val other = CatalogKeys.of(mapOf("prod-1" to CatalogKeys.TEST_PUBLIC_KEY_BASE64), allowTestKey = true)
        refused("key_id") { PackManifest.verify(TestPacks.goldenSigned, other) }
        val wrong = CatalogKeys.of(mapOf(CatalogKeys.TEST_KEY_ID to Base64.getEncoder().encodeToString(ByteArray(32) { 9 })), allowTestKey = true)
        refused("signature") { PackManifest.verify(TestPacks.goldenSigned, wrong) }
        refused("signature") { read(Fixtures.bytes("pack/pack.tampered.json")) }

        val tree = CoreJson.parseToJsonElement(TestPacks.goldenSigned.toString(Charsets.UTF_8)).jsonObject
        val signature = Base64.getDecoder().decode((tree.getValue("signature") as JsonPrimitive).content)
        for (bit in 0 until signature.size * 8) {
            val bad = signature.copyOf().also { it[bit / 8] = (it[bit / 8].toInt() xor (1 shl (bit % 8))).toByte() }
            refused("signature", "bit $bit") { read(file("signature", JsonPrimitive(Base64.getEncoder().encodeToString(bad)))) }
        }
    }

    @Test
    fun `a signed file of another shape is refused`() {
        refused("not_json") { read("{".toByteArray()) }
        refused("not_json") { read(TestPacks.goldenSigned + '}'.code.toByte()) }
        refused("too_large") { read(TestPacks.goldenSigned + ByteArray(64 * 1024) { ' '.code.toByte() }) }
        refused("signed_file") { read("[]".toByteArray()) }
        refused("signed_file") { read(file("format", JsonPrimitive(2))) }
        refused("signed_file") { read(file("format", JsonPrimitive("1"))) }
        refused("signed_file") { read(file("more", JsonPrimitive(1))) }
        refused("signed_file") { read(file("key_id", null)) }
        refused("signed_file") { read(file("manifest", JsonPrimitive(1))) }
        refused("algorithm") { read(file("algorithm", JsonPrimitive("ed25519"))) }
        refused("signature") { read(file("signature", JsonPrimitive("not base64"))) }
    }

    @Test
    fun `a part with one byte changed, added or missing is refused, and so is a part that is not there`() {
        for (part in PackPart.entries) {
            val bytes = golden.getValue(part)
            fun with(changed: ByteArray?) = { read(TestPacks.goldenSigned) { if (it == part) changed else golden[it] }; Unit }
            refused("sha256", part.id, with(bytes.copyOf().also { it[it.size / 2] = (it[it.size / 2].toInt() xor 1).toByte() }))
            refused("size", part.id, with(bytes + 0))
            refused("size", part.id, with(bytes.copyOf(bytes.size - 1)))
            refused("missing_part", part.id, with(null))
        }
    }

    private fun manifest(edit: (JsonObject) -> Map<String, JsonElement>) = TestPacks.sign(TestPacks.manifest(5, golden, edit))

    @Test
    fun `what a later pack adds is ignored and what this app needs must be there`() {
        fun parts(m: JsonObject) = m.getValue("parts").jsonArray
        val later = TestPacks.entry("golf_courses", ByteArray(3))
        val second = TestPacks.entry("mcc", ByteArray(3), format = 2)
        assertEquals(5L, read(manifest { it + ("parts" to JsonArray(parts(it) + later + second)) + ("more" to JsonPrimitive(1)) }).version)
        for (part in PackPart.entries) {
            val without = manifest { m -> m + ("parts" to JsonArray(parts(m).filterNot { (it.jsonObject.getValue("name") as JsonPrimitive).content == part.id })) }
            refused("missing_part", part.id) { read(without) }
        }
        refused("manifest") { read(manifest { it + ("parts" to JsonArray(parts(it) + parts(it).first())) }) }
    }

    @Test
    fun `a manifest that breaks a rule is refused though it is signed`() {
        fun bad(key: String, value: JsonPrimitive) = refused("manifest", "$key $value") { read(manifest { it + (key to value) }) }
        bad("format", JsonPrimitive(2))
        bad("version", JsonPrimitive(0))
        bad("version", JsonPrimitive("5"))
        bad("version", JsonPrimitive(9007199254740992L))
        bad("created_at", JsonPrimitive("2026-02-30T00:00:00Z"))
        bad("created_at", JsonPrimitive("2026-12-26T00:00:00+05:30"))
        bad("created_at", JsonPrimitive("2026-12-26T00:00:00.5Z"))
        bad("more", JsonPrimitive("₹"))
        bad("parts", JsonPrimitive("none"))
        val big = TestPacks.manifest(5, golden).toString(Charsets.UTF_8).replace("\"size\":741", "\"size\":${128 * 1024 + 1}")
        refused("too_large") { read(TestPacks.sign(big.toByteArray())) }
    }

    @Test
    fun `a part that breaks its own rules refuses the whole pack`() {
        fun bad(part: PackPart, bytes: ByteArray) = refused("part", "$part") { read(TestPacks.signed(5, golden + (part to bytes))) { if (it == part) bytes else golden[it] } }
        fun edited(part: PackPart, from: String, to: String) = golden.getValue(part).toString(Charsets.UTF_8)
            .also { assertTrue("$part: $from", Regex(from).containsMatchIn(it)) }.replaceFirst(Regex(from), Regex.escapeReplacement(to)).toByteArray()
        for (part in PackPart.entries) {
            bad(part, "{}".toByteArray())
            bad(part, "x".toByteArray())
            if (part != PackPart.SENDER_HEADERS && part != PackPart.CATALOG && part != PackPart.SCRUB_RULES) bad(part, edited(part, "\"format\":\\s*1", "\"format\":2"))
        }
        bad(PackPart.CATALOG, edited(PackPart.CATALOG, "\"snapshot_version\":\\s*128", "\"snapshot_version\":\"128\""))
        bad(PackPart.CATALOG, edited(PackPart.CATALOG, "\"schema_version\":\\s*1", "\"schema_version\":2"))
        bad(PackPart.SCRUB_RULES, edited(PackPart.SCRUB_RULES, "\"reject_match\"", "\"reject_fuzzy\""))
        bad(PackPart.SCRUB_RULES, edited(PackPart.SCRUB_RULES, "\\[0-9]\\{4}", "[0-9"))
        bad(PackPart.PARSE_RULES, edited(PackPart.PARSE_RULES, "\"spent\"", "\"spent.*\""))
        bad(PackPart.PARSE_RULES, edited(PackPart.PARSE_RULES, "\"spent\"", "\"your card\""))
        bad(PackPart.PARSE_RULES, edited(PackPart.PARSE_RULES, "\"money_out\"", "\"money_away\""))
        bad(PackPart.SCRUB_RULES, """{"format_version":1,"description":"d","pattern_input":[],"rules":[]}""".toByteArray())
    }

    /** `fixtures/pack/mutations.json`: the scraper's tests run it too and must give the same answers. */
    @Test
    fun `this reader accepts and refuses the changed parts the scraper does`() {
        fun change(e: JsonElement, path: List<JsonElement>, value: JsonElement?): JsonElement {
            val key = path.first().jsonPrimitive
            fun next(old: JsonElement?) = if (path.size == 1) value else change(old!!, path.drop(1), value)
            return if (e is JsonArray) JsonArray(e.mapIndexed { i, v -> if (i == key.int) next(v)!! else v })
            else e.jsonObject.let { o -> next(o[key.content])?.let { JsonObject(o + (key.content to it)) } ?: JsonObject(o - key.content) }
        }
        val wrong = CoreJson.parseToJsonElement(Fixtures.bytes("pack/mutations.json").toString(Charsets.UTF_8)).jsonArray.mapNotNull { row ->
            val case = row.jsonObject
            val part = PackPart.entries.first { it.id == case.getValue("part").jsonPrimitive.content }
            val bytes = case["hex"]?.jsonPrimitive?.content?.chunked(2)?.map { it.toInt(16).toByte() }?.toByteArray()
                ?: change(CoreJson.parseToJsonElement(golden.getValue(part).toString(Charsets.UTF_8)), (case["set"] ?: case.getValue("drop")).jsonArray, case["value"])
                    .toString().toByteArray()
            val changed = golden + (part to bytes)
            val refused = runCatching { read(TestPacks.signed(5, changed), changed::get) }.exceptionOrNull()
            assertTrue("$case: $refused", refused == null || (refused as? PackException)?.reason == "part")
            "${part.id}: ${case["case"]} $refused".takeIf { (refused == null) != case.getValue("reads").jsonPrimitive.boolean }
        }
        assertEquals(emptyList<String>(), wrong)
    }

    /** Not a limit on speed, which depends on the machine: it prints what reading the committed parts costs. */
    @Test
    fun `reading the pack in the app takes no part until it is asked for`() {
        val (pack, made) = measureTimedValue { Pack.bundled() }
        val parts: List<Pair<PackPart, (Pack) -> Any>> = listOf(
            PackPart.CATALOG to Pack::catalog, PackPart.TEMPLATES to Pack::templates, PackPart.MERCHANT_RULES to Pack::merchantRules, PackPart.MCC to Pack::mcc, PackPart.FX_RATES to Pack::fxRates, PackPart.LOUNGES to Pack::lounges,
            PackPart.BANK_SENDERS to Pack::bankSenders, PackPart.SENDER_HEADERS to Pack::senderHeaders, PackPart.SCRUB_RULES to Pack::scrubRules, PackPart.WALLETS to Pack::wallets,
            PackPart.PARSE_RULES to Pack::wording,
        )
        val each = parts.associate { (part, read) -> part.id to measureTime { read(pack) } }
        println("bundled pack: manifest $made, $each, together ${each.values.reduce { a, b -> a + b }}")
        assertEquals(PackPart.entries.toSet(), parts.map { it.first }.toSet())
        for ((part, read) in parts) assertSame(part.id, read(pack), read(pack))
    }

    /** The committed pack. Only the readers run: what the catalog and the templates hold changes with every refresh. */
    @Test
    fun `the pack in the app reads whole, matches its manifest, and its merchant rules use the catalog's categories`() {
        val bundled = Pack.bundled().check()
        for (part in PackPart.entries) {
            assertEquals(part.id, bundled.sha256(part), Pack.sha256(bundled.bytes(part)))
            assertEquals(part.id, bundled.entries.getValue(part).size, bundled.bytes(part).size.toLong())
        }
        DefaultMerchantNormaliser.forCatalog(bundled.catalog, bundled.merchantRules)
    }
}
