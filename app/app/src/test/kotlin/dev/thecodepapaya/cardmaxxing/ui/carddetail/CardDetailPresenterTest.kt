package dev.thecodepapaya.cardmaxxing.ui.carddetail

import dev.thecodepapaya.cardmaxxing.ui.cards.CardAnswer
import dev.thecodepapaya.cardmaxxing.ui.cards.typedNameInput
import dev.thecodepapaya.cardmaxxing.ui.preview.CardDetailSamples
import dev.thecodepapaya.cardmaxxing.ui.preview.FakeData
import dev.thecodepapaya.cardmaxxing.ui.preview.FakeUiSource
import dev.thecodepapaya.cardmaxxing.ui.source.UiEnv
import dev.thecodepapaya.cardmaxxing.ui.source.UiSource
import dev.thecodepapaya.cardmaxxing.core.domain.CardReporter
import dev.thecodepapaya.cardmaxxing.core.model.EntitlementStatus
import dev.thecodepapaya.cardmaxxing.core.model.Event
import dev.thecodepapaya.cardmaxxing.core.model.EventId
import dev.thecodepapaya.cardmaxxing.core.model.ForeignAmount
import dev.thecodepapaya.cardmaxxing.core.model.Instrument
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentId
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentKind
import dev.thecodepapaya.cardmaxxing.core.model.OwnTransfer
import dev.thecodepapaya.cardmaxxing.core.model.Paise
import dev.thecodepapaya.cardmaxxing.core.model.Rail
import dev.thecodepapaya.cardmaxxing.core.model.RupeeSource
import dev.thecodepapaya.cardmaxxing.core.model.catalog.Network
import dev.thecodepapaya.cardmaxxing.ui.common.Names
import dev.thecodepapaya.cardmaxxing.ui.format.Format
import dev.thecodepapaya.cardmaxxing.ui.source.CardDetails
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
import dev.thecodepapaya.cardmaxxing.ui.preview.PremiumSamples
import dev.thecodepapaya.cardmaxxing.ui.preview.WalletSamples
import dev.thecodepapaya.cardmaxxing.ui.common.OwnMove
import dev.thecodepapaya.cardmaxxing.core.model.BenefitType
import org.junit.Test

/** The card detail presenter's display fields and the view model's error and retry path (synthetic data only). */
@OptIn(ExperimentalCoroutinesApi::class)
class CardDetailPresenterTest {
    private val dispatcher = UnconfinedTestDispatcher()

    @Before fun setUp() = Dispatchers.setMain(dispatcher)
    @After fun tearDown() = Dispatchers.resetMain()

    @Test fun moneyMovedToAnOwnCardSaysWhereItWent() {
        val row = CardDetailSamples.account.recent.single { it.title.startsWith("To your") }
        assertEquals("To your Northwind card", row.title)
        assertEquals("₹10,000", row.amount)
        assertFalse(row.credit)
        assertTrue("an icon, no initials", row.payment)
        assertEquals("only the other payment is spent", "₹250", CardDetailSamples.account.monthSpend)
        fun rowFor(to: Instrument, foreign: ForeignAmount? = null) = CardDetailPresenter.txnRow(
            OwnTransfer(row.key.let(::EventId), FakeData.SAVINGS, FakeData.events.first().occurredAt, FakeData.events.first().source, Paise(100), Rail.UPI, null, to.id, foreign),
            Names(FakeData.catalog, listOf(to)) { null }, FakeData.TODAY,
        )!!
        fun titleFor(to: Instrument) = rowFor(to).title
        val account = FakeData.instruments.single { it.id == FakeData.SAVINGS }
        assertEquals("To your Meridian account", titleFor(account))
        assertEquals("To your own account", titleFor(account.copy(issuerId = "sender:ZZTEST")))
        val abroad = ForeignAmount(500, "USD", RupeeSource.ESTIMATED)
        assertEquals("an estimate says so", Format.estimated(Paise(100)), rowFor(account, abroad).amount)
        assertTrue(rowFor(account, abroad).subtitle.endsWith(Format.money(abroad)))
        assertEquals(Format.money(Paise(100)), rowFor(account, abroad.copy(rupees = RupeeSource.USER)).amount)
    }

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

    @Test fun unmappedAndUnknownCycle() {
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
        val open = FakeData.entitlements.entitlements.first { it.gate?.met == true }
        val abroad = open.copy(gate = open.gate!!.copy(estimatedPaise = Paise(241_827)))
        val said = CardDetailPresenter.benefitRow(abroad, "Lounge", FakeData.TODAY).explanation.plain()
        assertTrue(said, said.endsWith(". We estimated about ₹2,418 of your spending from other currencies, so this may change."))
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

    // ----- Any bank, any card (ui-design.md "Card detail", "Card names"). Invented banks and senders only. -----

    private val any = CardDetailAnyCardSamples

    private fun vm(source: UiSource, id: InstrumentId) = CardDetailViewModel(UiEnv(source, Clock.fixed(FakeData.NOW, ZoneOffset.UTC)), id)

    @Test fun thePromptShowsOnlyWhileTheCardNeedsAnAnswer() {
        fun state(change: (Instrument) -> Instrument): CardDetailUiState {
            val source = FakeUiSource(
                instruments = FakeData.instruments.map { if (it.id == FakeData.NEW_CARD) change(it) else it },
            )
            return any.build(FakeData.NEW_CARD, source)
        }
        assertTrue(state({ it }).needsMapping)
        assertTrue("a card the list no longer holds is asked about again", state({ it.copy(productId = "nwb-gone-credit") }).needsMapping)
        assertFalse("answered: it is this card", state({ it.copy(productId = "nwb-aurora-credit") }).needsMapping)
        assertFalse("answered: it is not listed", state({ it.copy(unlisted = true) }).needsMapping)
        assertFalse("hidden", state({ it.copy(archived = true) }).needsMapping)
        assertFalse(CardDetailSamples.account.needsMapping)
        // The same rule as everywhere else.
        assertTrue(any.fromMessages.needsMapping)
        assertFalse(any.unlisted.needsMapping)
        assertFalse(any.otherBank.needsMapping)
        // The sheet is there to open for every card, never the Cards tab.
        for (s in listOf(any.fromMessages, any.unlisted, any.otherBank, CardDetailSamples.unmapped)) assertTrue(s.title, s.picker != null)
    }

    @Test fun aCardThatIsNotListedHasItsNameItsOneLineAndAWayBackToTheList() {
        val s = any.unlisted
        assertEquals("Northwind Summit", s.title)
        assertEquals("Northwind Summit ending 7001", s.name)
        assertEquals("Credit card · Northwind", s.subtitle)
        assertEquals("Northwind", s.issuerLine)
        assertTrue(s.unlisted)
        assertTrue(s.showsBenefits)
        assertTrue("nothing is listed for it", s.benefits.isEmpty())
        assertTrue("Is it listed now? Choose your card", s.canLookAgain)
        // A listed card is not "not listed", whatever it gives.
        assertFalse(CardDetailSamples.credit.unlisted)
        assertFalse(CardDetailSamples.credit.canLookAgain)
        assertNull(CardDetailSamples.credit.details)
        assertNull("nothing typed to change until it is answered", any.fromMessages.details)
    }

    @Test fun aCardFromABankNobodyListedShowsWhereItCameFrom() {
        val s = any.fromMessages
        assertEquals("Credit card", s.title)
        assertEquals("Credit card ending 4321", s.name)
        assertNull("the title already says the kind", s.kindLabel)
        assertNull("a bank is never guessed from a sender", s.issuer)
        assertEquals("Found in your messages", s.issuerLine)
        assertEquals("Found in your messages", s.subtitle)
        val other = any.otherBank
        assertEquals("Tidewater Harbour Debit", other.title)
        for (st in listOf(s, other, any.unlisted)) {
            for (text in listOf(st.title, st.name, st.subtitle)) assertFalse(text, text.contains("unknown", ignoreCase = true))
        }
    }

    @Test fun cardDetailsStartWithWhatTheUserTyped() {
        val listedBank = any.unlisted.details!!
        assertEquals("Northwind Summit ending 7001", listedBank.cardLabel)
        assertEquals("Summit", listedBank.cardName)
        assertEquals(Network.MASTERCARD, listedBank.network)
        assertTrue(listedBank.asksLimit)
        assertEquals("200000", listedBank.creditLimitRupees)
        val debit = any.otherBank.details!!
        assertEquals("Tidewater Harbour Debit", debit.cardName)
        assertFalse("a debit card has no credit limit", debit.asksLimit)
    }

    @Test fun cardDetailsSaveReplacesWhatWasTyped() {
        val debit = any.otherBank.details!!
        assertEquals("a debit card has no credit limit", CardDetails("Harbour", Network.RUPAY, null), debit.toDetails(" Harbour ", Network.RUPAY, "50000"))
        val credit = any.unlisted.details!!
        assertEquals(CardDetails(null, null, Paise(15_000_000)), credit.toDetails("", null, "150000"))
        assertNull("blank or zero clears the limit", credit.toDetails("Summit", Network.VISA, "0").creditLimit)
        assertEquals(60, typedNameInput("x".repeat(80)).length)
        assertEquals("one line", typedNameInput("one\nline"))
    }

    @Test fun whoReportsOnACardIsShownOnlyWhenSomebodyIsLeftOutOrWasAdded() {
        fun r(key: String, counts: Boolean, n: Int = 1, listed: Boolean = false) = CardReporter(key, listed, counts, n)
        assertNull(CardDetailPresenter.senders(emptyList()))
        assertNull(CardDetailPresenter.senders(listOf(r("TDWTRB", true))))
        assertNull("both of a listed bank's", CardDetailPresenter.senders(listOf(r("NWBANK", true, listed = true), r("NWBALT", true, listed = true))))

        val asks = any.otherSenders.senders!!
        assertEquals(listOf(null, "Count", "Count"), asks.rows.map { it.action })
        assertEquals(listOf("Counted" to "12 messages", "Not counted" to "3 messages", "Not counted" to "1 message"), asks.rows.map { it.status to it.messages })
        assertEquals(listOf("Stop counting", "Stop counting"), any.otherSenderCounted.senders!!.rows.map { it.action })
        assertEquals("the list decides", listOf(null, null), any.otherSendersListedBank.senders!!.rows.map { it.action })
        assertNull(CardDetailSamples.credit.senders)
    }

    @Test fun countingASenderIsSavedForTheCardOnScreen() = runTest(dispatcher) {
        val id = FakeUiSource.OTHER_BANK
        val source = FakeUiSource.withUnknownBanks().apply {
            cardReporters.value = mapOf(id to listOf(CardReporter("TDWTRB", false, true, 2), CardReporter("TDWALT", false, false, 1)))
        }
        val vm = vm(source, id)
        backgroundScope.launch(dispatcher) { vm.state.collect {} }
        vm.countSender("TDWALT", true)
        assertEquals(listOf("count ${id.value} TDWALT true"), source.actions)
        assertEquals(listOf("Stop counting", "Stop counting"), vm.state.value.senders!!.rows.map { it.action })
    }

    @Test fun aTypedCreditLimitStandsBesideWhatTheBankSays() {
        assertEquals("₹2,00,000", any.unlisted.creditLimit)
        assertEquals("Credit limit ₹2,00,000, set by you", Format.creditLimitSetByYou(Paise(20_000_000)))
        assertNull(CardDetailSamples.credit.creditLimit)
        assertNull(any.otherBank.creditLimit)
        // Nothing is worked out from it: the balances are the bank's own, as for any card.
        assertTrue(any.unlisted.balances.none { it.amount == "₹2,00,000" })
    }

    @Test fun anExpectedBillHasAPayByDateOnlyWhenOneIsKnown() {
        // Bill on the 12th, paid by the 2nd: the bill of 12 Jan is expected to be paid by 2 Feb.
        val withDay = any.unlisted.cycle!!
        assertEquals(PaymentStanding.PREDICTED, withDay.standing)
        assertEquals("12 Jan", withDay.predictedStatementShort.replace('\u00A0', ' '))
        assertEquals("2", withDay.dueDay)
        assertEquals("Feb", withDay.dueMonth)
        // A bank the list does not have and no pay-by day: no date, and none assumed.
        val without = any.unlistedNoPayBy.cycle!!
        assertNull(without.dueDate)
        assertNull(without.dueDay)
        assertEquals("12 Jan", without.predictedStatementShort.replace('\u00A0', ' '))
        // The bill date sheet asks "Pay by" for that card, and for one that has a day set.
        assertTrue(any.unlistedNoPayBy.billDate!!.asksPayBy)
        assertNull(any.unlistedNoPayBy.billDate!!.payByDay)
        assertTrue(any.unlisted.billDate!!.asksPayBy)
        assertEquals(2, any.unlisted.billDate!!.payByDay)
        assertFalse("a listed bank's usual days are known", CardDetailSamples.credit.billDate!!.asksPayBy)
    }

    @Test fun nothingSpentIsNoExpectedBill() {
        val c = any.unlistedNothingSpent.cycle!!
        assertNull(c.predictedStatement)
        assertNull(c.dueDate)
        assertNull(c.dueWhen)
        assertNull(c.caveat)
        assertEquals("the days to the next bill are still said", "20 days to next bill", c.daysLeft)
    }

    @Test fun choosingACardFollowsTheCardThatWasKept() = runTest(dispatcher) {
        // The same card twice: once found under its sender, once under its bank. Saying which card it is makes them one.
        val twin = FakeData.instruments.first { it.id == FakeData.NEW_CARD }.copy(id = InstrumentId("card-twin"), last4 = "4321")
        val source = FakeUiSource(instruments = FakeData.instruments + twin + FakeUiSource.cardFromMessages)
        val vm = vm(source, FakeUiSource.FROM_MESSAGES)
        backgroundScope.launch(dispatcher) { vm.state.collect {} }
        assertTrue(vm.state.value.needsMapping)
        vm.answer(CardAnswer("nwb", InstrumentKind.CREDIT_CARD, "nwb-aurora-credit", mergeWith = twin.id))
        assertEquals("map ${FakeUiSource.FROM_MESSAGES.value} nwb-aurora-credit", source.actions.last())
        assertEquals("the older card was kept", twin.id, vm.current)
        val s = vm.state.value
        assertFalse("never 'This card is no longer here' after the user's own answer", s.notFound)
        assertEquals(twin.id, s.id)
        assertEquals("Northwind Aurora Credit", s.title)
        assertFalse(s.needsMapping)
        // What follows is written to the card that is on screen.
        vm.setBillDay(9)
        assertEquals("override card-twin 9", source.actions.last())
        vm.setPayBy(27)
        assertEquals("dueday card-twin 27", source.actions.last())
    }

    @Test fun anotherCardOfThatBankEndsThePromptAndFollowsAMerge() = runTest(dispatcher) {
        val twin = FakeData.instruments.first { it.id == FakeData.NEW_CARD }.copy(id = InstrumentId("card-twin"), last4 = "4321")
        val source = FakeUiSource(instruments = FakeData.instruments + twin + FakeUiSource.cardFromMessages)
        val vm = vm(source, FakeUiSource.FROM_MESSAGES)
        backgroundScope.launch(dispatcher) { vm.state.collect {} }
        vm.answer(CardAnswer("nwb", InstrumentKind.CREDIT_CARD, null, mergeWith = twin.id))
        assertEquals("other ${FakeUiSource.FROM_MESSAGES.value} nwb", source.actions.last())
        assertEquals(twin.id, vm.current)
        val s = vm.state.value
        assertFalse(s.notFound)
        assertFalse(s.needsMapping)
        assertTrue(s.unlisted)
        assertEquals("Northwind credit card", s.title)
    }

    @Test fun aBankAloneAnswersWithAnEmptyList() = runTest(dispatcher) {
        val source = FakeUiSource.withEmptyCatalog()
        val vm = vm(source, FakeUiSource.FROM_MESSAGES)
        backgroundScope.launch(dispatcher) { vm.state.collect {} }
        assertTrue(vm.state.value.needsMapping)
        vm.answer(CardAnswer("tidewater-bank", InstrumentKind.CREDIT_CARD, null))
        assertEquals(FakeUiSource.FROM_MESSAGES, vm.current)
        assertFalse(vm.state.value.needsMapping)
        assertTrue(vm.state.value.unlisted)
    }

    @Test fun cardDetailsAreSavedToTheCardOnScreen() = runTest(dispatcher) {
        val source = FakeUiSource.withUnlistedCard()
        val vm = vm(source, FakeUiSource.UNLISTED)
        backgroundScope.launch(dispatcher) { vm.state.collect {} }
        vm.saveDetails(CardDetails(cardName = "Summit Gold", network = Network.VISA, creditLimit = Paise(30_000_000)))
        assertEquals("details ${FakeUiSource.UNLISTED.value}", source.actions.last())
        assertEquals("Northwind Summit Gold", vm.state.value.title)
        assertEquals("₹3,00,000", vm.state.value.creditLimit)
        assertEquals(Network.VISA, vm.state.value.details!!.network)
        vm.setPayBy(null)
        assertEquals("dueday ${FakeUiSource.UNLISTED.value} null", source.actions.last())
        assertNull(vm.state.value.billDate!!.payByDay)
    }

    @Test fun aFailedAnswerSaysSoAndKeepsTheCard() = runTest(dispatcher) {
        val source = FakeUiSource.withUnknownBanks().apply { writeError = IllegalStateException("disk full") }
        val vm = vm(source, FakeUiSource.FROM_MESSAGES)
        backgroundScope.launch(dispatcher) { vm.state.collect {} }
        vm.answer(CardAnswer("lsb", InstrumentKind.CREDIT_CARD, null))
        assertEquals("Couldn't save that. Please try again.", vm.state.value.message)
        assertTrue(vm.state.value.messageFailed)
        assertEquals(FakeUiSource.FROM_MESSAGES, vm.current)
        assertTrue(vm.state.value.needsMapping)
    }

    @Test fun aPaymentNotInRupeesYetIsInNoFigureOfTheBill() {
        val usd = dev.thecodepapaya.cardmaxxing.ui.preview.SpendFakeData.abroad.first()
        val before = CardDetailSamples.estimated
        val s = CardDetailSamples.build(FakeData.HARBOR, events = FakeData.events + usd)
        assertEquals(before.cycle!!.spendThisCycle, s.cycle!!.spendThisCycle)
        assertEquals(before.cycle!!.predictedStatement, s.cycle!!.predictedStatement)
        assertEquals("+ USD 25.00 not in rupees yet", s.cycle!!.foreignNote!!.replace('\u00A0', ' '))
        assertEquals("Your actual bill may be higher.", s.cycle!!.caveat)
        assertNull(before.cycle!!.foreignNote)
        val row = s.recent.first { "USD" in it.amount }
        assertTrue(row.subtitle, row.subtitle.replace('\u00A0', ' ').endsWith("Not in rupees yet"))
    }

    @Test fun anEstimatedPaymentIsInTheBillAndMarked() {
        val before = CardDetailSamples.build(FakeData.HARBOR, events = FakeData.events).cycle!!
        val s = CardDetailSamples.build(FakeData.HARBOR, events = FakeData.events + dev.thecodepapaya.cardmaxxing.ui.preview.SpendFakeData.estimated.first())
        fun paise(t: String?) = t!!.filter { it.isDigit() || it == '.' }.toBigDecimal().movePointRight(2).longValueExact()
        assertEquals(241_827L, paise(s.cycle!!.spendThisCycle) - paise(before.spendThisCycle))
        assertEquals(241_827L, paise(s.cycle!!.predictedStatement) - paise(before.predictedStatement))
        assertEquals("Includes about ₹2,418 we estimated", s.cycle!!.foreignNote!!.replace('\u00A0', ' '))
        assertEquals("Your actual bill may be higher.", s.cycle!!.caveat)
        val row = s.recent.first { it.amount == "≈ ₹2,418" }
        assertTrue(row.subtitle, row.subtitle.replace('\u00A0', ' ').endsWith("USD 25.00"))
    }

    @Test fun aPremiumCardListsLoungesFirstAndWhatIsOnlyDescribedLast() {
        val s = PremiumSamples.detail()
        assertEquals(listOf("Domestic airport lounge visits", "International lounge visits"), s.benefits.take(2).map { it.title })
        assertEquals(listOf(BenefitStage.ALSO), s.benefits.takeLast(5).map { it.stage }.distinct())
        assertEquals("Paying in another currency: 2% extra, plus tax", s.forexLine)
        assertEquals("6 in 4 cities", s.loungeAccess!!.summary)
        assertTrue(s.loungeAccess!!.notes.isEmpty())
        assertTrue("the finder can show the other cards' too", s.lounges.size > 6)
    }

    @Test fun aMissingLoungeListIsSaidAndNeverHidesTheVisits() {
        val none = PremiumSamples.detailWithoutLists()
        assertNull(none.loungeAccess!!.summary)
        assertEquals(
            listOf("We don't have this card's domestic airport lounge list yet. Check with your bank.", "Use your international lounge visits at Globe Pass lounges outside India."),
            none.loungeAccess!!.notes.map { it.text.replace('\u00A0', ' ') },
        )
        assertEquals(listOf(null, "https://globepass.example/lounges"), none.loungeAccess!!.notes.map { it.findUrl })
        assertTrue(none.benefits.first().isLounge)
        // One kind has a list and the other does not: the line names the missing one.
        val partly = PremiumSamples.detail(PremiumSamples.catalog.copy(cardProgrammes = PremiumSamples.catalog.cardProgrammes.filter { it.programmeId != "globe-pass" }))
        assertEquals("We don't have this card's international lounge list yet. Check with your bank.", partly.loungeAccess!!.notes.single().text.replace('\u00A0', ' '))
        // A card with no lounge visits says nothing about lounges.
        val noVisits = PremiumSamples.catalog.copy(benefitRules = PremiumSamples.catalog.benefitRules.filterNot { it.benefitType == BenefitType.DOMESTIC_AIRPORT_LOUNGE || it.benefitType == BenefitType.INTERNATIONAL_AIRPORT_LOUNGE })
        assertNull(PremiumSamples.detail(noVisits).loungeAccess)
    }

    @Test fun noChargeAbroadIsSaidAndAnUnknownOneIsNot() {
        fun line(bp: Int?) = PremiumSamples.detail(PremiumSamples.catalog.let { c -> c.copy(products = c.products.map { it.copy(forexMarkupBp = bp) }) }).forexLine
        assertEquals("No extra charge for paying in another currency", line(0))
        assertEquals("Paying in another currency: 3.5% extra, plus tax", line(350))
        assertNull(line(null))
    }

    @Test fun marksAreThisPeriodsAndFallBackToTheKind() {
        val e = PremiumSamples.detail().benefits.first { it.type == BenefitType.INTERNATIONAL_AIRPORT_LOUNGE }
        assertEquals(3, e.marks.size)
        assertEquals("manual:3", e.marks.first().id)
        assertTrue(PremiumSamples.detail().benefits.first { it.type == BenefitType.LOUNGE_GUEST_VISIT }.marks.isEmpty())
    }

    @Test fun aTransferCanBeSaidToBeASpendAndTakenBack() = runTest(dispatcher) {
        val source = FakeUiSource(events = FakeData.events + CardDetailSamples.billPaid)
        val vm = CardDetailViewModel(UiEnv(source, Clock.fixed(FakeData.NOW, ZoneOffset.UTC), appScope = backgroundScope, work = dispatcher), FakeData.SAVINGS)
        backgroundScope.launch(dispatcher) { vm.state.collect {} }
        fun row() = vm.state.value.recent.single { it.key == CardDetailSamples.billPaid.id.value }

        val transfer = row()
        assertEquals("To your Northwind card", transfer.title)
        assertEquals("This was a spend", transfer.move!!.action)
        assertEquals("Sample Painters", transfer.move!!.payee)
        assertEquals("₹250", vm.state.value.monthSpend)

        vm.sayMove(transfer.move!!)
        assertEquals("Bank transfers are spends like any other", "₹10,250", vm.state.value.monthSpend)
        assertFalse("initials, like any payment", row().payment)
        assertEquals("This went to my Northwind card", row().move!!.action)
        assertNull("the title says it", row().move!!.payee)
        assertEquals("Now counted in your spending", vm.state.value.message)

        // "Undo" on the message, then the same by the row's own way back.
        vm.undoMove(vm.state.value.undoMove!!)
        assertEquals(transfer, row())
        vm.sayMove(row().move!!)
        vm.sayMove(row().move!!)
        assertEquals(transfer, row())
        assertEquals("No longer in your total spending", vm.state.value.message)
        assertEquals("₹250", vm.state.value.monthSpend)

        source.writeError = IllegalStateException("disk full")
        vm.sayMove(row().move!!)
        assertTrue(vm.state.value.messageFailed)
        assertNull("nothing to undo", vm.state.value.undoMove)
        assertEquals(transfer, row())
    }

    @Test fun onlyPaymentsThatReachedTheUsersOwnOpenAnything() {
        assertEquals(listOf("sms:u2:0"), CardDetailSamples.account.recent.filter { it.move != null }.map { it.key })
        assertTrue(CardDetailSamples.credit.recent.none { it.move != null })
        val load = WalletSamples.detail(FakeData.AURORA).recent.single { it.move != null }
        assertEquals("To your Harbour Pay wallet", load.title)
        assertEquals("Harbour Pay", load.move!!.payee)
        assertNull("a message that names nobody", OwnMove.of(CardDetailSamples.billPaid.copy(paidTo = null), Names(FakeData.catalog, FakeData.instruments) { null })!!.payee)
        assertTrue(load.move!!.why.startsWith("Counted for this card, but not in your total spending"))
    }
}
