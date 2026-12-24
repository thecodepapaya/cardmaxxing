package dev.thecodepapaya.cardmaxxing.ui.common

import dev.thecodepapaya.cardmaxxing.core.model.InstrumentId
import dev.thecodepapaya.cardmaxxing.ui.preview.FakeData
import org.junit.Assert.assertEquals
import org.junit.Test

/** The short card names used where a row or chip has no room for "ending 4401". Synthetic data only. */
class NamesTest {
    private val f = FakeData
    private val nbsp = '\u00A0'

    private fun tight(id: InstrumentId, names: Names = Names(f.catalog, f.instruments)) = names.tight(id).replace(nbsp, ' ')

    @Test fun tightNamesKeepTheWordThatTellsCardsApart() {
        assertEquals("Aurora ··4401", tight(f.AURORA))
        assertEquals("Compass ··5566", tight(f.COMPASS))
        // Without a product the bank is the name.
        assertEquals("Meridian ··778", tight(f.SAVINGS))
        assertEquals("Northwind ··9087", tight(f.NEW_CARD))
        assertEquals("Unknown", tight(InstrumentId("nope")))
    }

    @Test fun tightNamesWithoutACatalog() {
        assertEquals("Card ··4401", tight(f.AURORA, Names(null, f.instruments)))
        assertEquals("Account ··778", tight(f.SAVINGS, Names(null, f.instruments)))
    }

    @Test fun aNicknameIsKeptWhole() {
        val named = f.instruments.map { if (it.id == f.AURORA) it.copy(nickname = "Travel credit") else it }
        assertEquals("Travel credit ··4401", tight(f.AURORA, Names(f.catalog, named)))
    }

    @Test fun aProductNamedOnlyByItsKindKeepsIt() {
        val catalog = f.catalog.copy(products = f.catalog.products.map { if (it.id == "nwb-aurora-credit") it.copy(shortName = "Northwind Credit Card") else it })
        assertEquals("Credit ··4401", tight(f.AURORA, Names(catalog, f.instruments)))
    }
}
