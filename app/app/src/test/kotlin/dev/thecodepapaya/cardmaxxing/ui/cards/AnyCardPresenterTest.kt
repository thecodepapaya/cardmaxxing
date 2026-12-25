package dev.thecodepapaya.cardmaxxing.ui.cards

import dev.thecodepapaya.cardmaxxing.ui.format.Format
import dev.thecodepapaya.cardmaxxing.core.model.Instrument
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentId
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentKind
import dev.thecodepapaya.cardmaxxing.core.model.IssuerKeys
import dev.thecodepapaya.cardmaxxing.core.model.catalog.CatalogSnapshot
import dev.thecodepapaya.cardmaxxing.core.parsing.detect.BankSenderList
import dev.thecodepapaya.cardmaxxing.ui.preview.FakeData
import dev.thecodepapaya.cardmaxxing.ui.preview.FakeUiSource
import dev.thecodepapaya.cardmaxxing.ui.source.AddCardSpec
import dev.thecodepapaya.cardmaxxing.ui.source.UiEnv
import java.time.Instant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Any bank, any card (P36): what Cards shows for generated lists of cards, for none, and for cards no list has. */
class AnyCardPresenterTest {
    private val f = FakeData

    private fun build(catalog: CatalogSnapshot, instruments: List<Instrument>): CardsUiState =
        CardsPresenter.build(catalog, instruments, emptyList(), f.NOW, f.TODAY, events = f.events, cycles = f.cycles, entitlements = f.entitlements, bankSenders = { FakeUiSource.BANK_SENDERS })

    private fun card(n: Int, kind: InstrumentKind, issuer: String?, edit: (Instrument) -> Instrument = { it }): Instrument = edit(
        f.instruments.first().copy(
            id = InstrumentId("gen-$n"), kind = kind, issuerId = issuer, last4 = (1000 + n).toString(), productId = null,
            discoveredAt = Instant.parse("2026-12-01T00:00:00Z").plusSeconds(n * 3600L),
        ),
    )

    @Test fun everyBankOfTheListIsOfferedWhateverItsSize() {
        for (n in listOf(0, 1, 60)) {
            val catalog = CardsPreviewStates.generatedCatalog(n, cardsEach = 9)
            val banks = CardsPresenter.banks(catalog, BankSenderList.EMPTY)
            assertEquals("$n banks", n, banks.size)
            assertEquals(catalog.issuers.map { it.id }.toSet(), banks.map { it.issuerId }.toSet())
            assertEquals("A to Z", banks.map { it.name.lowercase() }.sorted(), banks.map { it.name.lowercase() })
            // The first generated bank is on the list with no cards: it is offered all the same.
            if (n > 0) assertTrue(banks.single { it.issuerId == "gen000" }.cards.isEmpty())
            banks.filter { it.cards.isNotEmpty() }.forEach { bank ->
                assertEquals(9, bank.cards.size)
                val kinds = bank.cards.map { it.kind }
                assertEquals("credit first", kinds.sortedBy { it != InstrumentKind.CREDIT_CARD }, kinds)
                assertTrue(bank.cards.all { it.kindAndFacts.startsWith("Credit card") || it.kindAndFacts.startsWith("Debit card") })
            }
        }
    }

    @Test fun aBankTheListLacksIsOfferedByNameWithNoCards() {
        val banks = CardsPreviewStates.populated.banks
        assertEquals(listOf("Lakeshore", "Meridian", "Northwind", "Tidewater"), banks.map { it.name })
        assertEquals(AddCardBank("tidewater-bank", "Tidewater", emptyList()), banks.last())
    }

    @Test fun searchFindsBanksAndCardsByAnyPartOfTheName() {
        val banks = CardsPreviewStates.generatedBanks(60)
        val one = banks[17]
        assertEquals(listOf(one), searchBanks(banks, "  ${one.name.uppercase()} "))
        assertEquals(banks, searchBanks(banks, " "))
        assertTrue(searchBanks(banks, "no such bank").isEmpty())
        assertEquals(banks.size, searchBanks(banks, "bank ltd").size)
        val cards = one.cards
        assertEquals(cards.filter { it.kind == InstrumentKind.DEBIT_CARD }, searchCards(cards, "debit"))
        assertTrue(searchCards(cards, "zzz").isEmpty())
    }

    @Test fun aCardThatIsNotListedLeavesNewCardFoundAndGetsItsLines() {
        val s = CardsPreviewStates.unlisted
        assertEquals(listOf(f.NEW_CARD), s.newlyDetected.map { it.id })
        val row = s.creditCards.single { it.id == FakeUiSource.UNLISTED }
        assertFalse(row.needsMapping)
        assertTrue(row.unlisted)
        assertEquals("Northwind · Mastercard", row.detail)
        val glance = row.glance!!
        assertNotNull("what was spent is still said", glance.spend)
        assertNull("a card the list does not have gives nothing we know of", glance.benefit)
        assertNull("the user has said no to every card on offer", s.nowListed)
    }

    @Test fun aCardFromABankNobodyListedSaysWhereItCameFrom() {
        val s = CardsPreviewStates.unknownBanks
        val found = s.newlyDetected.single { it.id == FakeUiSource.FROM_MESSAGES }
        assertEquals("Found in your messages", found.senderCaption)
        assertNull(found.issuer)
        assertNull("the bank is asked first", found.bankId)
        assertEquals(s.banks, found.banks)
        val typed = s.debitCards.single { it.id == FakeUiSource.OTHER_BANK }
        assertEquals("Tidewater", typed.issuer)
        assertNull(typed.senderCaption)
        assertNotNull(typed.glance)
        s.allRows().forEach { assertFalse(it.name, it.name.contains("Unknown") || it.title.contains("Unknown") || it.detail.contains("Unknown")) }
    }

    @Test fun onlyACardThatNeedsAnAnswerIsNew() {
        val catalog = CardsPreviewStates.generatedCatalog(8)
        val cards = listOf(
            card(1, InstrumentKind.CREDIT_CARD, "gen001"),
            card(2, InstrumentKind.CREDIT_CARD, "gen001") { it.copy(unlisted = true) },
            card(3, InstrumentKind.DEBIT_CARD, IssuerKeys.forSender("ZZTEST")),
            card(4, InstrumentKind.DEBIT_CARD, "tidewater-bank") { it.copy(unlisted = true) },
            card(5, InstrumentKind.CREDIT_CARD, "gen002") { it.copy(productId = "gen002-0") },
            // A product the installed list no longer holds counts as none.
            card(6, InstrumentKind.CREDIT_CARD, "gen002") { it.copy(productId = "gone") },
            card(7, InstrumentKind.CREDIT_CARD, null),
            card(8, InstrumentKind.CREDIT_CARD, "gen003") { it.copy(archived = true) },
            card(9, InstrumentKind.CREDIT_CARD, "not-on-the-list") { it.copy(unlisted = true) },
        )
        for (list in listOf(catalog, CardsPreviewStates.generatedCatalog(0))) {
            val s = build(list, cards)
            val expectNew = if (list === catalog) setOf("gen-1", "gen-3", "gen-6", "gen-7") else setOf("gen-1", "gen-3", "gen-5", "gen-6", "gen-7")
            assertEquals(expectNew, s.newlyDetected.map { it.id.value }.toSet())
            assertEquals(setOf("gen-8"), s.archived.map { it.id.value }.toSet())
            val held = (s.creditCards + s.debitCards)
            assertEquals(cards.size - 1 - expectNew.size, held.size)
            held.forEach { assertNotNull("${it.id} has its lines", it.glance) }
            // Every card that asks can be answered: the sheet opens for it, list or no list.
            s.newlyDetected.forEach { assertNotNull(s.asking(it.id.value)) }
            s.allRows().forEach { row ->
                assertFalse(row.title, listOf(row.name, row.title, row.detail, row.subtitle).any { "Unknown" in it || "null" in it })
            }
        }
    }

    @Test fun thereIsNeverMoreThanOneNowListedRowAndItIsTheNewestCard() {
        val catalog = CardsPreviewStates.generatedCatalog(8)
        val cards = (1..5).map { n -> card(n, InstrumentKind.CREDIT_CARD, "gen00$n") { it.copy(unlisted = true) } }
        val s = build(catalog, cards)
        val row = s.nowListed!!
        assertEquals(InstrumentId("gen-5"), row.id)
        assertTrue(row.question, Regex("We now list \\w+ cards\\. Is yours one of them\\?").matches(row.question))
        assertTrue(s.creditCards.any { it.id == row.id })
        // The sheet opens for it with the cards on offer first.
        val picker = s.asking("gen-5")!!
        assertEquals(row.picker, picker)
        assertEquals(listOf("gen005-0"), picker.likely)
        assertEquals("gen005", picker.bankId)
        assertEquals("gen005-0", picker.cardsOf(picker.banks.single { it.issuerId == "gen005" }).first().productId)
        // Said no to those: the row moves on to the next card, and is gone when every card has been answered for.
        val after = build(catalog, cards.map { if (it.id.value == "gen-5") it.copy(declinedProductIds = listOf("gen005-0")) else it })
        assertEquals(InstrumentId("gen-4"), after.nowListed?.id)
        assertNull(build(catalog, cards.map { it.copy(declinedProductIds = catalog.products.map { p -> p.id }) }).nowListed)
    }

    @Test fun onlyAnAnswerThatGivesTwoCardsOneIdentityMakesThemOne() {
        val harbor = f.instruments.first { it.id == f.HARBOR }
        val found = card(1, InstrumentKind.CREDIT_CARD, "nwb") { it.copy(last4 = harbor.last4) }
        val hidden = card(2, InstrumentKind.DEBIT_CARD, "mrb") { it.copy(last4 = harbor.last4, archived = true) }
        val row = build(f.catalog, f.instruments + found + hidden).newlyDetected.single { it.id == found.id }
        fun with(issuer: String, kind: InstrumentKind, product: String? = null) = row.becomesOneWith(CardAnswer(issuer, kind, product))
        val same = with("lsb", InstrumentKind.CREDIT_CARD, "lsb-harbor-credit")!!
        assertEquals(f.HARBOR, same.card.id)
        assertEquals("Lakeshore Harbor Credit ending 7720", same.name)
        assertEquals("whichever card of that bank it is", same, with("lsb", InstrumentKind.CREDIT_CARD))
        assertEquals("a hidden card counts", hidden.id, with("mrb", InstrumentKind.DEBIT_CARD)?.card?.id)
        assertNull("another kind", with("lsb", InstrumentKind.DEBIT_CARD))
        assertNull("its own bank", with("nwb", InstrumentKind.CREDIT_CARD, "nwb-aurora-credit"))
    }

    @Test fun aCardThatIsNotListedGoesByWhatWasTyped() {
        assertEquals("Tidewater Summit", Format.describedCardName("Tidewater", "Summit", InstrumentKind.CREDIT_CARD))
        assertEquals("Tidewater Summit", Format.describedCardName("Tidewater", " Tidewater Summit ", InstrumentKind.CREDIT_CARD))
        assertEquals("Tidewater debit card", Format.describedCardName("Tidewater", " ", InstrumentKind.DEBIT_CARD))
        assertEquals("Summit", Format.describedCardName(null, "Summit", InstrumentKind.DEBIT_CARD))
        assertEquals("Credit card", Format.describedCardName("", null, InstrumentKind.CREDIT_CARD))
        assertEquals(60, typedNameInput("x".repeat(80)).length)
        assertEquals("😀".repeat(60), typedNameInput("😀".repeat(61)))
    }

    private fun CardsUiState.allRows() = newlyDetected + creditCards + debitCards + bankAccounts + archived
}

@OptIn(ExperimentalCoroutinesApi::class)
class AnyCardViewModelTest {
    private val dispatcher = UnconfinedTestDispatcher()
    private val clock = java.time.Clock.fixed(FakeData.NOW, java.time.ZoneOffset.UTC)

    @Before fun setUp() = Dispatchers.setMain(dispatcher)
    @After fun tearDown() = Dispatchers.resetMain()

    @Test fun aCardIsAddedWithAnEmptyListOfCards() = runTest(dispatcher) {
        val source = FakeUiSource.withEmptyCatalog()
        val vm = CardsViewModel(UiEnv(source, clock))
        backgroundScope.launch(dispatcher) { vm.state.collect {} }
        vm.addCard(AddCardSpec.Unlisted("tidewater-bank", InstrumentKind.CREDIT_CARD, "9090", cardName = "Lantern"))
        assertEquals("add unlisted tidewater-bank 9090", source.actions.last())
        val added = vm.state.value.added as AddOutcome.Added
        val row = vm.state.value.creditCards.single { it.id == added.id }
        assertFalse("it was described, so nothing is asked about it", row.needsMapping)
        assertNotNull(row.glance)
    }

    @Test fun aCardFoundInMessagesIsNotAddedTwice() = runTest(dispatcher) {
        val source = FakeUiSource.withUnknownBanks()
        val vm = CardsViewModel(UiEnv(source, clock))
        backgroundScope.launch(dispatcher) { vm.state.collect {} }
        val before = source.instruments.value.size
        vm.addCard(AddCardSpec.Unlisted("tidewater-bank", InstrumentKind.CREDIT_CARD, "4321"))
        val outcome = vm.state.value.added as AddOutcome.Already
        assertEquals(FakeUiSource.FROM_MESSAGES, outcome.id)
        assertEquals("4321", outcome.last4)
        assertTrue(outcome.name, outcome.name.endsWith("ending\u00A04321"))
        assertEquals(before, source.instruments.value.size)
    }

    @Test fun sayingItIsAnotherCardOfABankEndsTheQuestion() = runTest(dispatcher) {
        val source = FakeUiSource.withUnknownBanks()
        val vm = CardsViewModel(UiEnv(source, clock))
        backgroundScope.launch(dispatcher) { vm.state.collect {} }
        assertTrue(vm.state.value.newlyDetected.any { it.id == FakeUiSource.FROM_MESSAGES })
        vm.answer(FakeUiSource.FROM_MESSAGES, CardAnswer("lsb", InstrumentKind.CREDIT_CARD, null))
        assertEquals("other ${FakeUiSource.FROM_MESSAGES.value} lsb", source.actions.last())
        val s = vm.state.value
        assertTrue(s.newlyDetected.none { it.id == FakeUiSource.FROM_MESSAGES })
        val row = s.creditCards.single { it.id == FakeUiSource.FROM_MESSAGES }
        assertEquals("Lakeshore", row.issuer)
        assertNull(row.senderCaption)
        assertNotNull(row.glance)
    }

    @Test fun anAnswerThatMakesTwoCardsOneSaysWhichWasKept() = runTest(dispatcher) {
        val twin = FakeData.instruments.first { it.id == FakeData.NEW_CARD }.copy(id = InstrumentId("card-twin"), last4 = "4321")
        for (product in listOf("nwb-aurora-credit", null)) {
            val vm = CardsViewModel(UiEnv(FakeUiSource(instruments = FakeData.instruments + twin + FakeUiSource.cardFromMessages), clock))
            vm.answer(FakeUiSource.FROM_MESSAGES, CardAnswer("nwb", InstrumentKind.CREDIT_CARD, product, mergeWith = twin.id))
            assertEquals(mapOf(FakeUiSource.FROM_MESSAGES to twin.id), vm.moves.value)
            vm.movesTold(vm.moves.value)
            assertTrue(vm.moves.value.isEmpty())
        }
        // An answer that leaves the card itself is no move.
        val vm = CardsViewModel(UiEnv(FakeUiSource.withUnknownBanks(), clock))
        vm.answer(FakeUiSource.FROM_MESSAGES, CardAnswer("tidewater-bank", InstrumentKind.CREDIT_CARD, null))
        assertTrue(vm.moves.value.isEmpty())
    }

    @Test fun stillAnotherCardIsRememberedAndTheRowGoes() = runTest(dispatcher) {
        val source = FakeUiSource.withUnlistedCard()
        val vm = CardsViewModel(UiEnv(source, clock))
        backgroundScope.launch(dispatcher) { vm.state.collect {} }
        val row = vm.state.value.nowListed!!
        assertEquals(FakeUiSource.UNLISTED, row.id)
        assertEquals("We now list Northwind cards. Is yours one of them?", row.question)
        vm.answer(row.id, CardAnswer("nwb", InstrumentKind.CREDIT_CARD, null))
        assertEquals("other card-unlisted nwb", source.actions.last())
        assertNull(vm.state.value.nowListed)
        assertTrue(vm.state.value.creditCards.any { it.id == FakeUiSource.UNLISTED })
    }

    @Test fun pickingANowListedCardKeepsTheCard() = runTest(dispatcher) {
        val source = FakeUiSource.withUnlistedCard()
        val vm = CardsViewModel(UiEnv(source, clock))
        backgroundScope.launch(dispatcher) { vm.state.collect {} }
        vm.answer(FakeUiSource.UNLISTED, CardAnswer("nwb", InstrumentKind.CREDIT_CARD, "nwb-aurora-credit"))
        assertNull(vm.state.value.nowListed)
        val row = vm.state.value.creditCards.single { it.id == FakeUiSource.UNLISTED }
        assertFalse(row.unlisted)
        assertEquals("7001", row.last4)
    }
}
