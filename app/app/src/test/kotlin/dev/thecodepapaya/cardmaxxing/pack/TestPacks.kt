package dev.thecodepapaya.cardmaxxing.pack

import dev.thecodepapaya.cardmaxxing.core.model.catalog.CatalogSnapshot
import dev.thecodepapaya.cardmaxxing.core.model.catalog.Issuer
import dev.thecodepapaya.cardmaxxing.core.model.catalog.Sender
import dev.thecodepapaya.cardmaxxing.core.model.pack.BundledPack
import dev.thecodepapaya.cardmaxxing.core.model.serialization.CoreJson
import dev.thecodepapaya.cardmaxxing.core.model.template.SmsTemplate
import dev.thecodepapaya.cardmaxxing.core.parsing.detect.PackedHeaderClasses
import dev.thecodepapaya.cardmaxxing.core.parsing.rules.ParseRules
import dev.thecodepapaya.cardmaxxing.core.parsing.rules.Wording
import dev.thecodepapaya.cardmaxxing.net.CatalogKeys
import dev.thecodepapaya.cardmaxxing.net.Fixtures
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.Signature
import java.security.spec.EdECPrivateKeySpec
import java.security.spec.NamedParameterSpec
import java.util.Base64
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

/**
 * Data packs for tests: the golden one (docs/specs/fixtures/pack) and packs made of its parts and others, signed with the
 * published test key as the scraper signs. Everything is read by the app's own readers.
 */
object TestPacks {
    val golden: Map<PackPart, ByteArray> by lazy { PackPart.entries.associateWith { Fixtures.bytes("pack/parts/${it.file}") } }
    val goldenSigned: ByteArray by lazy { Fixtures.bytes("pack/pack.json") }

    /** The fallback reader over the words the app ships. */
    val wording: Wording by lazy { Wording(ParseRules.parse(BundledPack.read(PackPart.PARSE_RULES.file))) }

    /** The shared sample snapshot with nothing in it. */
    val noCatalog: CatalogSnapshot by lazy {
        Fixtures.snapshot.copy(
            issuers = emptyList(), products = emptyList(), senders = emptyList(), benefitRules = emptyList(),
            cardProgrammes = emptyList(), changelog = emptyList(),
        )
    }

    /** [noCatalog] with [senders] and an issuer for each bank they name. */
    fun catalogOf(senders: List<Sender>): CatalogSnapshot = noCatalog.copy(
        senders = senders,
        issuers = senders.map { it.issuerId }.distinct().map { Issuer(it, it, it, typicalGraceDays = null, citations = Fixtures.snapshot.issuers.first().citations) },
    )

    fun catalogPart(catalog: CatalogSnapshot): ByteArray = CoreJson.encodeToString(CatalogSnapshot.serializer(), catalog).toByteArray()

    fun templatesPart(active: List<SmsTemplate>, withdrawn: Set<String> = emptySet()): ByteArray = buildJsonObject {
        putJsonArray("active") {
            active.sortedBy { it.id }.forEach { add(CoreJson.encodeToJsonElement(SmsTemplate.serializer(), it.copy(scrubbedSample = null, description = null))) }
        }
        put("format", 1)
        putJsonArray("withdrawn") { withdrawn.sorted().forEach { add(it) } }
    }.toString().toByteArray()

    /** The words the app ships, and [add] in the lists it names. */
    fun parseRulesPart(add: Map<String, List<String>>): ByteArray {
        val file = CoreJson.parseToJsonElement(BundledPack.read(PackPart.PARSE_RULES.file).toString(Charsets.UTF_8)).jsonObject
        val lists = file.getValue("lists").jsonObject.mapValues { (name, words) -> JsonArray(words.jsonArray + add[name].orEmpty().map(::JsonPrimitive)) }
        return JsonObject(file + ("lists" to JsonObject(lists))).toString().toByteArray()
    }

    /** [banks]: issuer id to its headers; the id is the name too. */
    fun bankSendersPart(banks: Map<String, Collection<String>>): ByteArray = buildJsonObject {
        put("as_on", "2026-12-25")
        put("format", 1)
        putJsonArray("issuers") {
            banks.toSortedMap().forEach { (id, headers) ->
                addJsonObject {
                    putJsonArray("headers") { headers.sorted().forEach { add(it) } }
                    put("id", id)
                    put("name", id)
                }
            }
        }
    }.toString().toByteArray()

    /**
     * A pack with no bank, no card, no wallet, no template and no header of its own. The merchant, parse and scrub rules are the app's, the
     * code table is the golden pack's. [parts] replace any of them.
     */
    fun parts(
        catalog: CatalogSnapshot = noCatalog,
        templates: List<SmsTemplate> = emptyList(),
        withdrawn: Set<String> = emptySet(),
        banks: Map<String, Collection<String>> = emptyMap(),
        shops: Collection<String> = emptyList(),
        parts: Map<PackPart, ByteArray> = emptyMap(),
    ): Map<PackPart, ByteArray> = golden + mapOf(
        PackPart.CATALOG to catalogPart(catalog),
        PackPart.TEMPLATES to templatesPart(templates, withdrawn),
        PackPart.BANK_SENDERS to bankSendersPart(banks),
        PackPart.WALLETS to """{"format":1,"providers":[]}""".toByteArray(),
        PackPart.SENDER_HEADERS to PackedHeaderClasses.write(shops, 2026_12_25),
        PackPart.MERCHANT_RULES to BundledPack.read(PackPart.MERCHANT_RULES.file),
        PackPart.PARSE_RULES to BundledPack.read(PackPart.PARSE_RULES.file),
        PackPart.SCRUB_RULES to BundledPack.read(PackPart.SCRUB_RULES.file),
    ) + parts

    fun pack(version: Long = 1, parts: Map<PackPart, ByteArray> = parts()): Pack =
        runBlocking { Pack.of(PackManifest.read(manifest(version, parts))) { part, _ -> parts[part] } }

    /** The manifest of [parts] as the scraper writes it, with [edit] made to it. */
    fun manifest(version: Long, parts: Map<PackPart, ByteArray>, edit: (JsonObject) -> Map<String, JsonElement> = { it }): ByteArray {
        val plain = buildJsonObject {
            put("created_at", "2026-12-26T00:00:00Z")
            put("format", 1)
            put("parts", buildJsonArray { parts.toSortedMap(compareBy { it.id }).forEach { (part, bytes) -> add(entry(part.id, bytes)) } })
            put("version", version)
        }
        return JsonObject(edit(plain)).toString().toByteArray()
    }

    fun entry(name: String, bytes: ByteArray, format: Int = 1): JsonObject = buildJsonObject {
        put("format", format)
        put("name", name)
        put("sha256", Pack.sha256(bytes))
        put("size", bytes.size)
    }

    fun signed(version: Long, parts: Map<PackPart, ByteArray>): ByteArray = sign(manifest(version, parts))

    /** The signed file for [manifest]. */
    fun sign(manifest: ByteArray): ByteArray {
        val signature = Signature.getInstance("Ed25519").run {
            initSign(testKey)
            update(MessageDigest.getInstance("SHA-256").digest(manifest))
            sign()
        }
        return buildJsonObject {
            put("algorithm", "ed25519-sha256")
            put("format", 1)
            put("key_id", CatalogKeys.TEST_KEY_ID)
            put("manifest", manifest.toString(Charsets.UTF_8))
            put("signature", Base64.getEncoder().encodeToString(signature))
        }.toString().toByteArray()
    }

    private val testKey by lazy {
        val seed = CoreJson.parseToJsonElement(Fixtures.bytes("catalog/test-signing-key.json").toString(Charsets.UTF_8)).jsonObject.getValue("private_seed_base64")
        KeyFactory.getInstance("Ed25519").generatePrivate(EdECPrivateKeySpec(NamedParameterSpec.ED25519, Base64.getDecoder().decode((seed as JsonPrimitive).content)))
    }
}
