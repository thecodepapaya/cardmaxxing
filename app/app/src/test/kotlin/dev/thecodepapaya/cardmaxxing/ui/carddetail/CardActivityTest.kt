package dev.thecodepapaya.cardmaxxing.ui.carddetail

import dev.thecodepapaya.cardmaxxing.core.domain.EVENT_ORDER
import dev.thecodepapaya.cardmaxxing.core.model.Event
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentId
import dev.thecodepapaya.cardmaxxing.core.model.OwnTransfer
import dev.thecodepapaya.cardmaxxing.core.model.Spend
import dev.thecodepapaya.cardmaxxing.ui.preview.CardDetailSamples
import dev.thecodepapaya.cardmaxxing.ui.preview.FakeData
import dev.thecodepapaya.cardmaxxing.ui.preview.FakeUiSource
import dev.thecodepapaya.cardmaxxing.ui.preview.WalletSamples
import dev.thecodepapaya.cardmaxxing.ui.source.UiEnv
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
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

/** "All activity": every row of a card, by month, and the same answers as on Card detail. */
@OptIn(ExperimentalCoroutinesApi::class)
class CardActivityTest {
    private val dispatcher = UnconfinedTestDispatcher()

    @Before fun setUp() = Dispatchers.setMain(dispatcher)
    @After fun tearDown() = Dispatchers.resetMain()

    private fun CardActivityUiState.rows() = months.flatMap { it.rows }

    private fun TestScope.model(source: FakeUiSource, id: InstrumentId = FakeData.SAVINGS): CardActivityViewModel =
        CardActivityViewModel(UiEnv(source, Clock.fixed(FakeData.NOW, ZoneOffset.UTC), appScope = backgroundScope, work = dispatcher), id)
            .also { vm -> backgroundScope.launch(dispatcher) { vm.state.collect {} } }

    @Test fun everyRowIsThereNewestFirstAndStartsLikeRecentActivity() {
        val history = CardDetailSamples.longHistory(3_000)
        val s = CardDetailSamples.activityOf(FakeData.SAVINGS, history.shuffled(java.util.Random(7)) + FakeData.events.filter { it.instrumentId != FakeData.SAVINGS })
        assertEquals(history.sortedWith(EVENT_ORDER.reversed()).map { it.id.value }, s.rows().map { it.key })

        val detail = CardDetailSamples.accountLong
        assertEquals(CardDetailPresenter.RECENT, detail.recent.size)
        assertTrue(detail.moreActivity)
        assertEquals(detail.recent, CardDetailSamples.activity.rows().take(CardDetailPresenter.RECENT))
    }

    @Test fun seeAllIsOfferedOnlyWhenThereIsMore() {
        fun more(n: Int) = CardDetailSamples.build(FakeData.SAVINGS, events = CardDetailSamples.longHistory(n)).let { it.recent.size to it.moreActivity }
        assertEquals(20 to false, more(20))
        assertEquals(20 to true, more(21))
        assertFalse(CardDetailSamples.account.moreActivity)
    }

    @Test fun monthsAreIndianAndNameTheYearOnlyWhenItIsAnother() {
        fun at(s: String, n: Int): Event = CardDetailSamples.saidSpend.copy(id = dev.thecodepapaya.cardmaxxing.core.model.EventId("sms:m$n:0"), occurredAt = Instant.parse(s))
        // 19:00 UTC on 30 November is already December in India; after today (23 December) nothing is listed.
        val s = CardDetailSamples.activityOf(FakeData.SAVINGS, listOf(at("2026-11-30T19:00:00Z", 1), at("2026-11-30T18:00:00Z", 2), at("2025-12-31T10:00:00Z", 3), at("2026-12-28T10:00:00Z", 4)))
        assertEquals(listOf("December", "November", "December 2025"), s.months.map { it.label.replace('\u00A0', ' ') })
        assertEquals(listOf("2026-12", "2026-11", "2025-12"), s.months.map { it.key })
        assertEquals(LocalDate.of(2026, 12, 23), FakeData.TODAY)
    }

    @Test fun cardsAndWalletsReadAsOnTheirOwnPage() {
        for (id in listOf(FakeData.AURORA, WalletSamples.HARBOUR)) {
            val all = CardActivityPresenter.build(id, FakeData.catalog, WalletSamples.instruments, WalletSamples.events, FakeData.TODAY)
            assertEquals(WalletSamples.detail(id).recent, all.rows())
        }
    }

    @Test fun nothingYetAndACardThatIsGone() {
        val empty = CardDetailSamples.activityOf(FakeData.SAVINGS, emptyList())
        assertTrue(empty.months.isEmpty() && !empty.loading && !empty.notFound && empty.name.isNotEmpty())
        assertTrue(CardDetailSamples.activityOf(InstrumentId("gone"), FakeData.events).notFound)
    }

    @Test fun anOldTransferCanBeSaidToBeASpendAndTakenBack() = runTest(dispatcher) {
        val history = CardDetailSamples.longHistory()
        val old = history.last { it is OwnTransfer }
        assertTrue("older than Recent activity", history.indexOf(old) > CardDetailPresenter.RECENT)
        val source = FakeUiSource(events = history)
        val vm = model(source)
        fun row() = vm.state.value.rows().single { it.key == old.id.value }

        val transfer = row()
        assertEquals("This was a spend", transfer.move!!.action)
        vm.sayMove(transfer.move)
        assertEquals("This went to my Northwind card", row().move!!.action)
        assertFalse(row().payment)
        assertEquals("Now counted in your spending", vm.state.value.message)
        vm.messageShown()
        assertNull(vm.state.value.message)

        vm.sayMove(row().move!!)
        assertEquals(transfer, row())
        assertEquals("No longer in your total spending", vm.state.value.message)
        vm.undoMove(vm.state.value.undoMove!!)
        assertTrue(source.events.value.single { it.id == old.id } is Spend)

        val before = row()
        source.writeError = IllegalStateException("disk full")
        vm.sayMove(before.move!!)
        assertTrue(vm.state.value.messageFailed)
        assertNull("nothing to undo", vm.state.value.undoMove)
        assertEquals(before, row())
    }

    @Test fun theHintGoesWithTheLastTransfer() {
        assertTrue(CardDetailSamples.activity.hasOwnMoves)
        assertFalse(CardDetailSamples.activityOf(FakeData.SAVINGS, listOf(CardDetailSamples.saidSpend)).hasOwnMoves)
    }

    @Test fun theListFollowsACardThatBecameOneWithAnother() = runTest(dispatcher) {
        val source = FakeUiSource(events = CardDetailSamples.longHistory(5))
        val vm = model(source, InstrumentId("gone"))
        testScheduler.advanceTimeBy(1_000)
        assertTrue(vm.state.value.notFound)
        source.movedCards.value = mapOf(InstrumentId("gone") to FakeData.SAVINGS)
        assertEquals(5, vm.state.value.rows().size)
    }

    @Test fun aMergeWhileTheListIsOpenNeverShowsItAsGone() = runTest(dispatcher) {
        val history = CardDetailSamples.longHistory(5)
        val source = FakeUiSource(events = history)
        val vm = model(source)
        val seen = mutableListOf<CardActivityUiState>()
        backgroundScope.launch(dispatcher) { vm.state.collect { seen += it } }
        // The card goes first, and where it went is known a moment later, as in RepositoryUiSource.
        source.instruments.value = source.instruments.value.filter { it.id != FakeData.SAVINGS }
        testScheduler.advanceTimeBy(50)
        source.movedCards.value = mapOf(FakeData.SAVINGS to FakeData.AURORA)
        source.events.value = history.map { if (it is Spend) it.copy(instrumentId = FakeData.AURORA) else it }
        testScheduler.advanceTimeBy(1_000)
        assertTrue(seen.none { it.notFound })
        assertEquals(CardDetailSamples.activityOf(FakeData.AURORA, source.events.value).months, vm.state.value.months)

        // A card that is gone for good is said to be.
        source.movedCards.value = emptyMap()
        testScheduler.advanceTimeBy(1_000)
        assertTrue(vm.state.value.notFound)
    }
}
