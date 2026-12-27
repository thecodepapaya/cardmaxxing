package dev.thecodepapaya.cardmaxxing.sms

import dev.thecodepapaya.cardmaxxing.core.merchant.CategoryOverride
import dev.thecodepapaya.cardmaxxing.core.merchant.InMemoryCategoryOverrideStore
import dev.thecodepapaya.cardmaxxing.net.Fixtures
import dev.thecodepapaya.cardmaxxing.core.model.Paise
import dev.thecodepapaya.cardmaxxing.core.model.ParseStatus
import dev.thecodepapaya.cardmaxxing.core.model.ParserVersion
import dev.thecodepapaya.cardmaxxing.core.model.Spend
import dev.thecodepapaya.cardmaxxing.core.parsing.pipeline.DefaultEventFactory
import dev.thecodepapaya.cardmaxxing.core.ports.ParsedFields
import dev.thecodepapaya.cardmaxxing.pack.TestPacks
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The container's wiring: spend categories on events come from core-merchant, limited to the active pack's catalog. */
class CatalogMerchantsTest {
    private var pack = TestPacks.pack(1, TestPacks.parts(TestPacks.noCatalog.copy(spendCategories = emptyList())))
    private val listed = TestPacks.pack(2, TestPacks.parts(Fixtures.snapshot))

    @Test
    fun categoriesComeFromCoreMerchantAndFollowThePack() {
        val merchants = CatalogMerchants { pack }
        val factory = DefaultEventFactory({ TestPacks.wording }) { merchants.normaliser }
        fun build() = factory.build(
            rawSms("m1", ParseStatus.PENDING),
            extraction(fields = ParsedFields(amount = Paise(50000), cardLast4 = "4821", merchant = "SAMPLE PETROL PUMP")),
            card(),
            ParserVersion(1, 1),
        ).single() as Spend

        val before = build()
        assertEquals("sample petrol pump", before.merchantKey)
        assertNull("a category the catalog does not list is never given", before.category)

        pack = listed
        assertEquals("fuel", build().category)
    }

    @Test
    fun aStoredCategoryIsSettledByThePackThatArrivesLater() {
        val corrections = InMemoryCategoryOverrideStore()
        val merchants = CatalogMerchants(corrections) { listed }
        val known = listed.catalog.spendCategories.first { it.id != "fuel" }.id
        assertEquals("one with none gets it", "fuel", merchants.recategorised("sample petrol pump", null))
        assertEquals("the pack's rules decide", "fuel", merchants.recategorised("sample petrol pump", known))
        assertEquals("one they do not know keeps its own (it may come from the UPI address)", known, merchants.recategorised("zzz unknown", known))
        assertEquals("one it does not have goes", "fuel", merchants.recategorised("sample petrol pump", "no_such_category"))
        assertNull(merchants.recategorised("zzz unknown", "no_such_category"))
        corrections.put(CategoryOverride("sample petrol pump", null))
        assertNull("the user said none", merchants.recategorised("sample petrol pump", null))
    }
}
