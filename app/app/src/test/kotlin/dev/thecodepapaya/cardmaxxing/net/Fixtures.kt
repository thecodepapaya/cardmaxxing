package dev.thecodepapaya.cardmaxxing.net

import dev.thecodepapaya.cardmaxxing.core.model.catalog.SignatureEnvelope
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
    val tamperedBytes: ByteArray get() = bytes("catalog/sample-snapshot.tampered.json")
    val envelopeJson: String get() = bytes("catalog/sample-snapshot.sig.json").toString(Charsets.UTF_8)
    val envelope: SignatureEnvelope get() = CoreJson.decodeFromString(SignatureEnvelope.serializer(), envelopeJson)

    val testKeys: CatalogKeys = CatalogKeys.forBuild("", "", allowTestKey = true)
}
