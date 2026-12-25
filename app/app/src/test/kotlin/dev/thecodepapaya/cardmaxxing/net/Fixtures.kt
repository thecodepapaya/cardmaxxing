package dev.thecodepapaya.cardmaxxing.net

import dev.thecodepapaya.cardmaxxing.core.model.catalog.CatalogSnapshot
import dev.thecodepapaya.cardmaxxing.core.model.serialization.CoreJson
import java.io.File

/** Shared contract fixtures in docs/specs/fixtures (synthetic data only). */
object Fixtures {
    val dir: File by lazy {
        System.getProperty("fixtures.dir")?.let(::File)?.takeIf { it.isDirectory }
            ?: generateSequence(File("").absoluteFile) { it.parentFile }
                .map { File(it, "docs/specs/fixtures") }
                .first { it.isDirectory }
    }

    fun bytes(path: String): ByteArray = File(dir, path).readBytes()

    val snapshotBytes: ByteArray get() = bytes("catalog/sample-snapshot.json")
    val snapshot: CatalogSnapshot by lazy { CoreJson.decodeFromString(CatalogSnapshot.serializer(), snapshotBytes.toString(Charsets.UTF_8)) }

    val testKeys: CatalogKeys = CatalogKeys.of(mapOf(CatalogKeys.TEST_KEY_ID to CatalogKeys.TEST_PUBLIC_KEY_BASE64), allowTestKey = true)
}

/** Synthetic template records as the API sends them; no real bank text. */
object Templates {
    fun json(id: String, version: Long, status: String = "active", pattern: String = "^Paid Rs\\\\.(?<amt>[0-9,]+) card (?<card>[0-9]{4})$", senders: String = "\"TSTBNK\"") = """
        {"format_version":1,"id":"$id","version":$version,"senders":[$senders],"event_type":"spend","rail":"card",
         "funding_source":"credit_card","pattern":"$pattern",
         "fields":{"amount":{"group":"amt"},"card_last4":{"group":"card"}},
         "priority":100,"status":"$status","origin":"curated"}
    """.trimIndent()
}
