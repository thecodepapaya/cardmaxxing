package dev.thecodepapaya.cardmaxxing.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import dev.thecodepapaya.cardmaxxing.theme.LocalReduceMotion
import dev.thecodepapaya.cardmaxxing.theme.Motion
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.thecodepapaya.cardmaxxing.shell.AppShell
import dev.thecodepapaya.cardmaxxing.shell.LocalShellNavigator
import dev.thecodepapaya.cardmaxxing.shell.ScreenProvider
import dev.thecodepapaya.cardmaxxing.shell.TopLevelDestination
import dev.thecodepapaya.cardmaxxing.ui.benefits.BenefitsRoute
import dev.thecodepapaya.cardmaxxing.ui.carddetail.CardDetailRoute
import dev.thecodepapaya.cardmaxxing.ui.cards.CardsRoute
import dev.thecodepapaya.cardmaxxing.theme.Spacing
import dev.thecodepapaya.cardmaxxing.ui.design.LocalScreenBack
import dev.thecodepapaya.cardmaxxing.ui.design.ScreenSkeleton
import dev.thecodepapaya.cardmaxxing.ui.home.HomeRoute
import dev.thecodepapaya.cardmaxxing.ui.onboarding.OnboardingRoute
import dev.thecodepapaya.cardmaxxing.ui.review.ReviewRoute
import dev.thecodepapaya.cardmaxxing.ui.settings.SettingsRoute
import dev.thecodepapaya.cardmaxxing.ui.spend.SpendRoute
import dev.thecodepapaya.cardmaxxing.ui.source.LocalUiEnv
import dev.thecodepapaya.cardmaxxing.ui.source.UiEnv
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentId

/** The screens of the ui package, plugged into the foundation's [AppShell]. */
object UiScreens : ScreenProvider {
    @Composable
    override fun Content(destination: TopLevelDestination, modifier: Modifier) {
        val nav = LocalShellNavigator.current
        Box(modifier) {
            when (destination) {
                TopLevelDestination.HOME -> HomeRoute(
                    onOpenCard = { nav.openCard(it.value) },
                    onOpenCards = { nav.openTab(TopLevelDestination.CARDS) },
                    onOpenBenefits = { nav.openTab(TopLevelDestination.BENEFITS) },
                    onOpenSpend = { nav.openTab(TopLevelDestination.SPEND) },
                    onOpenSettings = { nav.openTab(TopLevelDestination.SETTINGS) },
                )
                TopLevelDestination.BENEFITS -> BenefitsRoute()
                TopLevelDestination.SPEND -> SpendRoute()
                TopLevelDestination.CARDS -> CardsRoute(onOpenCard = { nav.openCard(it.value) })
                TopLevelDestination.REVIEW -> ReviewRoute()
                // Opened from Home's top bar, so it needs the way back that a tab does not have.
                TopLevelDestination.SETTINGS -> CompositionLocalProvider(LocalScreenBack provides nav.back) {
                    SettingsRoute(onOpenReview = { nav.openTab(TopLevelDestination.REVIEW) })
                }
            }
        }
    }

    @Composable
    override fun CardDetail(instrumentId: String, modifier: Modifier) {
        val nav = LocalShellNavigator.current
        Box(modifier) { CardDetailRoute(InstrumentId(instrumentId), onMapCard = { nav.openTab(TopLevelDestination.CARDS) }) }
    }
}

/**
 * The whole UI: first-launch onboarding until it is completed, then the shell with these screens.
 * MainActivity calls this inside its theme with the app's [UiEnv].
 */
@Composable
fun AppUi(env: UiEnv) {
    CompositionLocalProvider(LocalUiEnv provides env) {
        val done by env.source.onboardingDone.collectAsStateWithLifecycle(initialValue = null)
        val reduce = LocalReduceMotion.current
        AnimatedContent(
            targetState = done,
            modifier = Modifier.fillMaxSize(),
            // Only finishing onboarding fades; the first screen after launch is simply there.
            transitionSpec = {
                if (reduce || initialState == null) ContentTransform(EnterTransition.None, ExitTransition.None, sizeTransform = null)
                else ContentTransform(fadeIn(Motion.enter(Motion.MEDIUM)), fadeOut(Motion.exit(Motion.MEDIUM)), sizeTransform = null)
            },
            label = "appUi",
        ) { d ->
            when (d) {
                null -> Loading()
                // The shell's Scaffold sets the text and icon colour; onboarding runs outside it and would fall back to black.
                false -> CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onBackground) { OnboardingRoute(onDone = {}) }
                true -> AppShell(UiScreens)
            }
        }
    }
}

/** The moment before the onboarding flag is read: a skeleton shaped like a typical screen, never a lone spinner. */
@Composable
private fun Loading() {
    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).windowInsetsPadding(WindowInsets.statusBars)) {
        Column(Modifier.padding(top = Spacing.xxl)) { ScreenSkeleton() }
    }
}
