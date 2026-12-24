package dev.thecodepapaya.cardmaxxing.ui.carddetail

import dev.thecodepapaya.cardmaxxing.ui.preview.CardDetailSamples
import dev.thecodepapaya.cardmaxxing.ui.preview.FakeData
import dev.thecodepapaya.cardmaxxing.ui.preview.FakeUiSource
import dev.thecodepapaya.cardmaxxing.ui.source.UiEnv
import dev.thecodepapaya.cardmaxxing.ui.source.UiSource
import dev.thecodepapaya.cardmaxxing.core.model.EntitlementStatus
import dev.thecodepapaya.cardmaxxing.core.model.Event
import dev.thecodepapaya.cardmaxxing.core.model.catalog.PeriodType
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
        assertEquals("13 days to next bill", c.daysLeft)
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

    @Test fun spentSinceTheLastBillTakesRefundsOff() {
        // ₹4,809 of purchases and a ₹560 refund in this cycle.
        assertEquals("₹4,249", CardDetailSamples.credit.cycle!!.spendThisCycle)
    }

    @Test fun anUnknownBillDateCanBeSetHere() = runTest(dispatcher) {
        val source = FakeUiSource()
        val vm = CardDetailViewModel(UiEnv(source, Clock.fixed(FakeData.NOW, ZoneOffset.UTC)), FakeData.NEW_CARD)
        backgroundScope.launch(dispatcher) { vm.state.collect {} }
        assertEquals("We don't know this card's bill date yet.", vm.state.value.cycleMissingHint)
        assertEquals(FakeData.NEW_CARD, vm.state.value.billDate?.instrumentId)
        vm.setBillDay(20)
        assertEquals("override ${FakeData.NEW_CARD.value} 20", source.actions.last())
        assertNull(vm.state.value.cycleMissingHint)
        assertEquals(20, vm.state.value.billDate?.overrideDay)
        assertNull("no bill, no bill date", CardDetailSamples.account.billDate)
    }

    @Test fun transactionRowsHaveUniqueKeys() {
        val keys = CardDetailSamples.credit.recent.map { it.key }
        assertEquals(keys.size, keys.toSet().size)
    }

    @Test fun recentActivityTitleCasesMerchantsAndNamesOnlyTheDay() {
        val recent = CardDetailSamples.credit.recent
        assertEquals(listOf("Payment received", "Acme Store", "Acme Store", "Blue Kettle Cafe"), recent.map { it.title })
        // "16 Dec" never breaks across lines, and there is no time to wrap.
        assertEquals(listOf("18\u00A0Dec", "16\u00A0Dec", "14\u00A0Dec", "8\u00A0Dec"), recent.map { it.subtitle.substringAfterLast(" · ") })
        assertEquals("only a bill payment gets the icon", listOf(true, false, false, false), recent.map { it.payment })
    }

    @Test fun benefitsExplainThemselvesInPlainWords() {
        fun String.plain() = replace('\u00A0', ' ')
        val lounge = CardDetailSamples.credit.benefits.first()
        assertEquals("Domestic airport lounge visits", lounge.title)
        assertEquals("Comes with your card.", lounge.explanation)
        assertEquals("Use by 31 Dec", lounge.caption?.plain())
        assertEquals("Show this card at the lounge.", lounge.howTo)
        assertEquals(
            "From Northwind's terms, checked 13 Dec. Confirm before you travel.",
            lounge.terms?.plain(),
        )
        assertEquals("https://bank.example/terms/nwb-aurora-credit", lounge.termsUrl)

        val (airport, railway) = CardDetailSamples.estimated.benefits
        assertEquals("Unlocked because you spent ₹61,000 last quarter.", airport.explanation)
        assertEquals("Spend ₹14,000 more by 31 Dec to unlock 1 visit.", railway.explanation.plain())
        assertTrue("the number stays with its noun", railway.explanation.endsWith("1\u00A0visit."))
        assertEquals(BenefitStage.NOW, airport.stage)
        assertEquals(BenefitStage.CLOSE, railway.stage)
    }

    /** The one benefit of the Aurora card, its rule running over [period], in [status]. */
    private fun rowIn(status: EntitlementStatus, period: PeriodType): BenefitRow {
        val base = FakeData.entitlements.entitlements.first { it.instrumentId == FakeData.AURORA }
        val catalog = FakeData.catalog.copy(
            benefitRules = FakeData.catalog.benefitRules.map { if (it.id == base.ruleId) it.copy(period = period, spendGate = null) else it },
        )
        val e = base.copy(status = status, quota = null, used = null, available = null, period = null)
        return CardDetailPresenter.build(
            id = FakeData.AURORA, catalog = catalog, instruments = FakeData.instruments, events = emptyList(), balances = emptyList(),
            cycles = emptyList(), entitlements = FakeData.entitlements.copy(entitlements = listOf(e)), now = FakeData.NOW, today = FakeData.TODAY,
        ).benefits.single()
    }

    @Test fun aBenefitWithNothingToReportHasNoStatusLabel() {
        val row = rowIn(EntitlementStatus.INFO, PeriodType.CALENDAR_MONTH)
        assertEquals("", row.statusLabel)
        assertEquals("Check your card app to see if you've had this.", row.explanation)
        assertEquals(BenefitStage.REST, row.stage)
    }

    @Test fun aBenefitMissingADetailSaysWhichOne() {
        val billDate = rowIn(EntitlementStatus.NEEDS_SETUP, PeriodType.STATEMENT_CYCLE)
        assertEquals("Add bill date", billDate.statusLabel)
        // The bill date is set on this very screen, so Settings is not mentioned.
        assertEquals("Set this card's bill date and we'll start counting.", billDate.explanation)
        val cardYear = rowIn(EntitlementStatus.NEEDS_SETUP, PeriodType.CARD_ANNIVERSARY_YEAR)
        assertEquals("Needs a detail", cardYear.statusLabel)
        assertEquals("We can't show your progress because we don't know when your card year starts.", cardYear.explanation)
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
        assertEquals("Northwind Aurora Credit ending 4401", vm.state.value.name)
    }
}
