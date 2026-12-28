package dev.thecodepapaya.cardmaxxing.ui.spend

import dev.thecodepapaya.cardmaxxing.ui.preview.CardDetailSamples
import dev.thecodepapaya.cardmaxxing.ui.preview.SpendFakeData
import dev.thecodepapaya.cardmaxxing.core.model.Paise
import androidx.lifecycle.SavedStateHandle
import dev.thecodepapaya.cardmaxxing.ui.preview.FakeData
import dev.thecodepapaya.cardmaxxing.ui.preview.FakeUiSource
import dev.thecodepapaya.cardmaxxing.ui.source.UiEnv
import dev.thecodepapaya.cardmaxxing.core.model.Event
import dev.thecodepapaya.cardmaxxing.core.model.EventId
import dev.thecodepapaya.cardmaxxing.core.model.Refund
import dev.thecodepapaya.cardmaxxing.core.model.Spend
import dev.thecodepapaya.cardmaxxing.core.model.Rail
import java.time.Clock
import java.time.ZoneOffset
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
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

@OptIn(ExperimentalCoroutinesApi::class)
class SpendViewModelTest {
    private val dispatcher = UnconfinedTestDispatcher()
    private lateinit var source: FakeUiSource
    private lateinit var env: UiEnv

    @Before fun setUp() {
        Dispatchers.setMain(dispatcher)
        source = FakeUiSource()
        env = UiEnv(source, Clock.fixed(FakeData.NOW, ZoneOffset.UTC))
    }

    @After fun tearDown() = Dispatchers.resetMain()

    private fun <T> TestScope.collect(flow: StateFlow<T>) {
        backgroundScope.launch(dispatcher) { flow.collect {} }
    }

    @Test fun pickedFiltersComeBackFromSavedState() = runTest(dispatcher) {
        val saved = SavedStateHandle()
        val first = SpendViewModel(env, saved = saved)
        first.setPeriod(SpendPeriod.LAST_MONTH)
        first.setInstrument(FakeData.HARBOR)
        first.setRail(Rail.UPI)
        first.setCategoryFilter("travel")
        fun again() = SpendViewModel(env, saved = saved).state.value.filters
        assertEquals(SpendFilters(SpendPeriod.LAST_MONTH, FakeData.HARBOR, Rail.UPI, "travel"), again())
        // "Other" survives as itself; no category filter survives as none.
        first.setCategoryFilter("")
        assertEquals("", again().category)
        first.setCategoryFilter(null)
        assertNull(again().category)
    }

    @Test fun correctingACategoryRecategorisesTheMerchantAndSaysSo() = runTest(dispatcher) {
        val vm = SpendViewModel(env, saved = SavedStateHandle())
        collect(vm.state)
        val acme = vm.state.value.transactions.first { it.id == "sms:a2:0" }
        vm.setCategory(acme, "dining")
        assertEquals("category sms:a2:0 dining", source.actions.last())
        // The refund at the same merchant moved too, so groceries lost both.
        assertTrue(vm.state.value.transactions.filter { it.title == "Acme Store" }.all { it.categoryId == "dining" })
        assertEquals("All Acme Store spends now count as Dining", vm.state.value.message)
        assertFalse(vm.state.value.messageIsError)
        vm.messageShown()
        assertNull(vm.state.value.message)
    }

    /**
     * The whole correction path the Spend screen uses: a row the user may recategorise, its sheet's choices (the
     * catalog's spend categories), and the pick reaching the source for that row's merchant with the chosen id.
     */
    @Test fun pickingACategoryReachesTheSourceForThatMerchant() = runTest(dispatcher) {
        val calls = mutableListOf<Pair<String?, String?>>()
        val recording = object : dev.thecodepapaya.cardmaxxing.ui.source.UiSource by source {
            override suspend fun setMerchantCategory(eventId: EventId, categoryId: String?): Boolean {
                val e = source.events.value.first { it.id == eventId }
                calls += ((e as? Spend)?.merchantKey ?: (e as? Refund)?.merchantKey) to categoryId
                return source.setMerchantCategory(eventId, categoryId)
            }
        }
        val vm = SpendViewModel(UiEnv(recording, Clock.fixed(FakeData.NOW, ZoneOffset.UTC)), saved = SavedStateHandle())
        collect(vm.state)
        val state = vm.state.value
        assertEquals(FakeData.catalog.spendCategories.map { it.id }.toSet(), state.categoryChoices.map { it.id }.toSet())
        val acme = state.transactions.first { it.title == "Acme Store" && !it.refund }
        assertTrue(acme.canRecategorise)

        vm.setCategory(acme, state.categoryChoices.first { it.label == "Travel" }.id)

        assertEquals(listOf<Pair<String?, String?>>("acme store" to "travel"), calls)
        assertTrue(vm.state.value.transactions.filter { it.title == "Acme Store" }.all { it.categoryId == "travel" })
        assertEquals("All Acme Store spends now count as Travel", vm.state.value.message)
    }

    @Test fun sameCategoryOrNoMerchantDoesNothing() = runTest(dispatcher) {
        val vm = SpendViewModel(env, saved = SavedStateHandle())
        collect(vm.state)
        val cafe = vm.state.value.transactions.first { it.id == "sms:a1:0" }
        vm.setCategory(cafe, "dining")
        vm.setCategory(cafe.copy(canRecategorise = false), "travel")
        assertFalse(source.actions.any { it.startsWith("category") })
    }

    @Test fun aFailedCorrectionShowsAMessageInsteadOfCrashing() = runTest(dispatcher) {
        val vm = SpendViewModel(env, saved = SavedStateHandle())
        collect(vm.state)
        source.writeError = IllegalStateException("disk full")
        vm.setCategory(vm.state.value.transactions.first { it.id == "sms:a1:0" }, "travel")
        assertEquals("Couldn't change the category. Try again", vm.state.value.message)
        assertTrue(vm.state.value.messageIsError)
    }

    @Test fun clearFiltersKeepsThePeriod() = runTest(dispatcher) {
        val vm = SpendViewModel(env, saved = SavedStateHandle())
        collect(vm.state)
        vm.setPeriod(SpendPeriod.THIS_YEAR)
        vm.setInstrument(FakeData.HARBOR)
        vm.setRail(Rail.UPI)
        vm.setCategoryFilter("travel")
        assertTrue(vm.state.value.filtered)
        vm.clearFilters()
        assertEquals(SpendFilters(period = SpendPeriod.THIS_YEAR), vm.state.value.filters)
    }

    @Test fun allowingSmsFromSpendReadsPastMessages() = runTest(dispatcher) {
        SpendViewModel(env, saved = SavedStateHandle()).smsAllowed()
        assertEquals("backfill", source.actions.last())
    }

    @Test fun aFailingSourceShowsTheErrorStateAndRetryRecovers() = runTest(dispatcher) {
        var fail = true
        val failing = object : dev.thecodepapaya.cardmaxxing.ui.source.UiSource by source {
            override val events: Flow<List<Event>> = flow {
                if (fail) throw IllegalStateException("database closed")
                emitAll(source.events)
            }
        }
        val vm = SpendViewModel(UiEnv(failing, Clock.fixed(FakeData.NOW, ZoneOffset.UTC)), saved = SavedStateHandle())
        collect(vm.state)
        assertTrue(vm.state.value.error)
        assertFalse(vm.state.value.loading)
        fail = false
        vm.retry()
        assertFalse(vm.state.value.error)
        assertEquals("₹9,898", vm.state.value.total)
    }

    @Test fun aTypedRupeeAmountCountsAndCanBeTakenBack() = runTest(dispatcher) {
        source = FakeUiSource().apply { events.value = events.value + SpendFakeData.abroad + SpendFakeData.estimated }
        val vm = SpendViewModel(UiEnv(source, Clock.fixed(FakeData.NOW, ZoneOffset.UTC)), saved = SavedStateHandle())
        collect(vm.state)
        fun row(id: String) = vm.state.value.transactions.first { it.id == source.events.value.first { e -> id in e.id.value }.id.value }
        val before = vm.state.value.total

        vm.setRupees(row("f01"), Paise(210_000))
        assertEquals("₹2,100", row("f01").amount)
        assertTrue(vm.state.value.message!!.endsWith("now counts as ₹2,100"))
        assertTrue(before != vm.state.value.total)

        vm.setRupees(row("f01"), null)
        assertEquals(before, vm.state.value.total)
        assertTrue(vm.state.value.message!!.startsWith("Removed."))

        // With an estimate behind it, that is what counts again.
        vm.setRupees(row("f05"), Paise(250_000))
        assertEquals("₹2,500", row("f05").amount)
        vm.setRupees(row("f05"), null)
        assertEquals("≈ ₹2,418", row("f05").amount)
        assertTrue(vm.state.value.message!!.endsWith("counts as our estimate again"))

        // The bank stated this one: nothing to type.
        val calls = source.actions.size
        vm.setRupees(row("f04"), Paise(1))
        assertEquals(calls, source.actions.size)

        source.writeError = IllegalStateException("disk full")
        vm.setRupees(row("f01"), Paise(210_000))
        assertEquals("Couldn't save the amount. Try again", vm.state.value.message)
        assertTrue(vm.state.value.messageIsError)
    }

    @Test fun aPaymentSaidToBeASpendCanGoBackToATransfer() = runTest(dispatcher) {
        source = FakeUiSource(events = FakeData.events + CardDetailSamples.saidSpend.copy(merchantRaw = null, merchantKey = null))
        val vm = SpendViewModel(UiEnv(source, Clock.fixed(FakeData.NOW, ZoneOffset.UTC)), saved = SavedStateHandle())
        collect(vm.state)
        fun row() = vm.state.value.transactions.firstOrNull { it.id == CardDetailSamples.saidSpend.id.value }
        assertEquals("₹19,898", vm.state.value.total)
        assertTrue("with no shop to correct it still opens", row()!!.opens && !row()!!.canRecategorise)

        vm.sayMove(row()!!.move!!)
        assertEquals(null, row())
        assertEquals("₹9,898", vm.state.value.total)
        assertEquals("No longer in your total spending", vm.state.value.message)

        val first = vm.state.value
        vm.undoMove(first.undoMove!!)
        assertEquals("₹19,898", vm.state.value.total)
        vm.sayMove(row()!!.move!!)
        assertEquals(first.message, vm.state.value.message)
        assertTrue("the same words again are a new message, with an Undo of its own", vm.state.value.messageId != first.messageId)
        vm.undoMove(vm.state.value.undoMove!!)

        source.writeError = IllegalStateException("disk full")
        vm.sayMove(row()!!.move!!)
        assertTrue(vm.state.value.messageIsError)
        assertEquals("₹19,898", vm.state.value.total)
    }
}
