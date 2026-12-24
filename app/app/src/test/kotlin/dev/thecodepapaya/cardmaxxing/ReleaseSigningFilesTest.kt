package dev.thecodepapaya.cardmaxxing

import java.io.File
import java.util.Properties
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/** The committed side of release signing (app/build.gradle.kts, ReleaseSigning): a template without secrets. */
class ReleaseSigningFilesTest {

    private val template = File(checkNotNull(System.getProperty("signing.template")))
    private val gitignore = File(checkNotNull(System.getProperty("repo.gitignore")))

    @Test
    fun theTemplateNamesEverySettingAndHoldsNoPassword() {
        val properties = Properties().apply { template.reader().use { load(it) } }
        assertEquals(setOf("storeFile", "storePassword", "keyAlias", "keyPassword"), properties.stringPropertyNames())
        // The placeholder the build treats as "not set".
        assertEquals("CHANGE_ME", properties.getProperty("storePassword"))
        assertEquals("CHANGE_ME", properties.getProperty("keyPassword"))
    }

    @Test
    fun theKeyAndItsPasswordsAreIgnoredByGit() {
        assumeTrue(".gitignore is part of the checkout", gitignore.exists())
        val rules = gitignore.readLines().map { it.trim() }
        for (rule in listOf("key.properties", "*.jks", "*.keystore", "/app/keystore/")) {
            assertTrue("$rule is missing from .gitignore", rule in rules)
        }
    }
}
