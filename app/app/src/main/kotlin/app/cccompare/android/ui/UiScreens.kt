package app.cccompare.android.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.cccompare.android.shell.AppShell
import app.cccompare.android.shell.LocalShellNavigator
import app.cccompare.android.shell.ScreenProvider
import app.cccompare.android.shell.TopLevelDestination
import app.cccompare.android.ui.benefits.BenefitsRoute
import app.cccompare.android.ui.carddetail.CardDetailRoute
import app.cccompare.android.ui.cards.CardsRoute
import app.cccompare.android.theme.Spacing
import app.cccompare.android.ui.design.ScreenSkeleton
import app.cccompare.android.ui.home.HomeRoute
import app.cccompare.android.ui.onboarding.OnboardingRoute
import app.cccompare.android.ui.review.ReviewRoute
import app.cccompare.android.ui.settings.SettingsRoute
import app.cccompare.android.ui.spend.SpendRoute
import app.cccompare.android.ui.source.LocalUiEnv
import app.cccompare.android.ui.source.UiEnv
import app.cccompare.core.model.InstrumentId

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
                    onOpenReview = { nav.openTab(TopLevelDestination.REVIEW) },
                    onOpenBenefits = { nav.openTab(TopLevelDestination.BENEFITS) },
                )
                TopLevelDestination.BENEFITS -> BenefitsRoute()
                TopLevelDestination.SPEND -> SpendRoute()
                TopLevelDestination.CARDS -> CardsRoute(onOpenCard = { nav.openCard(it.value) })
                TopLevelDestination.REVIEW -> ReviewRoute()
                TopLevelDestination.SETTINGS -> SettingsRoute(onOpenReview = { nav.openTab(TopLevelDestination.REVIEW) })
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
        when (done) {
            null -> Loading()
            false -> OnboardingRoute(onDone = {})
            true -> AppShell(UiScreens)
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
