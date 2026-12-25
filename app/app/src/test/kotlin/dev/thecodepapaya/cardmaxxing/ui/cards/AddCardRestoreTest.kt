package dev.thecodepapaya.cardmaxxing.ui.cards

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentKind
import dev.thecodepapaya.cardmaxxing.theme.CardMaxxingTheme
import dev.thecodepapaya.cardmaxxing.ui.preview.FakeData
import java.time.Duration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock

/** "Add a card" across a rotation: the answer to a save in progress is shown, and the card is not added twice. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, qualifiers = "w360dp-h800dp-xhdpi")
class AddCardRestoreTest {
    @get:Rule val compose = createComposeRule()

    private var outcome by mutableStateOf<AddOutcome?>(null)
    private var adding by mutableStateOf(false)
    private var adds = 0
    private var attempt by mutableStateOf(0)

    private fun start(): StateRestorationTester {
        val tester = StateRestorationTester(compose)
        tester.setContent {
            CardMaxxingTheme(reduceMotion = true) {
                AddCardSheetContent(
                    CardsPreviewStates.populated.banks, onAdd = { adds++; adding = true }, initialBank = "nwb",
                    initialProduct = "nwb-aurora-credit", initialDigits = "4401", outcome = outcome, adding = adding,
                )
            }
        }
        compose.onNodeWithText("Add card").performClick()
        compose.waitForIdle()
        assertEquals(1, adds)
        return tester
    }

    private fun answer(o: AddOutcome) = compose.runOnIdle { outcome = o; adding = false }

    @Test fun anAnswerThatComesAfterRotationIsShown() {
        val tester = start()
        tester.emulateSavedInstanceStateRestore()
        answer(AddOutcome.Added(FakeData.AURORA))
        compose.onNodeWithText("Done").assertIsDisplayed()
    }

    @Test fun aRefusalThatComesAfterRotationIsShown() {
        val tester = start()
        tester.emulateSavedInstanceStateRestore()
        answer(AddOutcome.Refused("Already in your cards."))
        compose.onNodeWithText("Already in your cards.").assertIsDisplayed()
    }

    /** The same refusal twice, the second so fast that the screen never sees the save in between. */
    @Test fun theSameRefusalTwiceLeavesTheButtonWorking() {
        compose.setContent {
            CardMaxxingTheme(reduceMotion = true) {
                AddCardSheetContent(
                    CardsPreviewStates.populated.banks,
                    onAdd = { adds++; attempt++; outcome = AddOutcome.Refused("Couldn't add that card.") },
                    initialBank = "nwb", initialProduct = "nwb-aurora-credit", initialDigits = "4401", outcome = outcome, attempt = attempt,
                )
            }
        }
        repeat(3) { n ->
            compose.onNodeWithText("Add card").performClick()
            compose.waitForIdle()
            assertEquals(n + 1, adds)
            compose.onNodeWithText("Couldn't add that card.").assertIsDisplayed()
            ShadowSystemClock.advanceBy(Duration.ofSeconds(1)) // past the button's double-tap guard
        }
    }

    /** The process was closed while saving: nobody will answer, so the button works again. */
    @Test fun withoutAnAnswerComingTheUserCanTryAgain() {
        val tester = start()
        adding = false
        tester.emulateSavedInstanceStateRestore()
        compose.onNodeWithText("Add card").performClick()
        compose.waitForIdle()
        assertEquals(2, adds)
    }

    /** "Which card is this?" with a card picked beforehand (P76): the user's own pick outlives the process, and nothing is saved by it. */
    @Test fun aPickInsteadOfTheSuggestedCardSurvivesAndSavesNothing() {
        var said: CardAnswer? = null
        val tester = StateRestorationTester(compose)
        tester.setContent {
            CardMaxxingTheme(reduceMotion = true) {
                MappingSheetContent(CardsPreviewStates.suggestedOne, onAnswer = { said = it }, onHide = {})
            }
        }
        tester.emulateSavedInstanceStateRestore()
        assertNull(said)
        compose.onNodeWithText("It's a different Lakeshore credit card").performClick()
        compose.waitForIdle()
        tester.emulateSavedInstanceStateRestore()
        assertNull(said)
        compose.onNodeWithText("This is my card").performClick()
        compose.waitForIdle()
        assertEquals(CardAnswer("lsb", InstrumentKind.CREDIT_CARD, null), said)
    }
}
