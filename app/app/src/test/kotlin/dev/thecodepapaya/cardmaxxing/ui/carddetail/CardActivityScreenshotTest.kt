package dev.thecodepapaya.cardmaxxing.ui.carddetail

import android.app.Application
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.test.performScrollToNode
import dev.thecodepapaya.cardmaxxing.core.model.OwnTransfer
import dev.thecodepapaya.cardmaxxing.core.model.Spend
import dev.thecodepapaya.cardmaxxing.shell.AppShell
import dev.thecodepapaya.cardmaxxing.shell.LocalShellNavigator
import dev.thecodepapaya.cardmaxxing.shell.ScreenProvider
import dev.thecodepapaya.cardmaxxing.shell.ShellNavigator
import dev.thecodepapaya.cardmaxxing.shell.TopLevelDestination
import dev.thecodepapaya.cardmaxxing.theme.CardMaxxingTheme
import dev.thecodepapaya.cardmaxxing.ui.UiScreens
import dev.thecodepapaya.cardmaxxing.ui.design.ScreenshotTest
import dev.thecodepapaya.cardmaxxing.ui.preview.CardDetailSamples
import dev.thecodepapaya.cardmaxxing.ui.preview.FakeData
import dev.thecodepapaya.cardmaxxing.ui.preview.FakeUiSource
import dev.thecodepapaya.cardmaxxing.ui.source.LocalUiEnv
import dev.thecodepapaya.cardmaxxing.ui.source.UiEnv
import java.time.Clock
import java.time.ZoneOffset
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** "All activity" in every state, and the way to it from Card detail and back. PNGs: cardactivity_<state>_<variant>.png. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w360dp-h2000dp-xhdpi", application = Application::class)
class CardActivityScreenshotTest : ScreenshotTest() {

    private fun shot(name: String, height: Int, state: CardActivityUiState) =
        captureVariants("cardactivity_$name", heightDp = height) { CardActivityScreen(state, onBack = {}) }

    @Test fun long() = shot("long", 1400, CardDetailSamples.activity)
    @Test fun saidSpend() = shot("said_spend", 700, CardDetailSamples.activityOf(FakeData.SAVINGS, listOf(CardDetailSamples.saidSpend)))
    @Test fun empty() = shot("empty", 800, CardDetailSamples.activityOf(FakeData.SAVINGS, emptyList()))
    @Test fun loading() = shot("loading", 800, CardActivityUiState())
    @Test fun error() = shot("error", 800, CardActivityUiState(loading = false, error = true))
    @Test fun notFound() = shot("not_found", 800, CardActivityUiState(loading = false, notFound = true))
    @Test fun tightLong() = captureTight("cardactivity_long", heightDp = 1400) { CardActivityScreen(CardDetailSamples.activity, onBack = {}) }

    /** Card detail with more than it shows: "See all" beside "Recent activity". */
    @Test fun entry() = captureVariants("carddetail_see_all", heightDp = 1000) { CardDetailScreen(CardDetailSamples.accountLong, onBack = {}) }

    @Test fun noSeeAllWhenEverythingIsShown() {
        composeRule.setContent { CardMaxxingTheme(reduceMotion = true) { CardDetailScreen(CardDetailSamples.account, onBack = {}) } }
        composeRule.onAllNodesWithText("See all").assertCountEquals(0)
    }

    /** The whole way: card, "See all", an old transfer, "This was a spend", "Undo", and Back to the card. */
    @Config(qualifiers = "w360dp-h800dp-xhdpi")
    @Test fun anOldTransferIsReachedFromTheCardAndBackReturnsToIt() {
        val history = CardDetailSamples.longHistory()
        val old = history.last { it is OwnTransfer }.id
        val source = FakeUiSource(events = history)
        lateinit var nav: ShellNavigator
        val screens = object : ScreenProvider by UiScreens {
            @androidx.compose.runtime.Composable
            override fun Content(destination: TopLevelDestination, modifier: androidx.compose.ui.Modifier) {
                nav = LocalShellNavigator.current
            }
        }
        composeRule.setContent {
            val scope = androidx.compose.runtime.rememberCoroutineScope()
            val env = androidx.compose.runtime.remember { UiEnv(source, Clock.fixed(FakeData.NOW, ZoneOffset.UTC), appScope = scope) }
            CardMaxxingTheme(reduceMotion = true) { CompositionLocalProvider(LocalUiEnv provides env) { AppShell(screens) } }
        }
        composeRule.runOnIdle { nav.openCard(FakeData.SAVINGS.value) }
        composeRule.waitUntil(5_000) { composeRule.onAllNodesWithText("This card", substring = true).fetchSemanticsNodes().isEmpty() && composeRule.onAllNodes(hasScrollAction()).fetchSemanticsNodes().isNotEmpty() }
        composeRule.waitUntil(5_000) { runCatching { composeRule.onAllNodes(hasScrollAction()).onFirst().performScrollToNode(hasText("See all")) }.isSuccess }
        composeRule.onNodeWithText("See all").performClick()
        composeRule.waitUntil(5_000) { composeRule.onAllNodesWithText("December").fetchSemanticsNodes().isNotEmpty() }

        composeRule.onAllNodes(hasScrollAction()).onFirst().performScrollToKey("txn-" + old.value)
        composeRule.onAllNodesWithText("To your Northwind card").onFirst().performClick()
        composeRule.onNodeWithText("This was a spend").performClick()
        composeRule.waitUntil(5_000) { source.events.value.single { it.id == old } is Spend }
        composeRule.waitUntil(5_000) { composeRule.onAllNodesWithText("Undo").fetchSemanticsNodes().isNotEmpty() }
        composeRule.onNodeWithText("Undo").performClick()
        composeRule.waitUntil(5_000) { source.events.value.single { it.id == old } is OwnTransfer }

        composeRule.onNodeWithContentDescription("Back").performClick()
        composeRule.waitUntil(5_000) { composeRule.onAllNodesWithText("See all").fetchSemanticsNodes().isNotEmpty() }
        assertTrue(composeRule.onAllNodesWithText("All activity").fetchSemanticsNodes().isEmpty())
    }
}
