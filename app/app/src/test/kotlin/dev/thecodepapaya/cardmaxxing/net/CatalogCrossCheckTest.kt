package dev.thecodepapaya.cardmaxxing.net

import dev.thecodepapaya.cardmaxxing.core.model.catalog.CatalogSnapshot
import dev.thecodepapaya.cardmaxxing.core.model.catalog.NotEarned
import dev.thecodepapaya.cardmaxxing.core.model.serialization.CoreJson
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CatalogCrossCheckTest {

    private val sample: CatalogSnapshot =
        CoreJson.decodeFromString(CatalogSnapshot.serializer(), Fixtures.snapshotBytes.toString(Charsets.UTF_8))

    @Test
    fun sampleIsConsistent() {
        assertNull(CatalogCrossCheck.firstProblem(sample))
    }

    @Test
    fun duplicateIdsAreRejected() {
        val s = sample.copy(issuers = sample.issuers + sample.issuers.first())
        assertTrue(CatalogCrossCheck.firstProblem(s)!!.contains("duplicate issuer"))
    }

    @Test
    fun danglingReferencesAreRejected() {
        val rule = sample.benefitRules.first()
        val s = sample.copy(benefitRules = listOf(rule.copy(productId = "no-such-product")) + sample.benefitRules.drop(1))
        assertTrue(CatalogCrossCheck.firstProblem(s)!!.contains("unknown product"))
    }

    @Test
    fun overlappingSeriesVersionsAreRejected() {
        val rule = sample.benefitRules.first()
        val copy = rule.copy(id = rule.id + "-dup")
        val s = sample.copy(benefitRules = sample.benefitRules + copy)
        assertTrue(CatalogCrossCheck.firstProblem(s)!!.contains("overlapping"))
    }

    @Test
    fun previousVersionMustBeLower() {
        val s = sample.copy(previousVersion = sample.snapshotVersion)
        assertTrue(CatalogCrossCheck.firstProblem(s)!!.contains("previous_version"))
    }

    @Test
    fun categoryBothEligibleAndExcludedIsRejected() {
        val cat = sample.spendCategories.first().id
        val rules = sample.benefitRules.toMutableList()
        rules[0] = rules[0].copy(eligibleCategories = listOf(cat), excludedCategories = listOf(cat))
        assertTrue(CatalogCrossCheck.firstProblem(sample.copy(benefitRules = rules))!!.contains("includes and excludes"))
    }

    @Test
    fun aCodeBothCountedAndLeftOutIsRejected() {
        val rules = listOf(sample.benefitRules.first().copy(mccInclude = listOf("5541"), mccExclude = listOf("5541"))) + sample.benefitRules.drop(1)
        assertTrue(CatalogCrossCheck.firstProblem(sample.copy(benefitRules = rules)) != null)
    }

    @Test
    fun notEarnedNamesOnlyListedCategories() {
        val product = sample.products.first().copy(notEarned = NotEarned(listOf("no_such_category"), emptyList(), sample.issuers.first().citations))
        assertTrue(CatalogCrossCheck.firstProblem(sample.copy(products = listOf(product) + sample.products.drop(1)))!!.contains("unknown category"))
    }
}
