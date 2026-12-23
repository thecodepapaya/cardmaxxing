package dev.thecodepapaya.cardmaxxing.ui.design

import android.app.Application
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import dev.thecodepapaya.cardmaxxing.shell.AppNavigationBar
import dev.thecodepapaya.cardmaxxing.shell.AppShell
import dev.thecodepapaya.cardmaxxing.shell.LocalShellNavigator
import dev.thecodepapaya.cardmaxxing.shell.ScreenProvider
import dev.thecodepapaya.cardmaxxing.shell.ShellNavigator
import dev.thecodepapaya.cardmaxxing.shell.TopLevelDestination
import dev.thecodepapaya.cardmaxxing.theme.Spacing
import dev.thecodepapaya.cardmaxxing.ui.home.HomePreviewStates
import dev.thecodepapaya.cardmaxxing.ui.home.HomeScreen
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Filmstrips of the design system's motion (ui-design.md section 7 and 10): each test steps Compose's clock through
 * a list of times and writes the frames side by side to `app/build/outputs/roborazzi/motion_<name>.png`.
 * Record with `./gradlew :app:recordRoborazziDebug --tests '*MotionFilmstripTest*'`.
 *
 * Template for screen agents: call [captureFilmstrip] with your screen (or the piece that moves), and an `action`
 * that triggers the change when the motion follows a state change or a touch.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = PHONE_QUALIFIERS, application = Application::class)
class MotionFilmstripTest : ScreenshotTest() {

    /** Home's first frame: the title, then each section rises and fades in, 45ms apart; the dues total counts up. */
    @Test fun homeEntrance() = captureFilmstrip("home_entrance", frames = listOf(0L, 50L, 100L, 150L, 250L, 400L, 600L, 900L)) {
        HomeScreen(HomePreviewStates.populated())
    }

    /** The hero amount counting up from zero on first appearance. */
    @Test fun moneyCountUp() = captureFilmstrip("money_count_up", frames = listOf(0L, 100L, 200L, 300L, 450L, 600L, 900L), heightDp = 260) {
        ScreenScaffold(title = "Spend") {
            item(key = "hero", contentType = "hero") {
                MoneyHeadline("Spent this month", "₹1,02,450", Modifier.animateItem().padding(horizontal = Spacing.gutter), caption = "86 transactions")
            }
        }
    }

    /** Skeleton → content: the skeleton fades out underneath while the content rises in. */
    @Test fun skeletonToContent() {
        var loading by mutableStateOf(true)
        captureFilmstrip("skeleton_to_content", frames = listOf(0L, 50L, 100L, 150L, 250L, 400L, 700L), action = { loading = false }) {
            ScreenScaffold(title = "Benefits") {
                if (loading) loadingItem(rows = 3)
                else {
                    item(key = "hero", contentType = "hero") {
                        MoneyHeadline("Benefits used this year", "₹18,240", Modifier.animateItem().padding(horizontal = Spacing.gutter))
                    }
                    sectionHeader("cards", "On your cards")
                    item(key = "group", contentType = "group") {
                        CardGroup(listOf("Lounge visits", "Fuel waiver", "Milestone"), Modifier.animateItem().gutter(), dividerInset = TileRowInset) { t ->
                            ListRow(t, supporting = "Aurora Credit", leading = { IconTile(CcIcons.Plane, tone = Tone.Accent) }, onClick = {})
                        }
                    }
                }
            }
        }
    }

    /** Press feedback on the primary button: sinks on a firm spring, springs back with a small overshoot on release. */
    @Test fun pressPrimaryButton() = captureFilmstrip(
        "press_button",
        frames = listOf(0L, 30L, 60L, 120L, 160L, 200L, 260L, 400L),
        heightDp = 140,
        action = { composeRule.onNodeWithTag("target").performTouchInput { down(center) } },
        events = mapOf(120L to { composeRule.onNodeWithTag("target").performTouchInput { up() } }),
    ) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            PrimaryButton("Continue", {}, Modifier.testTag("target").fillMaxWidth().padding(horizontal = Spacing.gutter))
        }
    }

    /** Press feedback on a row inside a card: a subtler sink plus the tone overlay. */
    @Test fun pressRow() = captureFilmstrip(
        "press_row",
        frames = listOf(0L, 30L, 60L, 120L, 160L, 200L, 260L, 400L),
        heightDp = 200,
        action = { composeRule.onNodeWithTag("row").performTouchInput { down(center) } },
        events = mapOf(120L to { composeRule.onNodeWithTag("row").performTouchInput { up() } }),
    ) {
        Column(Modifier.fillMaxSize().padding(top = Spacing.xl), verticalArrangement = Arrangement.spacedBy(Spacing.md)) {
            CardGroup(listOf(0, 1), Modifier.gutter(), dividerInset = TileRowInset) { i ->
                ListRow(
                    if (i == 0) "Messages to review" else "Privacy",
                    Modifier.then(if (i == 0) Modifier.testTag("row") else Modifier),
                    supporting = if (i == 0) "3 waiting" else "What stays on this phone",
                    leading = { IconTile(if (i == 0) CcIcons.Review else CcIcons.Shield) },
                    onClick = {},
                )
            }
        }
    }

    /** A sheet opening: scrim fades, the sheet rises, then its title, body and actions enter in turn. */
    @Test fun sheetOpen() {
        var open by mutableStateOf(false)
        captureFilmstrip("sheet_open", frames = listOf(0L, 50L, 100L, 150L, 250L, 400L, 700L), action = { open = true }) {
            AnimatedSheetPreview(open)
        }
    }

    /** Bottom-bar indicator moving from Home to Settings: slides on a spring and stretches with its speed. */
    @Test fun navIndicator() {
        var selected by mutableStateOf(TopLevelDestination.HOME)
        captureFilmstrip(
            "nav_indicator",
            frames = listOf(0L, 40L, 80L, 120L, 180L, 260L, 400L),
            heightDp = 160,
            action = { selected = TopLevelDestination.SETTINGS },
        ) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) { AppNavigationBar(selected, onSelect = {}) }
        }
    }

    /** Navigation from a tab into a detail screen (shared X axis), and between tabs (fade-through). */
    @Test fun navigationTransitions() {
        var nav: ShellNavigator? = null
        val screens = object : ScreenProvider {
            @Composable
            override fun Content(destination: TopLevelDestination, modifier: Modifier) {
                nav = LocalShellNavigator.current
                if (destination == TopLevelDestination.HOME) HomeScreen(HomePreviewStates.populated(), modifier = modifier)
                else ScreenScaffold(destination.label, modifier, subtitle = destination.summary) {
                    item(key = "x", contentType = "x") { InlineEmpty("Synthetic screen for the transition strip.", Modifier.animateItem().gutter()) }
                }
            }

            @Composable
            override fun CardDetail(instrumentId: String, modifier: Modifier) {
                ScreenScaffold("Aurora Credit", modifier, onBack = {}) {
                    item(key = "hero", contentType = "hero") {
                        MoneyHeadline("Outstanding", "₹42,300", Modifier.animateItem().padding(horizontal = Spacing.gutter), caption = "Observed 2 h ago")
                    }
                }
            }
        }
        captureFilmstrip("nav_detail", frames = listOf(0L, 50L, 100L, 150L, 250L, 400L, 600L), action = { nav!!.openCard("card-1") }) {
            AppShell(screens)
        }
        captureFilmstrip("nav_tabs", frames = listOf(0L, 50L, 100L, 150L, 250L, 400L, 600L), action = { nav!!.openTab(TopLevelDestination.BENEFITS) }) {
            AppShell(screens)
        }
    }
}

/**
 * The sheet chrome as it opens, for the filmstrip: a modal sheet's own window cannot be captured on the JVM, so this
 * animates [SheetPreview]'s parts with the springs the design system uses (scrim fade; sheet rise on
 * `Motion.gentle()`); the content entrance inside is the real one from [SheetSurface].
 */
@Composable
private fun AnimatedSheetPreview(open: Boolean) {
    Box(Modifier.fillMaxSize()) {
        HomeScreen(HomePreviewStates.populated())
        androidx.compose.animation.AnimatedVisibility(
            visible = open,
            enter = androidx.compose.animation.fadeIn(dev.thecodepapaya.cardmaxxing.theme.Motion.enter()),
            exit = androidx.compose.animation.fadeOut(),
        ) {
            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.7f)))
        }
        androidx.compose.animation.AnimatedVisibility(
            visible = open,
            modifier = Modifier.align(Alignment.BottomCenter),
            enter = androidx.compose.animation.slideInVertically(dev.thecodepapaya.cardmaxxing.theme.Motion.gentle()) { it },
            exit = androidx.compose.animation.slideOutVertically { it },
        ) {
            SheetSurface {
                SheetContent(
                    title = "Statement day",
                    supporting = "The day each month this card's statement is generated.",
                    actions = {
                        PrimaryButton("Save", {}, Modifier.fillMaxWidth())
                        SecondaryButton("Use the estimate", {}, Modifier.fillMaxWidth())
                    },
                ) {
                    Text("Estimated from 4 statements: the 14th.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

