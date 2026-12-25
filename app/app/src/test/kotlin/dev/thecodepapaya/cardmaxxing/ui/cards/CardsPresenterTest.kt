package dev.thecodepapaya.cardmaxxing.ui.cards

import dev.thecodepapaya.cardmaxxing.core.parsing.detect.BankSenderList
import dev.thecodepapaya.cardmaxxing.core.model.catalog.Network
import dev.thecodepapaya.cardmaxxing.core.model.Instrument
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentId
import dev.thecodepapaya.cardmaxxing.ui.carddetail.DueUrgency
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
        assertEquals("Updated 2 days ago", b.provenance)

        val savings = s.bankAccounts.single().balance!!
        assertTrue(savings.estimated)
        assertTrue(savings.provenance.startsWith("Last bank update"))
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
        assertEquals("21 Dec", row.foundOn?.replace('\u00A0', ' '))
        assertEquals("First seen in an SMS on 21 Dec", row.foundCaption?.replace('\u00A0', ' '))
        assertEquals("Northwind credit card", row.title)
        assertEquals("Northwind", row.issuer)
        assertEquals(listOf(true, true, false), row.mappingOptions.map { it.sameIssuer })
        assertEquals("Northwind · RuPay · works with UPI", row.mappingOptions[1].detail)
        assertEquals("RuPay · works with UPI", row.mappingOptions[1].shortDetail)
    }

    @Test fun mappedCardMovesToItsSectionWithoutAFoundCaption() {
        val s = CardsPreviewStates.populatedMapped
        assertTrue(s.newlyDetected.isEmpty())
        val row = s.creditCards.single { it.id == f.NEW_CARD }
        assertNull(row.foundCaption)
        assertFalse(row.needsMapping)
    }

    @Test fun onlyAnEmptyPhoneIsEmpty() {
        assertTrue(CardsPreviewStates.empty.isEmpty)
        assertFalse(CardsPreviewStates.populated.isEmpty)
    }

    @Test fun rowsSayWhatMattersNow() {
        val s = CardsPreviewStates.populated
        fun glance(id: InstrumentId) = s.find(id.value)?.glance
        val aurora = glance(f.AURORA)!!
        assertEquals("₹8,450 due today", aurora.bill)
        assertEquals(DueUrgency.SOON, aurora.billUrgency)
        // Net of the refund in this cycle: ₹4,809 of purchases less ₹560.
        assertEquals("₹4,249 spent since last bill", aurora.spend)
        assertEquals("1 domestic lounge visit left", aurora.benefit)
        assertTrue(aurora.benefitReady)
        // An amount that is not a real bill yet says so.
        val harbor = glance(f.HARBOR)!!
        assertEquals("Expected bill ≈ ₹4,500, due 1 Feb 2027", harbor.bill?.replace('\u00A0', ' '))
        assertEquals(DueUrgency.CALM, harbor.billUrgency)
        assertEquals("2 domestic lounge visits left", harbor.benefit)
        assertEquals("₹1,85,500 limit left", harbor.limit)
        // The expected bill is that same ₹4,500, so it is not said twice.
        assertNull(harbor.spend)
        val compass = glance(f.COMPASS)!!
        assertNull(compass.bill)
        assertEquals("₹899 spent this month", compass.spend)
        assertNull("a card without a name has nothing to say yet", glance(f.NEW_CARD))
        assertNull(glance(f.SAVINGS))
    }

    @Test fun aCardKeepsItsThreeMostUsefulLines() {
        val all = CardGlance(bill = "bill", spend = "spend", limit = "limit", benefit = "ready", benefitReady = true)
        assertEquals(all.copy(spend = null), all.trimmed())
        val close = all.copy(benefit = "close", benefitReady = false)
        assertEquals(close.copy(benefit = null), close.trimmed())
        val few = CardGlance(spend = "spend", benefit = "close")
        assertEquals(few, few.trimmed())
        // An estimated limit says so.
        val aurora = CardsPreviewStates.busy.find(f.AURORA.value)!!.glance!!
        assertEquals("≈ ₹2,08,901.50 limit left", aurora.limit?.replace('\u00A0', ' '))
    }

    @Test fun addACardListsBanksByNameWithTheirCards() {
        val banks = CardsPreviewStates.populated.banks
        assertEquals(listOf("Lakeshore", "Meridian", "Northwind"), banks.map { it.name })
        assertEquals(listOf("nwb-aurora-credit", "nwb-pulse-upi-credit"), banks.last().cards.map { it.productId })
        assertEquals("Credit card · RuPay · works with UPI", banks.last().cards.last().detail)
        assertTrue(CardsPreviewStates.noCatalog.banks.isEmpty())
    }

    @Test fun missingCatalogIsAPartialStateNotAnEmptyPicker() {
        val s = CardsPreviewStates.noCatalog
        assertFalse(s.catalogReady)
        // Nothing to pick from, and still a card that can be answered for: the sheet has "My card isn't listed".
        assertTrue(s.newlyDetected.single().mappingOptions.isEmpty())
        assertTrue(s.newlyDetected.single().needsMapping)
        assertEquals(s.newlyDetected.single(), s.asking(f.NEW_CARD.value))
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
        assertTrue(opts.first { it.productId == "nwb-classic-credit" }.detail.endsWith("no longer issued"))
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

    @Test fun addingACardSaysHowItWent() = runTest(dispatcher) {
        val source = FakeUiSource()
        val vm = CardsViewModel(UiEnv(source, java.time.Clock.fixed(FakeData.NOW, java.time.ZoneOffset.UTC)))
        backgroundScope.launch(dispatcher) { vm.state.collect {} }
        vm.addCard("nwb-pulse-upi-credit", "1234")
        assertEquals("add nwb-pulse-upi-credit 1234", source.actions.last())
        val card = vm.state.value.creditCards.single { it.last4 == "1234" }
        assertEquals(AddOutcome.Added(card.id), vm.state.value.added)
        assertNull("the sheet says it, not a snackbar", vm.state.value.message)
        vm.addClosed()
        assertNull(vm.state.value.added)
        source.writeError = IllegalStateException("disk full")
        vm.addCard("nwb-pulse-upi-credit", "5678")
        assertEquals(AddOutcome.Refused("Couldn't add that card. Please try again."), vm.state.value.added)
    }

    /** The same words twice are two answers: the sheet waits for each one. */
    @Test fun eachTryToAddACardIsCounted() = runTest(dispatcher) {
        val source = FakeUiSource().apply { writeError = IllegalStateException("disk full") }
        val vm = CardsViewModel(UiEnv(source, java.time.Clock.fixed(FakeData.NOW, java.time.ZoneOffset.UTC)))
        backgroundScope.launch(dispatcher) { vm.state.collect {} }
        vm.addCard("nwb-pulse-upi-credit", "5678")
        val first = vm.state.value
        vm.addCard("nwb-pulse-upi-credit", "5678")
        assertEquals(first.added, vm.state.value.added)
        assertEquals(first.addAttempt + 1, vm.state.value.addAttempt)
        vm.addClosed()
        vm.addCard("nwb-pulse-upi-credit", "5678")
        assertEquals("a new sheet goes on counting", first.addAttempt + 2, vm.state.value.addAttempt)
    }

    /** The sheet needs to know a save is still running after a rotation, when its own memory of the tap is all it has. */
    @Test fun theStateSaysWhileACardIsBeingAdded() = runTest(dispatcher) {
        val fake = FakeUiSource()
        val saved = kotlinx.coroutines.CompletableDeferred<Unit>()
        val source = object : dev.thecodepapaya.cardmaxxing.ui.source.UiSource by fake {
            override suspend fun addCard(spec: dev.thecodepapaya.cardmaxxing.ui.source.AddCardSpec) = saved.await().let { fake.addCard(spec) }
        }
        val vm = CardsViewModel(UiEnv(source, java.time.Clock.fixed(FakeData.NOW, java.time.ZoneOffset.UTC)))
        backgroundScope.launch(dispatcher) { vm.state.collect {} }
        assertFalse(vm.state.value.adding)
        vm.addCard("nwb-pulse-upi-credit", "1234")
        assertTrue(vm.state.value.adding)
        assertNull(vm.state.value.added)
        saved.complete(Unit)
        assertFalse(vm.state.value.adding)
        assertTrue(vm.state.value.added is AddOutcome.Added)
    }

    @Test fun aCardAlreadyThereIsCalledByItsOwnName() = runTest(dispatcher) {
        val source = FakeUiSource()
        val vm = CardsViewModel(UiEnv(source, java.time.Clock.fixed(FakeData.NOW, java.time.ZoneOffset.UTC)))
        backgroundScope.launch(dispatcher) { vm.state.collect {} }
        // Pulse UPI was picked, but 4401 is the Aurora.
        vm.addCard("nwb-pulse-upi-credit", "4401")
        assertEquals(AddOutcome.Already(FakeData.AURORA, "Northwind Aurora Credit ending\u00A04401", "4401"), vm.state.value.added)
        assertNull("the sheet says it, not a snackbar", vm.state.value.message)
        assertTrue(source.actions.none { it.startsWith("add ") })
    }

    // ----- The suggested bank (P76) ---------------------------------------------------------------------------------

    private fun asked(network: Network? = null, change: (Instrument) -> Instrument = { it }): InstrumentRow {
        val card = change(FakeData.instruments.first { it.id == FakeData.NEW_CARD })
        return CardsPresenter.build(FakeData.catalog, listOf(card), emptyList(), FakeData.NOW, FakeData.TODAY, networks = listOfNotNull(network?.let { card.id to it }).toMap(), bankSenders = { BankSenderList.EMPTY })
            .newlyDetected.single()
    }

    @Test fun aStatedNetworkPutsItsCardFirstAndPicksIt() {
        assertNull(asked().suggestedProduct)
        val row = asked(Network.RUPAY)
        assertTrue(row.fromBankMessages)
        assertEquals("nwb-pulse-upi-credit", row.suggestedProduct)
        assertEquals(listOf("nwb-pulse-upi-credit", "nwb-aurora-credit", "lsb-harbor-credit"), row.mappingOptions.map { it.productId })
        // Declined before: offered, not picked.
        assertNull(asked(Network.RUPAY) { it.copy(declinedProductIds = listOf("nwb-pulse-upi-credit")) }.suggestedProduct)
    }

    @Test fun aCardAddedByHandOrMovedByTheUserIsNotSaidToBeFromMessages() {
        assertFalse(asked { it.copy(discoveredFrom = null) }.fromBankMessages)
        assertFalse(asked { it.copy(movedFrom = listOf("lsb")) }.fromBankMessages)
    }

    @Test fun aNowListedRowPicksNothing() {
        val row = CardsPreviewStates.nowListed.nowListed!!.picker
        assertFalse(row.fromBankMessages)
        assertNull(row.suggestedProduct)
    }
}
