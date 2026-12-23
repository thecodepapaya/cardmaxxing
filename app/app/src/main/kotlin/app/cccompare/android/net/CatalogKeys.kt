package app.cccompare.android.net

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
