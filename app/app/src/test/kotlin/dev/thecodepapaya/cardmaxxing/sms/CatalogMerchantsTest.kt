package dev.thecodepapaya.cardmaxxing.sms

import dev.thecodepapaya.cardmaxxing.core.merchant.CategoryOverride
import dev.thecodepapaya.cardmaxxing.core.merchant.InMemoryCategoryOverrideStore
import dev.thecodepapaya.cardmaxxing.net.Fixtures
import dev.thecodepapaya.cardmaxxing.core.model.Paise
import dev.thecodepapaya.cardmaxxing.core.model.ParseStatus
import dev.thecodepapaya.cardmaxxing.core.model.ParserVersion
import dev.thecodepapaya.cardmaxxing.core.model.Spend
import dev.thecodepapaya.cardmaxxing.core.model.catalog.CatalogSnapshot
import dev.thecodepapaya.cardmaxxing.core.model.serialization.CoreJson
import dev.thecodepapaya.cardmaxxing.core.parsing.pipeline.DefaultEventFactory
import dev.thecodepapaya.cardmaxxing.core.ports.ParsedFields
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The container's wiring: spend categories on events come from core-merchant, limited to the installed catalog. */
class CatalogMerchantsTest {
    private val snapshot = CoreJson.decodeFromString(CatalogSnapshot.serializer(), Fixtures.snapshotBytes.toString(Charsets.UTF_8))

    @Test
    fun categoriesComeFromCoreMerchantOnceACatalogIsInstalled() {
        val merchants = CatalogMerchants()
        val factory = DefaultEventFactory { merchants.normaliser }
        fun build() = factory.build(
            rawSms("m1", ParseStatus.PENDING),
            extraction(fields = ParsedFields(amount = Paise(50000), cardLast4 = "4821", merchant = "SAMPLE PETROL PUMP")),
            card(),
            ParserVersion(1, 1),
        ).single() as Spend

        val before = build()
        assertEquals("sample petrol pump", before.merchantKey)
        assertEquals("no catalog installed: the bundled rules know it", "fuel", before.category)

        merchants.update(snapshot)
        assertEquals("fuel", build().category)
    }

    @Test
    fun aStoredCategoryIsSettledByTheCatalogThatArrivesLater() {
        val corrections = InMemoryCategoryOverrideStore()
        val merchants = CatalogMerchants(corrections)
        merchants.update(snapshot)
        val known = snapshot.spendCategories.first { it.id != "fuel" }.id
        assertEquals("one with none gets it", "fuel", merchants.recategorised("sample petrol pump", null))
        assertEquals("one the catalog has is kept", known, merchants.recategorised("sample petrol pump", known))
        assertEquals("one it does not have goes", "fuel", merchants.recategorised("sample petrol pump", "no_such_category"))
        assertNull(merchants.recategorised("zzz unknown", "no_such_category"))
        corrections.put(CategoryOverride("sample petrol pump", null))
        assertNull("the user said none", merchants.recategorised("sample petrol pump", null))
    }
}
