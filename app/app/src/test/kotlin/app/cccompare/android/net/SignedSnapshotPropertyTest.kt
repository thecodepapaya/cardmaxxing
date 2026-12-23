package app.cccompare.android.net

import app.cccompare.core.model.catalog.SignatureEnvelope
import app.cccompare.core.ports.SnapshotVerification
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.Signature
import java.security.spec.EdECPrivateKeySpec
import java.security.spec.NamedParameterSpec
import java.util.Base64
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Signature verification as properties, using the published TEST signing key (docs/specs/fixtures/catalog) to sign
 * altered snapshots. Nothing but correctly signed bytes is accepted, and signed bytes that are not a valid snapshot
 * are refused with a reason rather than an exception.
 */
class SignedSnapshotPropertyTest {

    private val verifier = SignedSnapshotVerifier(Fixtures.testKeys)

    private val testPrivateKey = KeyFactory.getInstance("Ed25519").generatePrivate(
        EdECPrivateKeySpec(NamedParameterSpec.ED25519, Base64.getDecoder().decode("6znYwnJCF3qOklbfqgPPRZ3tb8Lf2c1OZuTWEHaHj0c=")),
    )

    private fun sha(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes)

    private fun signed(bytes: ByteArray, version: Long = Fixtures.envelope.snapshotVersion, overDigest: Boolean = true): SignatureEnvelope {
        val sig = Signature.getInstance("Ed25519").run {
            initSign(testPrivateKey)
            update(if (overDigest) sha(bytes) else bytes)
            sign()
        }
        return Fixtures.envelope.copy(
            snapshotVersion = version,
            sizeBytes = bytes.size.toLong(),
            sha256 = SignedSnapshotVerifier.hex(sha(bytes)),
            signature = Base64.getEncoder().encodeToString(sig),
        )
    }

    private fun reason(v: SnapshotVerification) = (v as? SnapshotVerification.Invalid)?.reason ?: "VALID"

    @Test
    fun theFixtureKeyReproducesThePublishedSignature() {
        // Guards the helper: if this fails, the other tests here prove nothing.
        assertEquals(Fixtures.envelope.signature, signed(Fixtures.snapshotBytes).signature)
    }

    @Test
    fun everySingleBitFlipOfTheSignatureIsRefused() {
        val sig = Base64.getDecoder().decode(Fixtures.envelope.signature)
        for (bit in 0 until sig.size * 8) {
            val bad = sig.copyOf().also { it[bit / 8] = (it[bit / 8].toInt() xor (1 shl (bit % 8))).toByte() }
            val env = Fixtures.envelope.copy(signature = Base64.getEncoder().encodeToString(bad))
            assertTrue("bit $bit", verifier.verify(Fixtures.snapshotBytes, env, null) is SnapshotVerification.Invalid)
        }
    }

    @Test
    fun randomByteChangesToTheSnapshotAreRefusedEvenWithAFreshHash() {
        val rnd = Random(64)
        repeat(200) {
            val bytes = Fixtures.snapshotBytes.copyOf()
            val i = rnd.nextInt(bytes.size)
            bytes[i] = (bytes[i].toInt() xor (1 + rnd.nextInt(255))).toByte()
            val env = Fixtures.envelope.copy(sha256 = SignedSnapshotVerifier.hex(sha(bytes)))
            assertEquals("byte $i", "bad signature", reason(verifier.verify(bytes, env, null)))
        }
    }

    @Test
    fun aSignatureOverTheFileInsteadOfItsDigestIsRefused() {
        val env = signed(Fixtures.snapshotBytes, overDigest = false)
        assertEquals("bad signature", reason(verifier.verify(Fixtures.snapshotBytes, env, null)))
    }

    @Test
    fun theHashMustBeTheLowerCaseHexTheSpecShows() {
        val env = Fixtures.envelope.copy(sha256 = Fixtures.envelope.sha256.uppercase())
        assertEquals("sha256 mismatch", reason(verifier.verify(Fixtures.snapshotBytes, env, null)))
    }

    @Test
    fun theSameDocumentWithOtherBytesNeedsItsOwnSignature() {
        val reformatted = (Fixtures.snapshotBytes.toString(Charsets.UTF_8) + "\n").toByteArray()
        // With the original signature: refused.
        val stale = Fixtures.envelope.copy(sizeBytes = reformatted.size.toLong(), sha256 = SignedSnapshotVerifier.hex(sha(reformatted)))
        assertEquals("bad signature", reason(verifier.verify(reformatted, stale, null)))
        // Signed for what it is: accepted.
        assertTrue(verifier.verify(reformatted, signed(reformatted), null) is SnapshotVerification.Valid)
    }

    @Test
    fun signedBytesThatAreNotASnapshotAreRefusedWithAReason() {
        val bodies = listOf(
            "", "null", "[]", "{}", "42", "\"text\"", "{", "{\"schema_version\":1}",
            "not json at all",
            Fixtures.snapshotBytes.toString(Charsets.UTF_8).replaceFirst("{", "{\"unexpected_property\":1,"),
            Fixtures.snapshotBytes.toString(Charsets.UTF_8).replaceFirst("\"snapshot_version\": 128", "\"snapshot_version\": \"128\""),
            Fixtures.snapshotBytes.toString(Charsets.UTF_8).replaceFirst("\"snapshot_version\": 128", "\"snapshot_version\": 1e400"),
            Fixtures.snapshotBytes.toString(Charsets.UTF_8).replaceFirst("\"snapshot_version\": 128", "\"snapshot_version\": -1"),
        )
        for (b in bodies) {
            val bytes = b.toByteArray()
            val v = try {
                verifier.verify(bytes, signed(bytes), null)
            } catch (e: Exception) {
                throw AssertionError("threw ${e.javaClass.simpleName} for '${b.take(40)}'", e)
            }
            assertTrue("'${b.take(40)}' accepted", v is SnapshotVerification.Invalid)
        }
        // Invalid UTF-8.
        val junk = byteArrayOf(0xC3.toByte(), 0x28, 0xFF.toByte(), 0xFE.toByte())
        assertTrue(verifier.verify(junk, signed(junk), null) is SnapshotVerification.Invalid)
    }

    @Test
    fun aCorrectlySignedOlderOrEqualSnapshotIsNotInstalled() {
        val bytes = Fixtures.snapshotBytes
        for (installed in listOf(128L, 129L, Long.MAX_VALUE)) {
            assertTrue(reason(verifier.verify(bytes, signed(bytes), installed)).contains("not newer"))
        }
        assertTrue(verifier.verify(bytes, signed(bytes), 0L) is SnapshotVerification.Valid)
    }
}
