package dev.thecodepapaya.cardmaxxing.core.merchant

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

class OverridesAndAssistantsTest {
    private val categories = CategorisationTest.sampleCategories

    @Test
    fun `a correction made once applies to later messages of that merchant`() {
        val store = InMemoryCategoryOverrideStore()
        val n = DefaultMerchantNormaliser(categories, bundledRules, store)
        assertNull(n.category(n.key("ZENTRO MART"), null))

        val key = n.correct("RAZ*ZENTRO MART PVT LTD MUMBAI", "online_shopping")
        assertEquals("zentro mart", key)

        for (raw in listOf("ZENTRO MART", "PAYU*ZENTRO MART", "Zentro Mart Bengaluru", "ZENTRO MART 412345678901")) {
            val r = n.categorise(n.key(raw), null)
            assertEquals("online_shopping", r.category, raw)
            assertEquals(CategorySource.USER_OVERRIDE, r.source)
            assertEquals(1.0, r.confidence)
        }
        assertEquals(listOf(CategoryOverride("zentro mart", "online_shopping")), store.all())
    }

    @Test
    fun `a correction beats the dictionary and can clear a category`() {
        val n = DefaultMerchantNormaliser(categories, bundledRules)
        assertEquals("dining", n.category("swiggy", null))
        n.correct("swiggy", "groceries")
        assertEquals("groceries", n.category("swiggy", null))
        n.correct("swiggy", null)
        val r = n.categorise("swiggy", null)
        assertNull(r.category)
        assertEquals(CategorySource.USER_OVERRIDE, r.source)
        n.clearCorrection("SWIGGY")
        assertEquals("dining", n.category("swiggy", null))
    }

    @Test
    fun `corrections are shared through the store`() {
        val store = InMemoryCategoryOverrideStore()
        DefaultMerchantNormaliser(categories, bundledRules, store).correct("Blue Fern Cafe", "groceries")
        val later = DefaultMerchantNormaliser(categories, bundledRules, store)
        assertEquals("groceries", later.category(later.key("BLUE FERN CAFE MUMBAI"), null))
    }

    @Test
    fun `a correction to a category the catalog dropped is ignored`() {
        val store = InMemoryCategoryOverrideStore(listOf(CategoryOverride("swiggy", "food_delivery")))
        val n = DefaultMerchantNormaliser(categories, bundledRules, store)
        assertEquals("dining", n.category("swiggy", null))
    }

    @Test
    fun `correct rejects unknown categories and blank merchants`() {
        val n = DefaultMerchantNormaliser(categories, bundledRules)
        assertThrows(IllegalArgumentException::class.java) { n.correct("swiggy", "jewellery") }
        assertThrows(IllegalArgumentException::class.java) { n.correct("  ", "dining") }
    }

    @Test
    fun `an assistant is asked only when the rules are unsure`() {
        val asked = mutableListOf<String?>()
        val model = MerchantCategoriser { key, _ ->
            asked += key
            CategoryResult("groceries", 0.8, CategorySource.NONE, "model")
        }
        val n = DefaultMerchantNormaliser(categories, bundledRules, assistants = listOf(model))
        assertEquals("dining", n.category("swiggy", null))
        assertEquals(emptyList<String?>(), asked)

        val r = n.categorise("zentro mart", null)
        assertEquals("groceries", r.category)
        assertEquals(CategorySource.ASSISTANT, r.source)
        assertEquals(listOf<String?>("zentro mart"), asked)
    }

    @Test
    fun `weak or off-catalog assistant answers are discarded`() {
        val weak = MerchantCategoriser { _, _ -> CategoryResult("groceries", 0.3, CategorySource.NONE) }
        val offCatalog = MerchantCategoriser { _, _ -> CategoryResult("jewellery", 0.99, CategorySource.NONE) }
        val good = MerchantCategoriser { _, _ -> CategoryResult("travel", 0.7, CategorySource.NONE) }
        val n = DefaultMerchantNormaliser(categories, bundledRules, assistants = listOf(weak, offCatalog, good))
        assertEquals("travel", n.category("zentro mart", null))
        val none = DefaultMerchantNormaliser(categories, bundledRules, assistants = listOf(weak, offCatalog))
        assertNull(none.category("zentro mart", null))
    }

    @Test
    fun `a merchant named in a non-Latin script has a key and can be corrected`() {
        val n = DefaultMerchantNormaliser(categories, bundledRules)
        val key = n.key("RAZ*किराना भंडार MUMBAI")
        assertEquals("किराना भंडार", key)
        assertNull(n.category(key, null))
        assertEquals("किराना भंडार", n.correct("किराना भंडार", "groceries"))
        assertEquals("groceries", n.category(n.key("किराना  भंडार"), null))
    }

    @Test
    fun `a correction does not spread to unrelated merchants through a cut place`() {
        val n = DefaultMerchantNormaliser(categories, bundledRules)
        assertEquals("hotel delhi", n.correct("HOTEL DELHI", "travel"))
        assertNull(n.category(n.key("HOTEL MUMBAI"), null))
        assertEquals("travel", n.category(n.key("HOTEL DELHI"), null))
    }

    @Test
    fun `a correction made on an alias applies to the canonical merchant`() {
        val n = DefaultMerchantNormaliser(categories, bundledRules)
        assertEquals("amazon", n.correct("AMAZON SELLER SERVICES PVT LTD", "groceries"))
        assertEquals("groceries", n.category(n.key("AMZN MKTP IN"), null))
    }

    @Test
    fun `a category the installed catalog lacks is unknown`() {
        // The sample snapshot has no jewellery category; the rules' answer is discarded rather than stored.
        val n = DefaultMerchantNormaliser(categories, bundledRules)
        assertNull(n.category(n.key("TANISHQ"), null))
    }

    @Test
    fun `category result validates confidence`() {
        assertThrows(IllegalArgumentException::class.java) { CategoryResult("fuel", 1.5, CategorySource.NONE) }
    }
}
