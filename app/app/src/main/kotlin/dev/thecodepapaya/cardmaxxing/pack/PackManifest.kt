package dev.thecodepapaya.cardmaxxing.pack

import dev.thecodepapaya.cardmaxxing.core.model.serialization.StrictJson
import dev.thecodepapaya.cardmaxxing.net.CatalogKeys
import dev.thecodepapaya.cardmaxxing.net.Ed25519
import java.security.MessageDigest
import java.time.Instant
import java.time.format.DateTimeParseException
import java.util.Base64
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.longOrNull

/** A pack that breaks data-pack.md and is refused whole. [reason] is one of the fixed words the scraper uses too; the message never quotes content. */
class PackException(val reason: String, detail: String, cause: Throwable? = null) : Exception("$reason: $detail", cause)

/** The eleven parts (data-pack.md section 2) with their size limits. This app reads format 1 of each. */
enum class PackPart(val id: String, val file: String, val maxBytes: Int) {
    BANK_SENDERS("bank_senders", "bank_senders.json", 64 * 1024),
    CATALOG("catalog", "catalog.json", 8 * 1024 * 1024),
    FX_RATES("fx_rates", "fx_rates.json", 256 * 1024),
    LOUNGES("lounges", "lounges.json", 1024 * 1024),
    MCC("mcc", "mcc.json", 128 * 1024),
    MERCHANT_RULES("merchant_rules", "merchant_rules.json", 256 * 1024),
    PARSE_RULES("parse_rules", "parse_rules.json", 64 * 1024),
    SCRUB_RULES("scrub_rules", "scrub_rules.json", 64 * 1024),
    SENDER_HEADERS("sender_headers", "sender_headers.bin", 1024 * 1024),
    TEMPLATES("templates", "templates.json", 1024 * 1024),
    WALLETS("wallets", "wallets.json", 64 * 1024),
    ;

    val formats: Set<Long> get() = setOf(1)
}

data class PackEntry(val name: String, val format: Long, val sha256: String, val size: Long)

/** What a pack is made of: its version, when it was made and the parts by hash. */
class PackManifest private constructor(val version: Long, val createdAt: Instant, val entries: List<PackEntry>) {

    /** For each part the entry with the highest format this app reads (section 4), with the size limits checked. */
    fun select(): Map<PackPart, PackEntry> {
        val chosen = PackPart.entries.associateWith { part ->
            val entry = entries.filter { it.name == part.id && it.format in part.formats }.maxByOrNull { it.format }
                ?: throw PackException("missing_part", "no ${part.id} this app reads")
            if (entry.size > part.maxBytes) throw PackException("too_large", "${part.id}: ${entry.size} bytes")
            entry
        }
        if (chosen.values.sumOf { it.size } > MAX_PARTS_BYTES) throw PackException("too_large", "all parts together")
        return chosen
    }

    companion object {
        const val MAX_SIGNED_BYTES = 64 * 1024
        private const val MAX_PARTS_BYTES = 10 * 1024 * 1024
        private const val ALGORITHM = "ed25519-sha256"
        private val SIGNED_KEYS = setOf("algorithm", "format", "key_id", "manifest", "signature")
        private val TIME = Regex("(?!0000)[0-9]{4}-[0-9]{2}-[0-9]{2}T([01][0-9]|2[0-3]):[0-5][0-9]:[0-5][0-9]Z")
        private val HASH = Regex("[0-9a-f]{64}")

        /**
         * The manifest in the signed file (section 3), once its signature has verified with one of [keys]. Nothing in the
         * manifest is read before that.
         */
        fun verify(signed: ByteArray, keys: CatalogKeys): PackManifest {
            if (signed.size > MAX_SIGNED_BYTES) throw PackException("too_large", "signed manifest: ${signed.size} bytes")
            val file = parse(signed, "not_json") as? JsonObject
            if (file?.keys != SIGNED_KEYS || file["format"].integer() != 1L) throw PackException("signed_file", "not a signed manifest of format 1")
            fun text(key: String) = file[key].text() ?: throw PackException("signed_file", "$key is not a string")
            val manifest = text("manifest").toByteArray()
            val signature = text("signature")
            if (text("algorithm") != ALGORITHM) throw PackException("algorithm", "unknown algorithm")
            val key = keys.publicKey(text("key_id")) ?: throw PackException("key_id", "no such key in this app")
            val raw = try {
                Base64.getDecoder().decode(signature).takeIf { Base64.getEncoder().encodeToString(it) == signature }
            } catch (e: IllegalArgumentException) {
                null
            }
            val digest = MessageDigest.getInstance("SHA-256").digest(manifest)
            if (raw == null || !Ed25519.verify(key, digest, raw)) throw PackException("signature", "the signature does not verify")
            return read(manifest)
        }

        /** Decodes a manifest. Properties and entries this app does not know are ignored (section 4). */
        fun read(manifest: ByteArray): PackManifest {
            fun refuse(why: String): Nothing = throw PackException("manifest", why)
            if (manifest.any { it < 0 }) refuse("not ASCII")
            val doc = parse(manifest, "manifest") as? JsonObject ?: refuse("not an object")
            if (doc["format"].integer() != 1L) refuse("unknown format")
            val version = doc["version"].integer()?.takeIf { it >= 1 } ?: refuse("version out of range")
            val createdAt = try {
                doc["created_at"].text()?.takeIf(TIME::matches)?.let(Instant::parse)
            } catch (e: DateTimeParseException) {
                null
            } ?: refuse("created_at is not a time")
            val entries = (doc["parts"] as? JsonArray ?: refuse("no parts")).map { e ->
                val o = e as? JsonObject ?: refuse("an entry is not an object")
                PackEntry(
                    name = o["name"].text() ?: refuse("an entry has no name"),
                    format = o["format"].integer()?.takeIf { it >= 1 } ?: refuse("an entry has no format"),
                    sha256 = o["sha256"].text()?.takeIf(HASH::matches) ?: refuse("an entry has no hash"),
                    size = o["size"].integer()?.takeIf { it >= 1 } ?: refuse("an entry has no size"),
                )
            }
            if (entries.distinctBy { it.name to it.format }.size != entries.size) refuse("a part is listed twice in one format")
            return PackManifest(version, createdAt, entries)
        }

        private fun parse(bytes: ByteArray, reason: String): JsonElement = try {
            StrictJson.parse(bytes)
        } catch (e: IllegalArgumentException) {
            throw PackException(reason, e.message.orEmpty())
        }

        private fun JsonElement?.text(): String? = (this as? JsonPrimitive)?.takeIf { it.isString }?.content
        private fun JsonElement?.integer(): Long? = (this as? JsonPrimitive)?.takeIf { !it.isString }?.longOrNull
    }
}
