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
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextClearance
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
 * "Add a card" and "Which card is this?" for any bank and any card: with long and short lists and with none, every
 * bank can be reached, and nothing is saved before the user says so (D114).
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

    /** [text] is a row of the list, scrolled to when it is further down. */
    private fun rowIs(text: String) {
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText(text))
        compose.onNodeWithText(text).assertIsDisplayed()
    }

    /** The step's last row, [text], tapped. */
    private fun tapRow(text: String) {
        rowIs(text)
        tap(text)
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

    @Test fun everyBankCanBeReachedForAnyNumberOfBanks() {
        for (n in listOf(1, 4, 60)) {
            val banks = CardsPreviewStates.generatedBanks(n)
            compose.setContentOnce { AddCardSheetContent(banks, onAdd = {}) }
            // A search only once there is enough to need one.
            searchFields(if (n > 4) 1 else 0)
            banks.forEach { rowIs(it.name) }
            compose.onNodeWithText("Cards and bank accounts also show up on their own from your bank's messages.").assertIsDisplayed()
        }
    }

    @Test fun aBankTheListLacksIsEnough() {
        add(CardsPreviewStates.populated.banks.filter { it.cards.isEmpty() })
        compose.onNodeWithText("Add a card").assertIsDisplayed()
        tap("Tidewater")
        // Credit or debit is required, and nothing is chosen to start with.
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
            listOf<AddCardSpec>(AddCardSpec.Unlisted("tidewater-bank", InstrumentKind.DEBIT_CARD, "5566", cardName = "Harbour", network = Network.RUPAY)),
            added,
        )
    }

    @Test fun withNoBanksAtAllTheStepSaysSo() {
        add(emptyList())
        compose.onNodeWithText("We don't have any banks to show yet.").assertIsDisplayed()
        searchFields(0)
    }

    @Test fun aBankWithNoCardsStillTakesACard() {
        val banks = CardsPreviewStates.generatedBanks(3)
        val bare = banks.single { it.cards.isEmpty() }
        add(banks)
        tap(bare.name)
        // Nothing to pick from, so the card is described at once.
        compose.onNodeWithText("We'll track its spending and bills.").assertIsDisplayed()
        tap("Back")
        tap(bare.name)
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
            listOf<AddCardSpec>(AddCardSpec.Unlisted(bare.issuerId, InstrumentKind.CREDIT_CARD, "7001", statementDay = 12, creditLimit = Paise(20_000_000))),
            added,
        )
    }

    @Test fun skipAddsTheCardWithoutTheDetails() {
        val banks = CardsPreviewStates.generatedBanks(3)
        val bank = banks.first { it.cards.isNotEmpty() }
        add(banks, initialBank = bank.issuerId)
        tapRow("It's a different ${bank.name} card")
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

    @Test fun cardsAreSearchedPastSixAndAnotherCardIsAlwaysTheLastChoice() {
        val banks = CardsPreviewStates.generatedBanks(2, cardsEach = 30)
        val bank = banks.single { it.cards.isNotEmpty() }
        val other = "It's a different ${bank.name} card"
        compose.setContentOnce { AddCardSheetContent(banks, onAdd = {}, initialBank = bank.issuerId) }
        searchFields(1)
        rowIs(other)
        compose.onNode(hasSetTextAction()).performTextInput("no such card")
        compose.onNodeWithText("We couldn't find “no such card”. Try fewer letters.").assertIsDisplayed()
        compose.onNodeWithText(other).assertIsDisplayed()
        // Six cards or fewer: no search.
        val few = CardsPreviewStates.generatedBanks(2, cardsEach = 6)
        compose.setContentOnce { AddCardSheetContent(few, onAdd = {}, initialBank = few.single { it.cards.isNotEmpty() }.issuerId) }
        searchFields(0)
        rowIs(other)
    }

    @Test fun aSearchFindsBanksAndCardsAndACardGoesStraightToItsDigits() {
        add(CardsPreviewStates.busy.banks)
        compose.onAllNodesWithText("Northwind Aurora Credit").assertCountEquals(0)
        compose.onNode(hasSetTextAction()).performTextInput("north")
        compose.onNodeWithText("Banks").assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        compose.onNodeWithText("Cards").assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        compose.onNodeWithText("Northwind").assertIsDisplayed()
        compose.onAllNodesWithText("Lakeshore").assertCountEquals(0)
        tapRow("Northwind Aurora Credit")
        compose.onNode(hasSetTextAction()).performTextInput("1234")
        tap("Add card")
        assertEquals(listOf<AddCardSpec>(AddCardSpec.Listed("nwb-aurora-credit", "1234")), added)
    }

    @Test fun aBankSearchThatFindsNothingOffersNothingElse() {
        add(CardsPreviewStates.generatedBanks(60))
        compose.onNode(hasSetTextAction()).performTextInput("Tidewater")
        compose.onNodeWithText("We couldn't find “Tidewater”. Try fewer letters.").assertIsDisplayed()
        compose.onNode(hasSetTextAction()).performTextClearance()
        compose.onNodeWithText(CardsPreviewStates.generatedBanks(60).first().name).assertIsDisplayed()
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
        val said = mutableListOf<CardAnswer>()
        var hidden = 0
        var closed = 0
    }

    private fun ask(row: InstrumentRow): Answers {
        val a = Answers()
        compose.setContent {
            CardMaxxingTheme(reduceMotion = true) {
                MappingSheetContent(row, onAnswer = { a.said += it }, onHide = { a.hidden++ }, onDone = { a.closed++ })
            }
        }
        return a
    }

    private fun credit(bank: String, product: String? = null) = CardAnswer(bank, InstrumentKind.CREDIT_CARD, product)

    @Test fun aFoundCardCanBeAnsweredForWithNoCardsToPickFrom() {
        val a = ask(CardsPreviewStates.cardFromMessages.copy(banks = CardsPreviewStates.cardFromMessages.banks.map { it.copy(cards = emptyList()) }))
        compose.onNodeWithText("First seen in an SMS on", substring = true).assertIsDisplayed()
        compose.onAllNodesWithText("TDWTRB", substring = true).assertCountEquals(0)
        compose.onAllNodesWithText("This is my card").assertCountEquals(0)
        compose.onNodeWithText("Not my card, hide it").assertIsDisplayed()
        // The bank is not known, so it is asked first; the bank alone is then the answer.
        compose.onNodeWithText("Which bank is it from?").assertIsDisplayed()
        tap("Tidewater")
        compose.onNodeWithText("Tidewater credit card").assertIsDisplayed()
        tap("This is my card")
        assertEquals(listOf(credit("tidewater-bank")), a.said)
        compose.onNodeWithText("Its spending and bills are tracked.", substring = true).assertIsDisplayed()
        tap("Done")
        assertEquals(1, a.closed)
    }

    @Test fun aFoundCardOfAnUnknownBankIsAskedItsBankThenShownOnlyThatBanksCards() {
        val row = CardsPreviewStates.cardFromMessages
        val a = ask(row)
        compose.onNodeWithText("Which bank is it from?").assertIsDisplayed()
        row.banks.flatMap { it.cards }.forEach { compose.onAllNodesWithText(it.name).assertCountEquals(0) }
        tap("Northwind")
        val (own, others) = row.banks.partition { it.issuerId == "nwb" }
        val theirs = own.single().cards
        theirs.forEach { compose.onNodeWithText(it.name).assertExists() }
        others.flatMap { it.cards }.forEach { compose.onAllNodesWithText(it.name).assertCountEquals(0) }
        // Back changes the bank.
        tap("Back")
        tap("Northwind")
        tap(theirs.first().name)
        tap("This is my card")
        assertEquals(listOf(credit("nwb", theirs.first().productId)), a.said)
    }

    @Test fun aFoundCardThatItsBankDoesNotListKeepsThatBank() {
        val a = ask(CardsPreviewStates.cardFromMessages)
        tap("Northwind")
        compose.onNodeWithText("This is my card").assertIsNotEnabled()
        tapRow("It's a different Northwind credit card")
        tap("This is my card")
        assertEquals(listOf(credit("nwb")), a.said)
        compose.onNodeWithText("Northwind credit card").assertIsDisplayed()
    }

    @Test fun showAllBanksReachesAnyOtherBankAndCard() {
        val a = ask(CardsPreviewStates.newCard)
        compose.onAllNodesWithText("Lakeshore Harbor Credit").assertCountEquals(0)
        tap("Show all banks")
        // The bank its messages come from stays first.
        compose.onNodeWithText("Sends this card's messages").assertIsDisplayed()
        val top = { name: String -> compose.onNodeWithText(name).fetchSemanticsNode().boundsInRoot.top }
        assertTrue(top("Northwind") < top("Lakeshore"))
        compose.onAllNodesWithText("Not my card, hide it").assertCountEquals(0)
        // Back leaves things as they were.
        tap("Back")
        compose.onNodeWithText("Show all banks").assertIsDisplayed()
        tap("Show all banks")
        tap("Lakeshore")
        tap("Lakeshore Harbor Credit")
        assertTrue(a.said.isEmpty())
        tap("This is my card")
        assertEquals(listOf(credit("lsb", "lsb-harbor-credit")), a.said)
    }

    @Test fun aCardFoundBySearchIsPickedAndStillNeedsTheTap() {
        val a = ask(CardsPreviewStates.cardFromMessages.copy(banks = CardsPreviewStates.busy.banks))
        compose.onNode(hasSetTextAction()).performTextInput("harbor")
        tap("Lakeshore Harbor Credit")
        assertTrue(a.said.isEmpty())
        tap("This is my card")
        assertEquals(listOf(credit("lsb", "lsb-harbor-credit")), a.said)
    }

    @Test fun theSheetCanBeLeftWithoutAnAnswer() {
        val a = ask(CardsPreviewStates.cardFromMessages)
        tap("Not my card, hide it")
        assertEquals(1, a.hidden)
        assertEquals(1, a.closed)
        assertTrue(a.said.isEmpty())
    }

    @Test fun theOtherKindIsThereOnlyWhenTheKindWasAGuess() {
        val base = CardsPreviewStates.newCard
        var row by mutableStateOf(base)
        val said = mutableListOf<CardAnswer>()
        compose.setContentOnce { MappingSheetContent(row, onAnswer = { said += it }, onHide = {}, initialBank = "lsb") }
        compose.onAllNodesWithText("Debit cards").assertCountEquals(0)
        row = base.copy(kindGuessed = true)
        compose.setContentOnce { MappingSheetContent(row, onAnswer = { said += it }, onHide = {}, initialBank = "lsb") }
        compose.onAllNodesWithText("Lakeshore Anchor Debit").assertCountEquals(0)
        tapRow("Debit cards")
        tapRow("Lakeshore Anchor Debit")
        tapRow("It's a different Lakeshore debit card")
        tap("This is my card")
        assertEquals(listOf(CardAnswer("lsb", InstrumentKind.DEBIT_CARD, null)), said)
    }

    @Test fun aNowListedCardThatIsStillAnotherIsOneTapMore() {
        val a = ask(CardsPreviewStates.nowListed.nowListed!!.picker)
        compose.onNodeWithText("From Northwind").assertIsDisplayed()
        tapRow("It's a different Northwind credit card")
        tap("This is my card")
        assertEquals(listOf(credit("nwb")), a.said)
    }

    // ----- Two cards that become one (D114) ---------------------------------------------------------------------------

    private fun askToMerge(): Answers {
        val a = ask(CardsPreviewStates.sameDigits)
        tap("Lakeshore")
        tap("Lakeshore Harbor Credit")
        tap("This is my card")
        return a
    }

    @Test fun makingTwoCardsOneIsAskedFirst() {
        val a = askToMerge()
        compose.onNodeWithText("Make these one card?").assertIsDisplayed().assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        compose.onNodeWithText("Credit card ending\u00A07720").assertIsDisplayed()
        compose.onNodeWithText("Lakeshore Harbor Credit ending\u00A07720").assertIsDisplayed()
        compose.onNodeWithText("Already in your cards").assertIsDisplayed()
        compose.onNodeWithText("They'll become one card with the payments of both. You can't undo this.").assertIsDisplayed()
        assertTrue(a.said.isEmpty())
        tap("Make them one card")
        // The answer says which card the user agreed to.
        assertEquals(listOf(credit("lsb", "lsb-harbor-credit").copy(mergeWith = CardsPreviewStates.sameDigits.sameDigits.single().card.id)), a.said)
    }

    /** Another card of a bank, made one with a card whose product is known: the end of the sheet shows what it now is. */
    @Test fun aDifferentCardMadeOneWithAKnownOneEndsOnThatCard() {
        val a = ask(CardsPreviewStates.sameDigits)
        tap("Lakeshore")
        tapRow("It's a different Lakeshore credit card")
        tap("This is my card")
        tap("Make them one card")
        assertEquals("lsb" to null, a.said.single().let { it.issuerId to it.productId })
        compose.onNodeWithText("Lakeshore Harbor Credit").assertIsDisplayed()
    }

    /** An answer that could not be saved without asking opens the sheet on the question, as soon as the other card is known. */
    @Test fun theQuestionOpensAgainWhenTheOtherCardTurnedUpLate() {
        val full = CardsPreviewStates.sameDigits
        var row by mutableStateOf(full.copy(sameDigits = emptyList()))
        val said = mutableListOf<CardAnswer>()
        compose.setContentOnce {
            MappingSheetContent(row, onAnswer = { said += it }, onHide = {}, initialStage = MappingStage.Merge, initialBank = "lsb", initialAnswer = credit("lsb", "lsb-harbor-credit"))
        }
        compose.onNodeWithText("This is my card").assertIsEnabled()
        row = full
        compose.waitForIdle()
        compose.onNodeWithText("Make these one card?").assertIsDisplayed()
        // The other card went meanwhile: there is nothing to ask, and the choice is there again.
        row = full.copy(sameDigits = emptyList())
        compose.waitForIdle()
        compose.onNodeWithText("This is my card").assertIsEnabled()
        tap("This is my card")
        assertEquals(listOf(credit("lsb", "lsb-harbor-credit")), said)
    }

    @Test fun theScreenTakesUpAQuestionOnce() {
        val state = CardsPreviewStates.populated
        val ask = AskAgain(state.newlyDetected.first().id, credit("lsb", "lsb-harbor-credit"))
        var taken = 0
        compose.setContent { CardMaxxingTheme(reduceMotion = true) { CardsScreen(state.copy(askAgain = ask), onAskedAgain = { taken++ }) } }
        compose.waitForIdle()
        assertEquals(1, taken)
    }

    /** Words in any order, parts of words, capitals and accents; a bank's name before a card's is one search. */
    @Test fun aSearchIsForgiving() {
        val banks = listOf(
            AddCardBank("nwb", "Northwind", listOf(ProductOption("a", "Northwind Aurora Crédit", InstrumentKind.CREDIT_CARD, "Northwind", "Visa"))),
            AddCardBank("aur", "Aurora", listOf(ProductOption("h", "Harbor", InstrumentKind.DEBIT_CARD, "Aurora", "RuPay")), fullName = "Aurora Co-operative Bank"),
        )
        fun found(q: String) = searchBanks(banks, q).map { it.issuerId } to banks.flatMap { searchCards(it.cards, q) }.map { it.productId }
        assertEquals("a bank and a card with the same word", listOf("aur") to listOf("a", "h"), found("AURORA"))
        assertEquals(emptyList<String>() to listOf("a"), found("credit  north"))
        assertEquals(emptyList<String>() to listOf("h"), found("aurora harb"))
        assertEquals(listOf("aur") to emptyList<String>(), found("operative"))
        assertEquals(emptyList<String>() to listOf("a"), found("visa"))
        assertEquals(emptyList<String>() to emptyList<String>(), found("aurora zzz"))
        assertEquals(listOf("nwb", "aur") to listOf("a", "h"), found("  "))
    }

    @Test fun cancelLeavesBothCardsAndGoesBackToTheChoice() {
        val a = askToMerge()
        tap("Cancel")
        assertTrue(a.said.isEmpty())
        // The choice is as it was, and is asked about again.
        compose.onNodeWithText("This is my card").assertIsEnabled()
        tap("This is my card")
        compose.onNodeWithText("Make these one card?").assertIsDisplayed()
        assertTrue(a.said.isEmpty())
    }

    @Test fun anotherBanksCardWithThoseDigitsIsNotAskedAbout() {
        val a = ask(CardsPreviewStates.sameDigits)
        tap("Northwind")
        tap("Northwind Aurora Credit")
        tap("This is my card")
        assertEquals(listOf(credit("nwb", "nwb-aurora-credit")), a.said)
    }

    /** The card being asked about scrolls with the list at large text, so there is room to pick from it. */
    @GraphicsMode(GraphicsMode.Mode.NATIVE) // Real text sizes; the default measures every font as tiny.
    @Test fun atLargeTextTheListKeepsRoomForItsCards() {
        compose.setContent {
            CardMaxxingTheme(reduceMotion = true) {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 2f)) {
                    Box(Modifier.requiredSize(320.dp, 730.dp)) { MappingSheetContent(CardsPreviewStates.newCard, onAnswer = {}, onHide = {}) }
                }
            }
        }
        val first = CardsPreviewStates.newCard.let { row -> row.cardsOf(row.banks.single { it.issuerId == row.bankId }).first() }
        // Enough of its row to read and tap, not only its edge.
        val seen = compose.onNodeWithText(first.name).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertTrue("$seen", seen.height >= with(compose.density) { 48.dp.toPx() })
        // Two rows' worth of list to scroll in.
        compose.onNode(hasScrollToNodeAction()).assertHeightIsAtLeast(200.dp)
        compose.onNodeWithText("Show all banks").assertIsDisplayed()
    }

    @Test fun aSearchThatFindsNothingStillEndsInAnotherCardOfTheBank() {
        compose.setContent {
            CardMaxxingTheme(reduceMotion = true) { MappingSheetContent(CardsPreviewStates.newCard.manyCards(), onAnswer = {}, onHide = {}, initialQuery = "zzzz") }
        }
        compose.onNodeWithText("We couldn't find “zzzz”. Try fewer letters.").assertIsDisplayed()
        compose.onNodeWithText("It's a different Northwind credit card").assertIsDisplayed()
        compose.onNodeWithText("Show all banks").assertIsDisplayed()
    }

    /** The row with enough cards of its bank to search. */
    private fun InstrumentRow.manyCards(): InstrumentRow = copy(
        banks = banks.map { b -> if (b.issuerId != bankId) b else b.copy(cards = b.cards + (1..6).map { n -> b.cards.first().copy(productId = "more-$n", name = "Northwind Meadow $n") }) },
    )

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
        tap("Northwind Pulse UPI")
        tap("This is my card")
        assertEquals(listOf(credit("nwb", "nwb-pulse-upi-credit")), a.said)
    }

    @Test fun theOnlyCardThatFitsIsPickedAndStillNeedsTheTap() {
        val a = ask(CardsPreviewStates.suggestedOne)
        compose.onNodeWithText("Is it this one? Check the name on your card.", substring = true).assertIsDisplayed()
        compose.onNodeWithText("This is my card").assertIsEnabled()
        assertTrue("nothing is answered for the user", a.said.isEmpty())
        tap("This is my card")
        assertEquals(listOf(credit("lsb", "lsb-harbor-credit")), a.said)
    }

    /** A message read while the sheet is open changes the row, not what is picked in front of the user. */
    @Test fun aSuggestionThatArrivesLateIsNotPicked() {
        val first = CardsPreviewStates.suggestedSeveral
        var row by mutableStateOf(first)
        var said: CardAnswer? = null
        compose.setContentOnce { MappingSheetContent(row, onAnswer = { said = it }, onHide = {}) }
        row = first.copy(suggestedProduct = "nwb-aurora-credit")
        compose.waitForIdle()
        compose.onNodeWithText("This is my card").assertIsNotEnabled()
        compose.onAllNodesWithText("Is it this one? Check the name on your card.", substring = true).assertCountEquals(0)
        assertNull(said)
    }

    @Test fun aSuggestedBankWithNoCardsIsAnAnswerByItself() {
        val a = ask(CardsPreviewStates.suggestedNoCards)
        compose.onNodeWithText("From Tidewater's messages").assertIsDisplayed()
        compose.onNodeWithText("We don't list its credit cards yet.", substring = true).assertIsDisplayed()
        // The card's name above, and the choice.
        compose.onAllNodesWithText("Tidewater credit card").assertCountEquals(2)
        // The one thing there is to pick is picked, and still needs the tap.
        assertTrue(a.said.isEmpty())
        tap("This is my card")
        assertEquals(listOf(credit("tidewater-bank")), a.said)
    }
}
