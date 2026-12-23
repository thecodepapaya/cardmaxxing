package dev.thecodepapaya.cardmaxxing.net

import dev.thecodepapaya.cardmaxxing.core.ports.SnapshotVerification
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.Signature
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
        val otherKey = KeyPairGenerator.getInstance("Ed25519").generateKeyPair().public.encoded.takeLast(32).toByteArray()
        val release = SignedSnapshotVerifier(
            CatalogKeys.forBuild("prod-2027-01", Base64.getEncoder().encodeToString(otherKey), allowTestKey = false),
        )
        assertTrue(reason(release.verify(Fixtures.snapshotBytes, Fixtures.envelope, null)).contains("unknown key id"))
        try {
            CatalogKeys.of(mapOf(CatalogKeys.TEST_KEY_ID to CatalogKeys.TEST_PUBLIC_KEY_BASE64), allowTestKey = false)
            fail("test key accepted in a release key set")
        } catch (expected: IllegalArgumentException) {
        }
    }

    @Test
    fun productionKeyFromBuildConfigIsUsed() {
        // A throwaway key pair made here stands in for the production key; the snapshot is re-signed with it.
        val pair = KeyPairGenerator.getInstance("Ed25519").generateKeyPair()
        val rawPublic = pair.public.encoded.takeLast(32).toByteArray()
        val digest = MessageDigest.getInstance("SHA-256").digest(Fixtures.snapshotBytes)
        val sig = Signature.getInstance("Ed25519").run { initSign(pair.private); update(digest); sign() }
        val keys = CatalogKeys.forBuild("prod-2027-01", Base64.getEncoder().encodeToString(rawPublic), allowTestKey = false)
        val env = Fixtures.envelope.copy(keyId = "prod-2027-01", signature = Base64.getEncoder().encodeToString(sig))
        assertTrue(SignedSnapshotVerifier(keys).verify(Fixtures.snapshotBytes, env, null) is SnapshotVerification.Valid)
        // The published test signature does not verify under the production key.
        assertEquals("bad signature", reason(SignedSnapshotVerifier(keys).verify(Fixtures.snapshotBytes, Fixtures.envelope.copy(keyId = "prod-2027-01"), null)))
    }

    @Test
    fun releaseRefusesTheTestKeyUnderAnyId() {
        try {
            CatalogKeys.forBuild("prod-2027-01", CatalogKeys.TEST_PUBLIC_KEY_BASE64, allowTestKey = false)
            fail("test public key accepted under a production id")
        } catch (expected: IllegalArgumentException) {
        }
        // Debug builds may configure it under any label.
        CatalogKeys.forBuild("prod-2027-01", CatalogKeys.TEST_PUBLIC_KEY_BASE64, allowTestKey = true)
    }

    @Test
    fun releaseWithoutProductionKeyFailsFast() {
        try {
            CatalogKeys.forBuild("", "", allowTestKey = false)
            fail("release key set without a key")
        } catch (expected: IllegalArgumentException) {
        }
    }

    private fun content(text: String) =
        verifier.checkContent(text.toByteArray(), Fixtures.envelope, installedVersion = null)

    @Test
    fun malformedDateIsInvalidNotThrown() {
        val text = Fixtures.snapshotBytes.toString(Charsets.UTF_8)
        val bad = text.replaceFirst("\"effective_from\": \"2025-04-01\"", "\"effective_from\": \"2025-13-45\"")
        assertTrue(bad != text)
        assertTrue(reason(content(bad)).contains("malformed date"))
        val badInstant = text.replaceFirst("\"generated_at\": \"2026-12-22T21:30:00Z\"", "\"generated_at\": \"yesterday\"")
        assertTrue(reason(content(badInstant)).contains("malformed date"))
    }

    @Test
    fun schemaRulesRunAfterTheDecode() {
        val text = Fixtures.snapshotBytes.toString(Charsets.UTF_8)
        assertTrue(content(text) is SnapshotVerification.Valid)
        // The first rule is a lounge rule with "quota": 2; a null quota decodes fine but breaks the schema's if/then.
        val noQuota = text.replaceFirst("\"quota\": 2,", "\"quota\": null,")
        assertTrue(noQuota != text)
        assertTrue(reason(content(noQuota)).contains("without a quota"))
    }
}
