package dev.thecodepapaya.cardmaxxing.net

import dev.thecodepapaya.cardmaxxing.core.model.serialization.CoreJson
import dev.thecodepapaya.cardmaxxing.pack.TestPacks
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.Signature
import java.util.Base64
import kotlin.random.Random
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Ed25519Test {

    private fun hex(s: String) = s.chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    private fun sha(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes)

    /** The golden pack's manifest and signature. */
    private val signed = CoreJson.parseToJsonElement(TestPacks.goldenSigned.toString(Charsets.UTF_8)).jsonObject
    private val manifest = signed.getValue("manifest").jsonPrimitive.content.toByteArray()
    private val digest = sha(manifest)
    private val sig = Base64.getDecoder().decode(signed.getValue("signature").jsonPrimitive.content)

    @Test
    fun rfc8032TestVectors() {
        // RFC 8032 section 7.1, TEST 1 (empty message) and TEST 2 (one byte).
        assertTrue(
            Ed25519.verify(
                hex("d75a980182b10ab7d54bfed3c964073a0ee172f3daa62325af021a68f707511a"),
                ByteArray(0),
                hex("e5564300c360ac729086e2cc806e828a84877f1eb8e5d974d873e065224901555fb8821590a33bacc61e39701cf9b46bd25bf5f0595bbe24655141438e7a100b"),
            ),
        )
        assertTrue(
            Ed25519.verify(
                hex("3d4017c3e843895a92b70aa74d1b7ebc9c982ccf2ec4968cc0cd55f12af4660c"),
                hex("72"),
                hex("92a009a9f0d4cab8720e820b5f642540a2b27b5416503f8fb3762223ebdb69da085ac1e43e15996e458f3613d0f11d8c387b2eaeb4302aeeb00d291612bb0c00"),
            ),
        )
    }

    @Test
    fun fixtureSignatureVerifiesOverDigest() {
        val key = Fixtures.testKeys.publicKey(CatalogKeys.TEST_KEY_ID)!!
        assertTrue(Ed25519.verify(key, digest, sig))
        // Not over the file itself, not over the tampered digest.
        assertFalse(Ed25519.verify(key, manifest, sig))
        assertFalse(Ed25519.verify(key, sha(manifest + 1), sig))
    }

    @Test
    fun agreesWithJdkOnRandomKeysAndRejectsFlippedBits() {
        val random = Random(42)
        repeat(20) {
            val pair = KeyPairGenerator.getInstance("Ed25519").generateKeyPair()
            // X.509 SubjectPublicKeyInfo for Ed25519 is a 12-byte prefix plus the raw 32-byte key.
            val raw = pair.public.encoded.copyOfRange(12, 44)
            val msg = random.nextBytes(random.nextInt(0, 100))
            val sig = Signature.getInstance("Ed25519").run {
                initSign(pair.private)
                update(msg)
                sign()
            }
            assertTrue(Ed25519.verify(raw, msg, sig))
            val idx = random.nextInt(64)
            val bad = sig.copyOf().also { it[idx] = (it[idx].toInt() xor (1 shl random.nextInt(8))).toByte() }
            assertFalse(Ed25519.verify(raw, msg, bad))
            val badMsg = msg + byteArrayOf(1)
            assertFalse(Ed25519.verify(raw, badMsg, sig))
        }
    }

    @Test
    fun rejectsWrongLengthsAndNonCanonicalS() {
        val key = Fixtures.testKeys.publicKey(CatalogKeys.TEST_KEY_ID)!!
        assertFalse(Ed25519.verify(key.copyOf(31), ByteArray(32), ByteArray(64)))
        assertFalse(Ed25519.verify(key, ByteArray(32), ByteArray(63)))
        val highS = sig.copyOf().also { for (i in 32 until 64) it[i] = 0xff.toByte() }
        assertFalse(Ed25519.verify(key, digest, highS))
    }
}
