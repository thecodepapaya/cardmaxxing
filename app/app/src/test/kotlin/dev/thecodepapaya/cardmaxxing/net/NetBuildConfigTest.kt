package dev.thecodepapaya.cardmaxxing.net

import java.util.Base64
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.fail
import org.junit.Test

class NetBuildConfigTest {

    private fun expectFailure(block: () -> Unit) {
        try {
            block()
            fail("misconfigured build accepted")
        } catch (expected: IllegalArgumentException) {
        }
    }

    private val prodKey = Base64.getEncoder().encodeToString(ByteArray(32) { (it * 7 + 1).toByte() })
    private val nextKey = Base64.getEncoder().encodeToString(ByteArray(32) { (it * 5 + 3).toByte() })

    @Test
    fun blankValuesFailFastWithAClearMessage() {
        expectFailure { NetBuildConfig("", "token", "prod-2027-01=$prodKey", debug = true) }
        expectFailure { NetBuildConfig("https://api.example.test", "", "prod-2027-01=$prodKey", debug = false) }
        expectFailure { NetBuildConfig("https://api.example.test", "token", "", debug = false) }
    }

    @Test
    fun debugMayOmitTheProductionKeyAndToken() {
        NetBuildConfig("http://10.0.2.2:8080", "", "", debug = true)
    }

    @Test
    fun aReleaseNeverTalksToALocalApi() {
        val key = "prod-2027-01=$prodKey"
        for (host in listOf("10.0.2.2:8080", "localhost", "LOCALHOST.", "api.localhost", "127.0.0.1:8080", "127.1.2.3", "[::1]:8080", "0.0.0.0")) {
            expectFailure { NetBuildConfig("https://$host", "token", key, debug = false) }
            NetBuildConfig("https://$host", "token", key, debug = true)
        }
        for (host in listOf("api.example.test", "10.0.2.20", "localhost.example.test", "api.example.test:8443")) {
            NetBuildConfig("https://$host", "token", key, debug = false)
        }
    }

    @Test
    fun twoKeysCanBeShippedForRotation() {
        val keys = CatalogKeys.forBuild("prod-2027-01=$prodKey, prod-2027-07=$nextKey", allowTestKey = false)
        assertEquals(setOf("prod-2027-01", "prod-2027-07"), keys.keyIds)
        assertNotNull(keys.publicKey("prod-2027-07"))
        assertNull(keys.publicKey(CatalogKeys.TEST_KEY_ID))
    }

    @Test
    fun theDebugDefaultIsThePublishedTestKey() {
        // The value app/build.gradle.kts gives debug builds that target LOCAL.
        val keys = CatalogKeys.forBuild("${CatalogKeys.TEST_KEY_ID}=${CatalogKeys.TEST_PUBLIC_KEY_BASE64}", allowTestKey = true)
        assertEquals(setOf(CatalogKeys.TEST_KEY_ID), keys.keyIds)
    }

    @Test
    fun releaseKeyListsAreChecked() {
        expectFailure { CatalogKeys.forBuild("", allowTestKey = false) }
        expectFailure { CatalogKeys.forBuild("${CatalogKeys.TEST_KEY_ID}=${CatalogKeys.TEST_PUBLIC_KEY_BASE64}", allowTestKey = false) }
        expectFailure { CatalogKeys.forBuild("prod-2027-01=${CatalogKeys.TEST_PUBLIC_KEY_BASE64}", allowTestKey = false) }
        expectFailure { CatalogKeys.forBuild("prod-2027-01", allowTestKey = false) }
        expectFailure { CatalogKeys.forBuild("prod-2027-01=$prodKey;prod-2027-01=$nextKey", allowTestKey = false) }
        expectFailure { CatalogKeys.forBuild("prod-2027-01=AAAA", allowTestKey = false) }
    }
}
