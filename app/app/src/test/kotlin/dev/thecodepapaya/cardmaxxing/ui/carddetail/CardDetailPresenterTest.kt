package dev.thecodepapaya.cardmaxxing.ui.carddetail

import dev.thecodepapaya.cardmaxxing.ui.preview.CardDetailSamples
import dev.thecodepapaya.cardmaxxing.ui.preview.FakeData
import dev.thecodepapaya.cardmaxxing.ui.preview.FakeUiSource
import dev.thecodepapaya.cardmaxxing.ui.source.UiEnv
import dev.thecodepapaya.cardmaxxing.ui.source.UiSource
import dev.thecodepapaya.cardmaxxing.core.model.EntitlementStatus
import dev.thecodepapaya.cardmaxxing.core.model.Event
import java.time.Clock
import java.time.ZoneOffset
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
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

/** The card detail presenter's display fields and the view model's error and retry path (synthetic data only). */
@OptIn(ExperimentalCoroutinesApi::class)
class CardDetailPresenterTest {
    private val dispatcher = UnconfinedTestDispatcher()

    @Before fun setUp() = Dispatchers.setMain(dispatcher)
    @After fun tearDown() = Dispatchers.resetMain()

    @Test fun statedBillDueTodayWithMinimumPaid() {
        val s = CardDetailSamples.credit
        assertEquals("Northwind Aurora Credit", s.title)
        assertEquals("Credit card · Northwind", s.subtitle)
        val c = s.cycle!!
        assertEquals(PaymentStanding.MINIMUM_PAID, c.standing)
        assertEquals(DueUrgency.SOON, c.urgency)
        assertEquals("23", c.dueDay)
        assertEquals("Dec", c.dueMonth)
        assertEquals("₹18,450", c.statementTotal)
        assertEquals("₹10,000", c.paidSoFar)
        assertEquals("5 Dec", c.statementDate)
        assertEquals("5 Jan", c.predictedStatementShort)
        assertEquals("13 days left", c.daysLeft)
        assertEquals("6\u00A0Dec", c.cycleStartShort)
        assertEquals("5\u00A0Jan", c.cycleEndShort)
        assertEquals("Credit card", s.kindLabel)
        assertEquals("Northwind", s.issuer)
        assertEquals(18f / 31f, c.cycleFraction, 1e-6f)
        val lounge = s.benefits.single()
        assertEquals(1, lounge.count)
        assertEquals("of 2 visits left this month", lounge.countCaption)
    }

    @Test fun unpaidBillPastItsDueDateIsOverdue() {
        val c = CardDetailSamples.overdue.cycle!!
        assertEquals(PaymentStanding.OVERDUE, c.standing)
        assertEquals(DueUrgency.OVERDUE, c.urgency)
        assertEquals("₹18,450", c.dueAmount)
        assertNull(c.paidSoFar)
    }

    @Test fun predictedBillIsCalmAndBenefitsPutUsableFirst() {
        val s = CardDetailSamples.estimated
        assertEquals(PaymentStanding.PREDICTED, s.cycle!!.standing)
        assertEquals(DueUrgency.CALM, s.cycle!!.urgency)
        assertNull(s.cycle!!.statementTotal)
        assertEquals(listOf(EntitlementStatus.UNLOCKED, EntitlementStatus.LOCKED), s.benefits.map { it.status })
        assertNull("a locked benefit has no 'left' count", s.benefits.last().count)
    }

    @Test fun missingCatalogAndUnknownCycle() {
        val noCatalog = CardDetailSamples.catalogMissing
        assertTrue(noCatalog.catalogMissing)
        assertFalse(noCatalog.needsMapping)
        assertTrue(noCatalog.benefits.isEmpty())
        assertEquals("Credit card", noCatalog.title)
        assertEquals("", noCatalog.subtitle)

        val unmapped = CardDetailSamples.unmapped
        assertTrue(unmapped.needsMapping)
        assertNull(unmapped.cycle)
        assertEquals("₹0", unmapped.monthSpend)
        assertEquals("1 – 23 Dec", unmapped.monthWindow)
        assertFalse(CardDetailSamples.account.showsBenefits)
    }

    @Test fun transactionRowsHaveUniqueKeys() {
        val keys = CardDetailSamples.credit.recent.map { it.key }
        assertEquals(keys.size, keys.toSet().size)
    }

    @Test fun recentActivityTitleCasesMerchantsAndKeepsTimesWhole() {
        val recent = CardDetailSamples.credit.recent
        assertEquals(listOf("Payment received", "Acme Store", "Acme Store", "Blue Kettle Cafe"), recent.map { it.title })
        // "16 Dec" and "3:10 PM" never break across lines.
        assertTrue(recent.all { "\u00A0AM" in it.subtitle || "\u00A0PM" in it.subtitle })
        assertTrue(recent.none { Regex("""\d [AP]M""").containsMatchIn(it.subtitle) })
    }

    @Test fun benefitExplanationIsScopedToTheCard() {
        val lounge = CardDetailSamples.credit.benefits.first()
        assertEquals("Included with the card", lounge.explanation)
        assertEquals(
            "Spend ₹14,000 more this quarter to unlock 1",
            CardDetailPresenter.cardScopedExplanation("0 railway lounge visits this quarter on Lakeshore Harbor Credit x7720: spend ₹14,000 more this quarter to unlock 1", "7720", hasHeadline = false),
        )
        // The "(1 of 2 used)" note goes only when the count headline already says it.
        assertEquals(
            "Included with the card (1 of 2 used)",
            CardDetailPresenter.cardScopedExplanation("1 visit this month on Card x4401: included with the card (1 of 2 used)", "4401", hasHeadline = false),
        )
        assertEquals("Odd shape kept", CardDetailPresenter.cardScopedExplanation("Odd shape kept", "4401", hasHeadline = true))
    }

    @Test fun accountCarriesDigitsForTheGlyph() {
        assertEquals("4401", CardDetailSamples.credit.last4)
        assertTrue(CardDetailSamples.account.balances.isNotEmpty())
    }

    @Test fun failedReadShowsErrorAndRetryRecovers() = runTest(dispatcher) {
        val fake = FakeUiSource()
        var fail = true
        val source = object : UiSource by fake {
            override val events: Flow<List<Event>> = flow {
                if (fail) error("database locked")
                emit(FakeData.events)
            }
        }
        val vm = CardDetailViewModel(UiEnv(source, Clock.fixed(FakeData.NOW, ZoneOffset.UTC)), FakeData.AURORA)
        backgroundScope.launch(dispatcher) { vm.state.collect {} }
        assertTrue(vm.state.value.error)
        assertFalse(vm.state.value.loading)
        fail = false
        vm.retry()
        assertFalse(vm.state.value.error)
        assertEquals("Northwind Aurora Credit x4401", vm.state.value.name)
    }
}
