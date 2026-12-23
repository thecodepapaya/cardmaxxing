package dev.thecodepapaya.cardmaxxing.core.merchant

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class MerchantRulesTest {
    @Test
    fun `bundled rules load and validate`() {
        val rules = MerchantRules.bundled()
        assertTrue(rules.version >= 1)
        assertTrue(rules.merchants.sumOf { it.names.size } > 300)
        assertTrue(rules.keywords.sumOf { it.terms.size } > 200)
    }

    @Test
    fun `bundled rules produce exactly the seed catalog's spend categories`() {
        // catalog-schema.md: category keys are the closed list in spend_categories. The rules may not invent a key
        // outside the real seed, and must be able to produce every key it defines (jewellery, pharmacy, ...).
        assertEquals(CatalogSeed.spendCategories, MerchantRules.bundled().categories)
        assertTrue(CatalogSeed.spendCategories.containsAll(CatalogSeed.categoriesUsedByRules))
        assertTrue(CatalogSeed.spendCategories.containsAll(CategorisationTest.sampleCategories))
    }

    @Test
    fun `every seed spend category is reachable by a dictionary name and by a keyword`() {
        val rules = MerchantRules.bundled()
        val n = RuleBasedCategoriser(rules)
        val byName = rules.merchants.flatMap { g -> g.names.mapNotNull { n.categorise(it, null).category } }.toSet()
        val byKeyword = rules.keywords.flatMap { g -> g.terms.mapNotNull { n.categorise(it, null).category } }.toSet()
        for (c in CatalogSeed.spendCategories) {
            assertTrue(c in byName, "no dictionary name reaches '$c'")
            assertTrue(c in byKeyword, "no keyword reaches '$c'")
        }
    }

    @Test
    fun `seed eligible_merchants keys are what the cleaner produces`() {
        // catalog-schema.md section 5 compares merchant keys exactly, so each catalog key must be a fixed point.
        val cleaner = MerchantKeyCleaner()
        assertTrue(CatalogSeed.eligibleMerchants.isNotEmpty())
        for (m in CatalogSeed.eligibleMerchants) assertEquals(m, cleaner.clean(m), "eligible merchant '$m'")
    }

    @Test
    fun `every alias of a seed eligible merchant cleans to the seed key`() {
        val rules = MerchantRules.bundled()
        val cleaner = MerchantKeyCleaner(rules)
        val covered = HashSet<String>()
        for ((canon, aliases) in rules.canonical) {
            if (canon !in CatalogSeed.eligibleMerchants) continue
            covered += canon
            for (a in aliases) {
                assertEquals(canon, cleaner.clean(a), "alias '$a'")
                assertEquals(canon, cleaner.clean(a.uppercase() + " PVT LTD"), "alias '$a' with company form")
            }
        }
        assertTrue(covered.containsAll(listOf("amazon", "flipkart", "uber", "swiggy", "zomato", "myntra")), "$covered")
    }

    @Test
    fun `every bundled dictionary name categorises to its own category`() {
        val rules = MerchantRules.bundled()
        val n = RuleBasedCategoriser(rules)
        for (g in rules.merchants) for (name in g.names) {
            val key = MerchantText.basicKey(name)!!
            val r = n.categorise(key, null)
            assertEquals(g.category, r.category, "dictionary name '$name'")
        }
    }

    @Test
    fun `every bundled dictionary name cleans to a key of the same category`() {
        val rules = MerchantRules.bundled()
        val cleaner = MerchantKeyCleaner(rules)
        val n = RuleBasedCategoriser(rules)
        val aliases = rules.canonical.flatMap { (c, a) -> a.map { MerchantText.basicKey(it)!! to c } }.toMap()
        for (g in rules.merchants) for (name in g.names) {
            val key = MerchantText.basicKey(name)!!
            val cleaned = cleaner.clean(name)!!
            assertEquals(cleaned, cleaner.clean(cleaned), "idempotent for '$name'")
            aliases[key]?.let { assertEquals(it, cleaned, "alias '$name'") }
            assertEquals(g.category, n.categorise(cleaned, null).category, "dictionary name '$name' -> '$cleaned'")
        }
    }

    @Test
    fun `canonical entries must be dictionary names of one category`() {
        val base = """{"category":"fuel","names":["acme oil","acme fuels"]},{"category":"travel","names":["acme trips"]}"""
        val ok = MerchantRules.parse(minimal(base, """{"acme oil":["acme fuels"]}"""))
        assertEquals("acme oil", MerchantKeyCleaner(ok).clean("ACME FUELS PVT LTD"))
        assertThrows(IllegalArgumentException::class.java) {
            MerchantRules.parse(minimal(base, """{"acme oil":["acme unknown"]}"""))
        }
        assertThrows(IllegalArgumentException::class.java) {
            MerchantRules.parse(minimal(base, """{"acme oil":["acme trips"]}"""))
        }
        assertThrows(IllegalArgumentException::class.java) {
            MerchantRules.parse(minimal(base, """{"acme oil":["acme fuels"],"acme trips":["acme fuels"]}"""))
        }
    }

    @Test
    fun `a name listed under two categories is rejected`() {
        val e = assertThrows(IllegalArgumentException::class.java) {
            MerchantRules.parse(minimal("""{"category":"fuel","names":["Acme Oil"]},{"category":"travel","names":["ACME-OIL"]}"""))
        }
        assertTrue(e.message!!.contains("acme", ignoreCase = true), e.message)
    }

    @Test
    fun `bad category keys are rejected`() {
        assertThrows(IllegalArgumentException::class.java) {
            MerchantRules.parse(minimal("""{"category":"Fuel Stations","names":["acme oil"]}"""))
        }
    }

    @Test
    fun `custom rules drive the categoriser`() {
        val rules = MerchantRules.parse(minimal("""{"category":"fuel","names":["acme oil"]},{"category":null,"names":["acme"]}"""))
        val n = DefaultMerchantNormaliser(setOf("fuel"), rules = rules)
        assertEquals("fuel", n.category(n.key("ACME OIL PVT LTD"), null))
        assertNull(n.category(n.key("ACME"), null))
    }

    private fun minimal(merchants: String, canonical: String = "{}") = """
        {"version":1,"gateway_prefixes":["raz"],"gateway_words":["razorpay"],"leading_noise":["pos"],
         "legal_suffixes":["pvt ltd"],"places":["mumbai"],"canonical":$canonical,"merchants":[$merchants],"keywords":[]}
    """.trimIndent()
}
