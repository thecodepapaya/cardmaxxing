package dev.thecodepapaya.cardmaxxing.ui.cards

import dev.thecodepapaya.cardmaxxing.ui.preview.FakeData
import dev.thecodepapaya.cardmaxxing.ui.preview.FakeUiSource
import dev.thecodepapaya.cardmaxxing.ui.source.UiEnv
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class CardsPresenterTest {
    private val f = FakeData

    @Test fun rowsCarryBalanceWithProvenance() {
        val s = CardsPreviewStates.populated
        val harbor = s.creditCards.first { it.id == f.HARBOR }
        assertEquals("Lakeshore Harbor Credit", harbor.title)
        assertEquals("7720", harbor.last4)
        val b = harbor.balance!!
        assertEquals("Available limit", b.label)
        assertEquals("₹1,85,500", b.amount)
        assertFalse(b.estimated)
        assertEquals("Observed 2 days ago", b.provenance)

        val savings = s.bankAccounts.single().balance!!
        assertTrue(savings.estimated)
        assertTrue(savings.provenance.startsWith("Last observed"))
        // Re-anchoring is never surfaced (D47).
        assertFalse(savings.provenance.contains("correct", ignoreCase = true))
    }

    @Test fun rowsWithoutBalanceNameIssuerAndNetwork() {
        val aurora = CardsPreviewStates.populated.creditCards.first { it.id == f.AURORA }
        assertNull(aurora.balance)
        assertEquals("Northwind · Visa", aurora.detail)
    }

    @Test fun newCardSaysWhenItWasFoundAndGroupsSameIssuerFirst() {
        val row = CardsPreviewStates.populated.newlyDetected.single()
        assertEquals("21 Dec", row.foundOn)
        assertEquals("Northwind credit card", row.title)
        assertEquals("Northwind", row.issuer)
        assertEquals(listOf(true, true, false), row.mappingOptions.map { it.sameIssuer })
        assertEquals("Northwind · RuPay · UPI", row.mappingOptions[1].detail)
        assertEquals("RuPay · UPI", row.mappingOptions[1].shortDetail)
    }

    @Test fun mappedCardMovesToItsSectionWithoutAFoundCaption() {
        val s = CardsPreviewStates.populatedMapped
        assertTrue(s.newlyDetected.isEmpty())
        val row = s.creditCards.single { it.id == f.NEW_CARD }
        assertNull(row.foundCaption)
        assertFalse(row.needsMapping)
    }

    @Test fun summaryCountsEachKind() {
        assertEquals("4 cards · 1 account", CardsPreviewStates.populated.summary)
        assertNull(CardsPreviewStates.empty.summary)
        assertTrue(CardsPreviewStates.empty.isEmpty)
        assertFalse(CardsPreviewStates.populated.isEmpty)
    }

    @Test fun missingCatalogIsAPartialStateNotAnEmptyPicker() {
        val s = CardsPreviewStates.noCatalog
        assertFalse(s.catalogReady)
        assertTrue(s.newlyDetected.single().mappingOptions.isEmpty())
        assertTrue(CardsPreviewStates.populated.catalogReady)
        // No "Credit card / Credit card": without a catalog there is no second line to repeat the kind.
        assertEquals("", s.creditCards.first().detail)
    }

    @Test fun findLooksAcrossSections() {
        val s = CardsPreviewStates.busy
        assertEquals(f.SAVINGS, s.find(f.SAVINGS.value)?.id)
        assertTrue(s.archived.isNotEmpty())
        assertEquals(s.archived.first().id, s.find(s.archived.first().id.value)?.id)
        assertNull(s.find("nope"))
        assertEquals(2, s.newlyDetected.size)
    }

    @Test fun discontinuedProductsAreLabelledAndSortedAfterActiveOnes() {
        val opts = CardsPreviewStates.newCard.mappingOptions
        val northwind = opts.filter { it.sameIssuer }.map { it.productId }
        assertEquals("nwb-classic-credit", northwind.last())
        assertTrue(opts.first { it.productId == "nwb-classic-credit" }.detail.endsWith("discontinued"))
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class CardsViewModelErrorTest {
    private val dispatcher = UnconfinedTestDispatcher()

    @Before fun setUp() = Dispatchers.setMain(dispatcher)
    @After fun tearDown() = Dispatchers.resetMain()

    /** A source whose instruments flow fails once, then works. */
    private class FlakySource : dev.thecodepapaya.cardmaxxing.ui.source.UiSource by FakeUiSource() {
        var failures = 1
        val good = MutableStateFlow(FakeData.instruments)
        override val instruments: Flow<List<dev.thecodepapaya.cardmaxxing.core.model.Instrument>> = flow {
            if (failures-- > 0) throw IllegalStateException("database closed")
            good.collect { emit(it) }
        }
    }

    @Test fun failureShowsErrorAndRetryRecovers() = runTest(dispatcher) {
        val env = UiEnv(FlakySource(), java.time.Clock.fixed(FakeData.NOW, java.time.ZoneOffset.UTC))
        val vm = CardsViewModel(env)
        backgroundScope.launch(dispatcher) { vm.state.collect {} }
        assertTrue(vm.state.value.error)
        assertFalse(vm.state.value.loading)
        vm.retry()
        assertFalse(vm.state.value.error)
        assertEquals(1, vm.state.value.newlyDetected.size)
    }
}
