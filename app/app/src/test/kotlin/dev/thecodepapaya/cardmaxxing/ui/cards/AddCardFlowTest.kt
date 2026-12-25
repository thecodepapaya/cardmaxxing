package dev.thecodepapaya.cardmaxxing.ui.cards

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.SemanticsMatcher
import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onChildren
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentId
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentKind
import dev.thecodepapaya.cardmaxxing.core.model.Paise
import dev.thecodepapaya.cardmaxxing.core.model.catalog.Network
import dev.thecodepapaya.cardmaxxing.theme.CardMaxxingTheme
import dev.thecodepapaya.cardmaxxing.ui.preview.FakeUiSource
import dev.thecodepapaya.cardmaxxing.ui.source.AddCardSpec
import dev.thecodepapaya.cardmaxxing.ui.source.BankRef
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowSystemClock
import java.time.Duration

/**
 * "Add a card" and "Which card is this?" for any bank and any card: with lists of 0, 1 and 60 banks and with none, the
 * "isn't here" rows are always in view, and every path ends in a card.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, qualifiers = "w360dp-h800dp-xhdpi")
class AddCardFlowTest {
    @get:Rule val compose = createComposeRule()

    private val added = mutableListOf<AddCardSpec>()

    private fun add(
        banks: List<AddCardBank>,
        outcome: AddOutcome? = null,
        onOpen: (InstrumentId) -> Unit = {},
        initialBank: String? = null,
    ) = compose.setContent {
        CardMaxxingTheme(reduceMotion = true) { AddCardSheetContent(banks, onAdd = { added += it }, outcome = outcome, onOpen = onOpen, initialBank = initialBank) }
    }

    /** [text] is in view with nothing scrolled, on a row of its own under the list. */
    private fun pinnedIs(text: String) {
        compose.onNodeWithText(text).assertIsDisplayed()
        val list = compose.onNode(hasScrollToNodeAction()).fetchSemanticsNode()
        assertTrue("under the list", compose.onNodeWithText(text).fetchSemanticsNode().boundsInRoot.top >= list.boundsInRoot.bottom)
    }

    /** A tap, past the buttons' double-tap guard. */
    private fun tap(text: String) {
        ShadowSystemClock.advanceBy(Duration.ofSeconds(1))
        compose.onNodeWithText(text).performClick()
        compose.waitForIdle()
    }

    /** The picker has a search field. */
    private fun searchFields(count: Int) = compose.onAllNodes(hasSetTextAction()).assertCountEquals(count)

    private fun type(label: String, text: String) = compose.onNode(hasSetTextAction() and hasText(label)).performTextInput(text)

    @Test fun myBankIsntHereIsInViewForAnyNumberOfBanks() {
        for (n in listOf(1, 6, 7, 60)) {
            val banks = CardsPreviewStates.generatedBanks(n)
            compose.setContentOnce { AddCardSheetContent(banks, onAdd = {}) }
            pinnedIs(NOT_MY_BANK)
            // A search only once the list is long enough to need one.
            searchFields(if (n > 6) 1 else 0)
            compose.onNodeWithText("Bank accounts show up on their own from your bank's messages.").assertIsDisplayed()
        }
    }

    @Test fun withNoListTheBankNameIsTheWholeStep() {
        for (banks in listOf(emptyList(), CardsPreviewStates.generatedBanks(0))) {
            added.clear()
            compose.setContentOnce { AddCardSheetContent(banks, onAdd = { added += it }) }
            compose.onNodeWithText("Add a card").assertIsDisplayed()
            compose.onAllNodesWithText("Back").assertCountEquals(0)
            // The name is required.
            tap("Next")
            compose.onNodeWithText("Enter your bank's name").assertIsDisplayed()
            type("Bank name", "  Tidewater ")
            tap("Next")
            // Credit or debit is required too, and nothing is chosen to start with.
            type("Name on the card", "Harbour")
            tap("Next")
            compose.onNodeWithText("Choose credit card or debit card").assertIsDisplayed()
            tap("Debit card")
            tap("RuPay")
            tap("Next")
            compose.onNodeWithText("Tidewater Harbour").assertIsDisplayed()
            tap("Add card")
            compose.onNodeWithText("Enter all 4 digits").assertIsDisplayed()
            compose.onNode(hasSetTextAction()).performTextInput("5566")
            tap("Add card")
            // A debit card is not asked for a bill date or a limit.
            assertEquals(
                listOf<AddCardSpec>(AddCardSpec.Unlisted(BankRef.Typed("Tidewater"), InstrumentKind.DEBIT_CARD, "5566", cardName = "Harbour", network = Network.RUPAY)),
                added,
            )
        }
    }

    @Test fun aBankWithNoCardsStillTakesACard() {
        val banks = CardsPreviewStates.generatedBanks(3)
        val bare = banks.single { it.cards.isEmpty() }
        add(banks)
        tap(bare.name)
        compose.onNodeWithText("Not here? Add it anyway. We'll track its spending and bills.").assertIsDisplayed()
        compose.onNode(hasScrollToNodeAction()).onChildren().assertCountEquals(0)
        pinnedIs(NOT_MY_CARD)
        tap(NOT_MY_CARD)
        tap("Credit card")
        tap("Next")
        compose.onNode(hasSetTextAction()).performTextInput("7001")
        tap("Add card")
        // A credit card the list does not have: a couple of details, both optional.
        compose.onNodeWithText("A couple of details, if you know them").assertIsDisplayed()
        assertTrue(added.isEmpty())
        tap("Bill date")
        compose.onNode(hasSetTextAction()).performTextInput("45")
        compose.onNodeWithText("Enter a date from 1 to 31").assertIsDisplayed()
        compose.onNode(hasSetTextAction()).performTextReplacement("12")
        tap("Save")
        compose.onNodeWithText("12th of each month").assertIsDisplayed()
        type("Credit limit", "200000")
        compose.onNodeWithText("₹2,00,000").assertIsDisplayed()
        tap("Done")
        assertEquals(
            listOf<AddCardSpec>(AddCardSpec.Unlisted(BankRef.Listed(bare.issuerId), InstrumentKind.CREDIT_CARD, "7001", statementDay = 12, creditLimit = Paise(20_000_000))),
            added,
        )
    }

    @Test fun skipAddsTheCardWithoutTheDetails() {
        val banks = CardsPreviewStates.generatedBanks(3)
        add(banks, initialBank = banks.first { it.cards.isNotEmpty() }.issuerId)
        pinnedIs(NOT_MY_CARD)
        tap(NOT_MY_CARD)
        tap("Credit card")
        tap("Next")
        compose.onNode(hasSetTextAction()).performTextInput("7002")
        tap("Add card")
        type("Credit limit", "90000")
        tap("Skip")
        val spec = added.single() as AddCardSpec.Unlisted
        assertNull(spec.creditLimit)
        assertNull(spec.statementDay)
        assertEquals("7002", spec.last4)
    }

    @Test fun aListedCardGoesStraightToItsDigits() {
        val banks = CardsPreviewStates.generatedBanks(3)
        val bank = banks.first { it.cards.isNotEmpty() }
        add(banks)
        tap(bank.name)
        tap(bank.cards.first().name)
        compose.onNode(hasSetTextAction()).performTextInput("123456")
        tap("Add card")
        assertEquals(listOf<AddCardSpec>(AddCardSpec.Listed(bank.cards.first().productId, "1234")), added)
    }

    @Test fun cardsAreSearchedPastSixAndMyCardIsntListedStaysInView() {
        val banks = CardsPreviewStates.generatedBanks(2, cardsEach = 30)
        val bank = banks.single { it.cards.isNotEmpty() }
        compose.setContentOnce { AddCardSheetContent(banks, onAdd = {}, initialBank = bank.issuerId) }
        searchFields(1)
        pinnedIs(NOT_MY_CARD)
        compose.onNode(hasSetTextAction()).performTextInput("no such card")
        compose.onNodeWithText("We couldn't find “no such card”. Try fewer letters, or add your card below.").assertIsDisplayed()
        pinnedIs(NOT_MY_CARD)
        // Six cards or fewer: no search.
        val few = CardsPreviewStates.generatedBanks(2, cardsEach = 6)
        compose.setContentOnce { AddCardSheetContent(few, onAdd = {}, initialBank = few.single { it.cards.isNotEmpty() }.issuerId) }
        searchFields(0)
        pinnedIs(NOT_MY_CARD)
    }

    @Test fun aBankSearchThatFindsNothingCarriesTheNameOn() {
        add(CardsPreviewStates.generatedBanks(60))
        compose.onNode(hasSetTextAction()).performTextInput("Tidewater")
        compose.onNodeWithText("We couldn't find “Tidewater”. Check the spelling, or add your bank below.").assertIsDisplayed()
        pinnedIs(NOT_MY_BANK)
        tap(NOT_MY_BANK)
        compose.onNode(hasSetTextAction() and hasText("Tidewater")).assertIsDisplayed()
        // Back returns to the banks.
        tap("Back")
        compose.onNodeWithText("Add a card").assertIsDisplayed()
    }

    @Test fun aCardThePhoneAlreadyHasIsOpenedNotAddedAgain() {
        var opened: InstrumentId? = null
        add(emptyList(), outcome = AddOutcome.Already(FakeUiSource.FROM_MESSAGES, "Credit card ending 4321", "4321"), onOpen = { opened = it })
        compose.onNodeWithText("You already have this card").assertIsDisplayed()
        compose.onNodeWithText("Credit card ending\u00A04321").assertIsDisplayed()
        tap("Open card")
        assertEquals(FakeUiSource.FROM_MESSAGES, opened)
    }

    // ----- "Which card is this?" ------------------------------------------------------------------------------------

    private class Answers {
        val unlisted = mutableListOf<UnlistedAnswer>()
        var none = 0
        var confirmed: String? = null
    }

    private fun ask(row: InstrumentRow, catalogReady: Boolean = true): Answers {
        val a = Answers()
        compose.setContent {
            CardMaxxingTheme(reduceMotion = true) {
                MappingSheetContent(row, catalogReady, onConfirm = { a.confirmed = it }, onHide = {}, onUnlisted = { a.unlisted += it }, onNoneOfThese = { a.none++ })
            }
        }
        return a
    }

    @Test fun aFoundCardCanBeAnsweredForWithNoListAtAll() {
        val a = ask(CardsPreviewStates.cardFromMessagesWithoutList, catalogReady = false)
        compose.onNodeWithText("First seen in an SMS on", substring = true).assertIsDisplayed()
        compose.onAllNodesWithText("TDWTRB", substring = true).assertCountEquals(0)
        compose.onAllNodesWithText("This is my card").assertCountEquals(0)
        compose.onNodeWithText("Not my card, hide it").assertIsDisplayed()
        // The bank is not known, so it is asked first; with no list that is one field.
        compose.onNodeWithText("Which bank is it from?").assertIsDisplayed()
        tap("Next")
        compose.onNodeWithText("Enter your bank's name").assertIsDisplayed()
        type("Bank name", "Tidewater")
        tap("Next")
        type("Name on the card", "Summit")
        tap("Save")
        assertEquals(listOf(UnlistedAnswer("Summit", BankRef.Typed("Tidewater"))), a.unlisted)
        compose.onNodeWithText("Tidewater Summit").assertIsDisplayed()
        compose.onNodeWithText("Its spending and bills are tracked.", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Done").assertIsDisplayed()
    }

    @Test fun aFoundCardOfAnUnknownBankIsAskedItsBankThenShownOnlyThatBanksCards() {
        val row = CardsPreviewStates.cardFromMessages
        val a = ask(row)
        compose.onNodeWithText("Which bank is it from?").assertIsDisplayed()
        compose.onNodeWithText("Not my card, hide it").assertIsDisplayed()
        row.mappingOptions.forEach { compose.onAllNodesWithText(it.name).assertCountEquals(0) }
        pinnedIs(NOT_MY_BANK)
        tap("Northwind")
        val own = row.banks.single { it.name == "Northwind" }.cards.map { it.productId }.toSet()
        val (theirs, others) = row.mappingOptions.partition { it.productId in own }
        assertTrue(theirs.isNotEmpty() && others.isNotEmpty())
        theirs.forEach { compose.onNodeWithText(it.name).assertExists() }
        others.forEach { compose.onAllNodesWithText(it.name).assertCountEquals(0) }
        // Back changes the bank.
        tap("Back")
        tap("Northwind")
        tap(theirs.first().name)
        tap("This is my card")
        assertEquals(theirs.first().productId, a.confirmed)
    }

    @Test fun aFoundCardThatItsBankDoesNotListKeepsThatBank() {
        val a = ask(CardsPreviewStates.cardFromMessages)
        tap("Northwind")
        pinnedIs(NOT_MY_CARD)
        tap(NOT_MY_CARD)
        tap("Save")
        assertEquals(listOf(UnlistedAnswer(null, BankRef.Listed("nwb"))), a.unlisted)
        compose.onNodeWithText("Northwind credit card").assertIsDisplayed()
    }

    @Test fun aBankWithNoCardsOfThatKindGoesStraightToTheName() {
        val base = CardsPreviewStates.cardFromMessages
        val row = base.copy(banks = base.banks.map { if (it.issuerId == "nwb") it.copy(cards = emptyList()) else it })
        val a = ask(row)
        tap("Northwind")
        type("Name on the card", "Summit")
        tap("Back")
        compose.onNodeWithText("Which bank is it from?").assertIsDisplayed()
        // The bank is not here after all: typed, it is the one that counts.
        tap(NOT_MY_BANK)
        type("Bank name", "Tidewater")
        tap("Next")
        tap("Save")
        assertEquals(listOf(UnlistedAnswer("Summit", BankRef.Typed("Tidewater"))), a.unlisted)
    }

    @Test fun aCardOfAKnownBankIsNotAskedItsBank() {
        val a = ask(CardsPreviewStates.newCard)
        pinnedIs(NOT_MY_CARD)
        tap(NOT_MY_CARD)
        tap("Save")
        assertEquals(listOf(UnlistedAnswer(null, null)), a.unlisted)
        compose.onNodeWithText("Its spending and bills are tracked.", substring = true).assertIsDisplayed()
    }

    @Test fun noneOfTheseAsksNothingMore() {
        val a = ask(CardsPreviewStates.nowListed.nowListed!!.picker)
        compose.onNodeWithText("From Northwind").assertIsDisplayed()
        pinnedIs(NOT_MY_CARD)
        tap(NOT_MY_CARD)
        assertEquals(1, a.none)
        assertTrue(a.unlisted.isEmpty())
    }

    /** The card being asked about scrolls with the list at large text, so there is room to pick from it. */
    @GraphicsMode(GraphicsMode.Mode.NATIVE) // Real text sizes; the default measures every font as tiny.
    @Test fun atLargeTextTheListKeepsRoomForItsCards() {
        compose.setContent {
            CardMaxxingTheme(reduceMotion = true) {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 2f)) {
                    Box(Modifier.requiredSize(320.dp, 730.dp)) { MappingSheetContent(CardsPreviewStates.newCard, true, onConfirm = {}, onHide = {}) }
                }
            }
        }
        val first = CardsPreviewStates.newCard.mappingOptions.first { it.sameIssuer }
        // Enough of its row to read and tap, not only its edge.
        val seen = compose.onNodeWithText(first.name).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertTrue("$seen", seen.height >= with(compose.density) { 48.dp.toPx() })
        // Two rows' worth of list to scroll in.
        compose.onNode(hasScrollToNodeAction()).assertHeightIsAtLeast(200.dp)
        compose.onNodeWithText("My card isn't listed").assertIsDisplayed()
    }

    @Test fun aSearchThatFindsNothingStillEndsInMyCardIsntListed() {
        compose.setContent {
            CardMaxxingTheme(reduceMotion = true) { MappingSheetContent(CardsPreviewStates.newCard, true, onConfirm = {}, onHide = {}, initialQuery = "zzzz") }
        }
        compose.onNodeWithText("We couldn't find “zzzz”. Try fewer letters, or add your card below.").assertIsDisplayed()
        pinnedIs(NOT_MY_CARD)
    }

    /** Several contents in one test, each from a clean slate. */
    private var slot by mutableStateOf<(@Composable () -> Unit)?>(null)
    private var slotSet = false
    private var slotKey by mutableIntStateOf(0)

    private fun ComposeContentTestRule.setContentOnce(content: @Composable () -> Unit) {
        slot = content
        slotKey++
        if (!slotSet) {
            slotSet = true
            setContent { CardMaxxingTheme(reduceMotion = true) { key(slotKey) { slot?.invoke() } } }
        }
        waitForIdle()
    }

    // ----- Asked for from another screen (Home's "Now listed" row) ---------------------------------------------------

    @Test fun aCardAskedAboutFromAnotherScreenOpensItsQuestionOnce() {
        val state = CardsPreviewStates.nowListed
        var taken = 0
        compose.setContent {
            CardMaxxingTheme(reduceMotion = true) { CardsScreen(state, askAbout = state.nowListed!!.id.value, onAsked = { taken++ }) }
        }
        compose.waitForIdle()
        // Taken up once; the sheet it opens is its own window, which this JVM does not draw. What it opens for:
        assertEquals(1, taken)
        assertEquals(state.nowListed!!.picker, state.asking(state.nowListed!!.id.value))
    }

    @Test fun aCardWithNothingLeftToAskOpensNoQuestion() {
        val state = CardsPreviewStates.populated
        var taken = 0
        val answered = state.creditCards.first().id.value
        compose.setContent { CardMaxxingTheme(reduceMotion = true) { CardsScreen(state, askAbout = answered, onAsked = { taken++ }) } }
        compose.waitForIdle()
        assertEquals(1, taken)
        assertNull(state.asking(answered))
        compose.onAllNodesWithText("Pick the name printed on your card.").assertCountEquals(0)
    }

    // ----- The suggested bank (P76) ---------------------------------------------------------------------------------

    @Test fun aKnownBankIsSuggestedAndItsCardsComeFirst() {
        val a = ask(CardsPreviewStates.suggestedSeveral)
        compose.onNodeWithText("From Northwind's messages").assertIsDisplayed().assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        compose.onNodeWithText("This is my card").assertIsNotEnabled()
        // Another bank's card is as pickable as ever.
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Lakeshore Harbor Credit"))
        tap("Lakeshore Harbor Credit")
        tap("This is my card")
        assertEquals("lsb-harbor-credit", a.confirmed)
    }

    @Test fun theOnlyCardThatFitsIsPickedAndStillNeedsTheTap() {
        val a = ask(CardsPreviewStates.suggestedOne)
        compose.onNodeWithText("Is it this one? Check the name on your card.", substring = true).assertIsDisplayed()
        compose.onNodeWithText("This is my card").assertIsEnabled()
        assertNull("nothing is answered for the user", a.confirmed)
        tap("This is my card")
        assertEquals("lsb-harbor-credit", a.confirmed)
    }

    /** A message read while the sheet is open changes the row, not what is picked in front of the user. */
    @Test fun aSuggestionThatArrivesLateIsNotPicked() {
        val first = CardsPreviewStates.suggestedSeveral
        var row by mutableStateOf(first)
        var confirmed: String? = null
        compose.setContentOnce { MappingSheetContent(row, true, onConfirm = { confirmed = it }, onHide = {}) }
        row = first.copy(suggestedProduct = first.mappingOptions.first().productId)
        compose.waitForIdle()
        compose.onNodeWithText("This is my card").assertIsNotEnabled()
        compose.onAllNodesWithText("Is it this one? Check the name on your card.", substring = true).assertCountEquals(0)
        assertNull(confirmed)
    }

    @Test fun aBankWithNoCardsSaysSoAndItsNameIsFilledIn() {
        val a = ask(CardsPreviewStates.suggestedNoCards)
        compose.onNodeWithText("We don't list its credit cards yet. Tap “My card isn't listed” below to add yours.").assertIsDisplayed()
        tap(NOT_MY_CARD)
        compose.onNode(hasSetTextAction() and hasText("Bank name")).assert(hasText("Tidewater"))
        type("Name on the card", "Summit")
        tap("Save")
        assertEquals(listOf(UnlistedAnswer("Summit", null)), a.unlisted)
        compose.onNodeWithText("Tidewater Summit").assertIsDisplayed()
    }

    @Test fun theUserCanNameAnotherBank() {
        for ((typed, said) in listOf("Corner Bank" to BankRef.Typed("Corner Bank"), "northwind bank" to BankRef.Listed("nwb"), "TIDEWATER" to null)) {
            val answers = mutableListOf<UnlistedAnswer>()
            compose.setContentOnce { MappingSheetContent(CardsPreviewStates.suggestedNoCards, true, onConfirm = {}, onHide = {}, onUnlisted = { answers += it }) }
            tap(NOT_MY_CARD)
            compose.onNode(hasSetTextAction() and hasText("Bank name")).performTextReplacement("  ")
            tap("Save")
            compose.onNodeWithText("Enter your bank's name").assertIsDisplayed()
            assertTrue(answers.isEmpty())
            compose.onNode(hasSetTextAction() and hasText("Bank name")).performTextReplacement(typed)
            tap("Save")
            assertEquals(typed, listOf(UnlistedAnswer(null, said)), answers)
        }
    }
}
