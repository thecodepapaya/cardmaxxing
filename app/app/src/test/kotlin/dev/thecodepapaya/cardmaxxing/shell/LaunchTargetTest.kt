package dev.thecodepapaya.cardmaxxing.shell

import android.app.Application
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import dev.thecodepapaya.cardmaxxing.theme.CardMaxxingTheme
import org.junit.After
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A tapped new-card notification opens the Cards list, whatever was open on that tab before. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class LaunchTargetTest {
    @get:Rule val compose = createComposeRule()

    private lateinit var nav: ShellNavigator

    private val screens = object : ScreenProvider {
        @Composable override fun Content(destination: TopLevelDestination, modifier: Modifier) {
            nav = LocalShellNavigator.current
            Text("screen ${destination.name}")
        }

        @Composable override fun CardDetail(instrumentId: String, modifier: Modifier) = Text("card $instrumentId")
    }

    @After fun clear() = LaunchTarget.clear()

    private fun openCardThenLeave() {
        compose.setContent { CardMaxxingTheme { AppShell(screens) } }
        compose.runOnIdle { nav.openTab(TopLevelDestination.CARDS) }
        compose.runOnIdle { nav.openCard("a") }
        compose.onNodeWithText("card a").assertExists()
    }

    @Test fun opensTheListWithACardOpenOnTop() {
        openCardThenLeave()
        compose.runOnIdle { LaunchTarget.request(TopLevelDestination.CARDS) }
        compose.onNodeWithText("screen CARDS").assertExists()
        compose.onNodeWithText("card a").assertDoesNotExist()
        assertNull(LaunchTarget.pending.value)
    }

    /** A card page left open on a tab comes back on the card that was kept, wherever the two became one. */
    @Test fun aSavedCardPageFollowsAMergeMadeElsewhere() {
        openCardThenLeave()
        compose.runOnIdle { nav.openTab(TopLevelDestination.HOME) }
        compose.onNodeWithText("screen HOME").assertExists()
        compose.runOnIdle { nav.cardMoved("a", "b") }
        compose.runOnIdle { nav.openTab(TopLevelDestination.CARDS) }
        compose.onNodeWithText("card b").assertExists()
        compose.onNodeWithText("card a").assertDoesNotExist()
    }

    @Test fun opensTheListWhenAnotherTabIsShowing() {
        openCardThenLeave()
        compose.runOnIdle { nav.openTab(TopLevelDestination.SPEND) }
        compose.onNodeWithText("screen SPEND").assertExists()
        compose.runOnIdle { LaunchTarget.request(TopLevelDestination.CARDS) }
        compose.onNodeWithText("screen CARDS").assertExists()
        compose.onNodeWithText("card a").assertDoesNotExist()
    }
}
