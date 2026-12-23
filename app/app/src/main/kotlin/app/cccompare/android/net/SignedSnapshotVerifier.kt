package app.cccompare.android.net

import app.cccompare.core.model.catalog.CatalogSnapshot
import app.cccompare.core.model.catalog.SignatureEnvelope
import app.cccompare.core.model.serialization.CoreJson
import app.cccompare.core.ports.SnapshotVerification
import app.cccompare.core.ports.SnapshotVerifier
import java.security.MessageDigest
import java.util.Base64
import kotlinx.serialization.SerializationException

/**
 * catalog-schema.md section 6, phone verification steps 1 to 7, in order, rejecting at the first failure.
 * The bytes are never parsed before the signature has verified. Step 8 (atomic swap) belongs to the store.
 */
class SignedSnapshotVerifier(private val keys: CatalogKeys) : SnapshotVerifier {

    override fun verify(bytes: ByteArray, envelope: SignatureEnvelope, installedVersion: Long?): SnapshotVerification {
        // 1. Format and algorithm.
        if (envelope.format != 1) return invalid("unknown envelope format ${envelope.format}")
        if (envelope.algorithm != ALGORITHM) return invalid("unknown algorithm")
        // 2. A key the app ships.
        val publicKey = keys.publicKey(envelope.keyId) ?: return invalid("unknown key id ${envelope.keyId}")
        // 3. Size.
        if (bytes.size.toLong() != envelope.sizeBytes) return invalid("size mismatch")
        // 4. SHA-256.
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        if (!MessageDigest.isEqual(hex(digest).toByteArray(), envelope.sha256.toByteArray())) return invalid("sha256 mismatch")
        // 5. Signature over the 32-byte digest.
        val signature = try {
            Base64.getDecoder().decode(envelope.signature)
        } catch (e: IllegalArgumentException) {
            return invalid("signature is not base64")
        }
        if (!Ed25519.verify(publicKey, digest, signature)) return invalid("bad signature")
        // 6. Only now parse; version must match the envelope and move forward.
        val snapshot = try {
            CoreJson.decodeFromString(CatalogSnapshot.serializer(), bytes.toString(Charsets.UTF_8))
        } catch (e: SerializationException) {
            return invalid("snapshot does not match the schema: ${e.message?.take(200)}")
        } catch (e: IllegalArgumentException) {
            return invalid("snapshot does not match the schema: ${e.message?.take(200)}")
        }
        if (snapshot.snapshotVersion != envelope.snapshotVersion) return invalid("snapshot_version differs from envelope")
        if (installedVersion != null && snapshot.snapshotVersion <= installedVersion) {
            return invalid("snapshot ${snapshot.snapshotVersion} is not newer than installed $installedVersion")
        }
        // 7. Schema version and cross-reference rules.
        if (snapshot.schemaVersion != SUPPORTED_SCHEMA_VERSION) return invalid("unsupported schema_version ${snapshot.schemaVersion}")
        CatalogCrossCheck.firstProblem(snapshot)?.let { return invalid(it) }
        return SnapshotVerification.Valid(snapshot)
    }

    private fun invalid(reason: String) = SnapshotVerification.Invalid(reason)

    companion object {
        const val ALGORITHM = "ed25519-sha256"
        const val SUPPORTED_SCHEMA_VERSION = 1

        fun hex(bytes: ByteArray): String {
            val sb = StringBuilder(bytes.size * 2)
            for (b in bytes) {
                val v = b.toInt() and 0xff
                sb.append(HEX[v ushr 4]).append(HEX[v and 0x0f])
            }
            return sb.toString()
        }

        private const val HEX = "0123456789abcdef"
    }
}
