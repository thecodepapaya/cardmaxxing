package app.cccompare.android.sms

import app.cccompare.android.net.Fixtures
import app.cccompare.core.model.Paise
import app.cccompare.core.model.ParseStatus
import app.cccompare.core.model.ParserVersion
import app.cccompare.core.model.Spend
import app.cccompare.core.model.catalog.CatalogSnapshot
import app.cccompare.core.model.serialization.CoreJson
import app.cccompare.core.parsing.pipeline.DefaultEventFactory
import app.cccompare.core.ports.ParsedFields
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
        assertNull("no catalog installed: no category", before.category)

        merchants.update(snapshot)
        assertEquals("fuel", build().category)
    }
}
