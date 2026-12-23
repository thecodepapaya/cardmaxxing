package dev.thecodepapaya.cardmaxxing.net

import java.util.Base64

/**
 * The Ed25519 public keys the app accepts for catalog snapshots, by key id (catalog-schema.md section 6, step 2).
 * More than one key may be shipped to allow rotation. Keys come from build config; nothing is fetched at run time.
 */
class CatalogKeys private constructor(private val keys: Map<String, ByteArray>) {

    fun publicKey(keyId: String): ByteArray? = keys[keyId]?.copyOf()

    val keyIds: Set<String> get() = keys.keys

    companion object {
        /** Key id of the published test key pair in docs/specs/fixtures/catalog. Never accepted by a release build. */
        const val TEST_KEY_ID = "test-2026-01"

        /** Raw public key of [TEST_KEY_ID] (docs/specs/fixtures/catalog/test-signing-key.json). */
        const val TEST_PUBLIC_KEY_BASE64 = "rfL/sxersEFvXr6Kdoo4YglODHBHcsRXqV9ZWrHLEbE="

        private val TEST_PUBLIC_KEY: ByteArray = Base64.getDecoder().decode(TEST_PUBLIC_KEY_BASE64)

        private val KEY_ID = Regex("^[A-Za-z0-9._-]{1,64}$")

        /**
         * Builds the key set from base64 raw 32-byte public keys. [allowTestKey] must be false in release builds:
         * the test key id is then refused even if it was configured by mistake.
         */
        fun of(keysBase64: Map<String, String>, allowTestKey: Boolean): CatalogKeys {
            val decoded = LinkedHashMap<String, ByteArray>()
            for ((id, b64) in keysBase64) {
                require(KEY_ID.matches(id)) { "bad key id" }
                require(allowTestKey || id != TEST_KEY_ID) { "the test catalog key is not allowed in this build" }
                val raw = Base64.getDecoder().decode(b64.trim())
                require(raw.size == Ed25519.PUBLIC_KEY_BYTES) { "catalog public key for $id is not 32 bytes" }
                require(allowTestKey || !raw.contentEquals(TEST_PUBLIC_KEY)) {
                    "the test catalog key is not allowed in this build, under any key id"
                }
                decoded[id] = raw
            }
            return CatalogKeys(decoded)
        }

        /**
         * Parses the build's key list, BuildConfig.CATALOG_KEYS (Gradle property ccCatalogKeys, see app/README.md):
         * `keyId=base64` pairs separated by commas, semicolons or whitespace. A base64 key may end in `=` padding;
         * only the first `=` of a pair separates id from key. Throws [IllegalArgumentException] on a malformed list.
         */
        fun parseSpec(spec: String): Map<String, String> {
            val pairs = LinkedHashMap<String, String>()
            for (item in spec.split(',', ';', ' ', '\n', '\t', '\r').map { it.trim() }.filter { it.isNotEmpty() }) {
                val eq = item.indexOf('=')
                require(eq > 0 && eq < item.length - 1) { "catalog key entry is not keyId=base64" }
                val id = item.substring(0, eq)
                require(pairs.put(id, item.substring(eq + 1)) == null) { "catalog key id $id is listed twice" }
            }
            return pairs
        }

        /**
         * The keys for this build from BuildConfig.CATALOG_KEYS ([parseSpec]). Two keys may be listed while a new
         * signing key is rolled out. A build that refuses the test key ([allowTestKey] false: release) must list at
         * least one key; the Gradle build already refuses to package such a release.
         */
        fun forBuild(spec: String, allowTestKey: Boolean): CatalogKeys {
            val pairs = parseSpec(spec)
            require(allowTestKey || pairs.isNotEmpty()) {
                "release build has no catalog public key configured (BuildConfig.CATALOG_KEYS); it would reject every snapshot"
            }
            return of(pairs, allowTestKey)
        }

        /**
         * The keys for this build: the production key from build config (if configured) plus, only when
         * [allowTestKey], the published test key.
         */
        fun forBuild(productionKeyId: String, productionKeyBase64: String, allowTestKey: Boolean): CatalogKeys {
            require(allowTestKey || (productionKeyId.isNotBlank() && productionKeyBase64.isNotBlank())) {
                "release build has no catalog public key configured (CATALOG_KEY_ID / CATALOG_PUBLIC_KEY); " +
                    "it would reject every snapshot"
            }
            val map = LinkedHashMap<String, String>()
            if (productionKeyId.isNotBlank() && productionKeyBase64.isNotBlank()) map[productionKeyId] = productionKeyBase64
            if (allowTestKey) map[TEST_KEY_ID] = TEST_PUBLIC_KEY_BASE64
            return of(map, allowTestKey)
        }
    }
}
