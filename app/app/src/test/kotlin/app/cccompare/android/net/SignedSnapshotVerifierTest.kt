package app.cccompare.android.net

import app.cccompare.core.ports.SnapshotVerification
import java.util.Base64
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class SignedSnapshotVerifierTest {

    private val verifier = SignedSnapshotVerifier(Fixtures.testKeys)

    private fun reason(v: SnapshotVerification): String = when (v) {
        is SnapshotVerification.Invalid -> v.reason
        is SnapshotVerification.Valid -> fail("expected Invalid") as Nothing
    }

    @Test
    fun acceptsSignedSample() {
        val v = verifier.verify(Fixtures.snapshotBytes, Fixtures.envelope, installedVersion = null)
        assertTrue(v is SnapshotVerification.Valid)
        assertEquals(128L, (v as SnapshotVerification.Valid).snapshot.snapshotVersion)
    }

    @Test
    fun tamperedCopyFailsAtSha256() {
        assertEquals("sha256 mismatch", reason(verifier.verify(Fixtures.tamperedBytes, Fixtures.envelope, null)))
    }

    @Test
    fun badSignatureIsRejected() {
        val sig = Base64.getDecoder().decode(Fixtures.envelope.signature)
        sig[5] = (sig[5].toInt() xor 0x40).toByte()
        val env = Fixtures.envelope.copy(signature = Base64.getEncoder().encodeToString(sig))
        assertEquals("bad signature", reason(verifier.verify(Fixtures.snapshotBytes, env, null)))
    }

    @Test
    fun tamperedBytesWithMatchingHashStillFailSignature() {
        // An attacker who also rewrites sha256 and size cannot forge the signature.
        val bytes = Fixtures.tamperedBytes
        val sha = SignedSnapshotVerifier.hex(java.security.MessageDigest.getInstance("SHA-256").digest(bytes))
        val env = Fixtures.envelope.copy(sha256 = sha, sizeBytes = bytes.size.toLong())
        assertEquals("bad signature", reason(verifier.verify(bytes, env, null)))
    }

    @Test
    fun checksRunInSpecOrder() {
        val env = Fixtures.envelope
        assertTrue(reason(verifier.verify(Fixtures.snapshotBytes, env.copy(format = 2), null)).contains("format"))
        assertTrue(reason(verifier.verify(Fixtures.snapshotBytes, env.copy(algorithm = "ed25519"), null)).contains("algorithm"))
        assertTrue(reason(verifier.verify(Fixtures.snapshotBytes, env.copy(keyId = "prod-2099-01"), null)).contains("key id"))
        assertEquals("size mismatch", reason(verifier.verify(Fixtures.snapshotBytes.copyOf(100), env, null)))
        assertEquals("signature is not base64", reason(verifier.verify(Fixtures.snapshotBytes, env.copy(signature = "!!"), null)))
    }

    @Test
    fun versionMustMatchEnvelopeAndMoveForward() {
        assertTrue(reason(verifier.verify(Fixtures.snapshotBytes, Fixtures.envelope, installedVersion = 128)).contains("not newer"))
        assertTrue(reason(verifier.verify(Fixtures.snapshotBytes, Fixtures.envelope, installedVersion = 200)).contains("not newer"))
        assertTrue(verifier.verify(Fixtures.snapshotBytes, Fixtures.envelope, installedVersion = 127) is SnapshotVerification.Valid)
        // A signed envelope claiming another version: the signature still verifies (it covers the bytes only),
        // so the version check in step 6 is what catches it.
        val env = Fixtures.envelope.copy(snapshotVersion = 129)
        assertEquals("snapshot_version differs from envelope", reason(verifier.verify(Fixtures.snapshotBytes, env, null)))
    }

    @Test
    fun releaseKeysNeverAcceptTheTestKey() {
        val release = SignedSnapshotVerifier(CatalogKeys.forBuild("", "", allowTestKey = false))
        assertTrue(reason(release.verify(Fixtures.snapshotBytes, Fixtures.envelope, null)).contains("unknown key id"))
        try {
            CatalogKeys.of(mapOf(CatalogKeys.TEST_KEY_ID to CatalogKeys.TEST_PUBLIC_KEY_BASE64), allowTestKey = false)
            fail("test key accepted in a release key set")
        } catch (expected: IllegalArgumentException) {
        }
    }

    @Test
    fun productionKeyFromBuildConfigIsUsed() {
        // The same public key configured under a production label verifies a snapshot whose envelope names it.
        val keys = CatalogKeys.forBuild("prod-2027-01", CatalogKeys.TEST_PUBLIC_KEY_BASE64, allowTestKey = false)
        val v = SignedSnapshotVerifier(keys).verify(Fixtures.snapshotBytes, Fixtures.envelope.copy(keyId = "prod-2027-01"), null)
        assertTrue(v is SnapshotVerification.Valid)
    }
}
