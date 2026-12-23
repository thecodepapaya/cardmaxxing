package app.cccompare.core.merchant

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
    fun `bundled rules use only the catalog's spend categories`() {
        // catalog-schema.md: category keys are the closed list in spend_categories. The sample snapshot carries the
        // list the phone and scraper share; the rules may not invent a key outside it.
        assertEquals(CategorisationTest.sampleCategories, MerchantRules.bundled().categories)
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
    fun `every bundled dictionary name survives cleaning unchanged`() {
        val rules = MerchantRules.bundled()
        val cleaner = MerchantKeyCleaner(rules)
        for (g in rules.merchants) for (name in g.names) {
            val key = MerchantText.basicKey(name)!!
            assertEquals(key, cleaner.clean(name), "dictionary name '$name'")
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

    private fun minimal(merchants: String) = """
        {"version":1,"gateway_prefixes":["raz"],"gateway_words":["razorpay"],"leading_noise":["pos"],
         "legal_suffixes":["pvt ltd"],"places":["mumbai"],"merchants":[$merchants],"keywords":[]}
    """.trimIndent()
}
