package dev.thecodepapaya.cardmaxxing.net

import dev.thecodepapaya.cardmaxxing.BuildConfig
import java.io.File
import java.net.URI
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/** The debugApiTarget switch (app/build.gradle.kts) against the dev stack it points at (dev/compose.yaml). */
class LocalStackContractTest {

    private val composeFile = File(checkNotNull(System.getProperty("dev.compose")))
    private val compose by lazy { composeFile.readText() }

    private fun setting(name: String): String =
        checkNotNull(Regex("^ +$name: (\\S+)$", RegexOption.MULTILINE).find(compose)) { "$name not in dev/compose.yaml" }.groupValues[1]

    @Test
    fun aLocalBuildMatchesTheDevStack() {
        assumeTrue(BuildConfig.DEBUG && BuildConfig.API_TARGET == "LOCAL")
        assumeTrue("dev/compose.yaml is part of the checkout", composeFile.exists())
        val url = URI(BuildConfig.API_BASE_URL)
        assertEquals("the emulator's name for this machine", "10.0.2.2", url.host)
        assertTrue("API port", compose.contains("\"127.0.0.1:${url.port}:8080\""))
        assertEquals(setting("APP_TOKEN"), BuildConfig.APP_TOKEN)
        assertEquals(mapOf(setting("SNAPSHOT_KEY_ID") to setting("SNAPSHOT_PUBLIC_KEY")), CatalogKeys.parseSpec(BuildConfig.CATALOG_KEYS))
        assertNotNull(CatalogKeys.forBuild(BuildConfig.CATALOG_KEYS, allowTestKey = true).publicKey(CatalogKeys.TEST_KEY_ID))
    }

    @Test
    fun anyOtherBuildIsNotLocal() {
        assumeTrue(BuildConfig.API_TARGET != "LOCAL")
        assertEquals("PRODUCTION", BuildConfig.API_TARGET)
        assertTrue(!NetBuildConfig.isLocalHost(BuildConfig.API_BASE_URL))
    }
}
