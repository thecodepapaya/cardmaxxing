package app.cccompare.android.shell

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountBox
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.ShoppingCart
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavDestination.Companion.hierarchy
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import kotlinx.serialization.Serializable

/** Type-safe routes of the top-level destinations. */
@Serializable data object HomeRoute

@Serializable data object BenefitsRoute

@Serializable data object SpendRoute

@Serializable data object CardsRoute

@Serializable data object ReviewRoute

@Serializable data object SettingsRoute

/** Card or account detail, opened from Home and Cards (ui package). */
@Serializable data class CardDetailRoute(val instrumentId: String)

/**
 * The top-level destinations, in display order. Those with [inBottomBar] false are opened from other screens
 * (Review: from Home and Settings), keeping the bar within Material 3's three to five destinations.
 */
enum class TopLevelDestination(val route: Any, val label: String, val icon: ImageVector, val summary: String, val inBottomBar: Boolean = true) {
    HOME(HomeRoute, "Home", Icons.Filled.Home, "Benefits available, upcoming dues and balances."),
    BENEFITS(BenefitsRoute, "Benefits", Icons.Filled.Star, "Lounge visits, milestones and rewards available across your cards."),
    SPEND(SpendRoute, "Spend", Icons.Filled.ShoppingCart, "Spend by card, rail and category, built from your bank SMS."),
    CARDS(CardsRoute, "Cards", Icons.Filled.AccountBox, "Cards and accounts found in SMS, and the catalog products they map to."),
    REVIEW(ReviewRoute, "Review", Icons.Filled.Notifications, "Messages the app could not read on its own.", inBottomBar = false),
    SETTINGS(SettingsRoute, "Settings", Icons.Filled.Settings, "Sync, privacy and billing-cycle overrides."),
}

/**
 * Supplies the content of each top-level destination. The screens package registers its implementation through
 * MainActivity; until a destination has a screen, [DefaultScreens] shows its title and summary.
 */
fun interface ScreenProvider {
    @Composable
    fun Content(destination: TopLevelDestination, modifier: Modifier)

    /** Detail of one card or account; no-op until the screens package provides it. */
    @Composable
    fun CardDetail(instrumentId: String, modifier: Modifier) {}
}

/** Navigation actions the screens may trigger, provided by [AppShell] through [LocalShellNavigator]. */
class ShellNavigator(val openTab: (TopLevelDestination) -> Unit, val openCard: (String) -> Unit, val back: () -> Unit)

val LocalShellNavigator = staticCompositionLocalOf { ShellNavigator({}, {}, {}) }

object DefaultScreens : ScreenProvider {
    @Composable
    override fun Content(destination: TopLevelDestination, modifier: Modifier) {
        Column(modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(destination.label, style = MaterialTheme.typography.headlineMedium)
            Text(destination.summary, style = MaterialTheme.typography.bodyLarge)
        }
    }
}

/** Single-activity shell: Scaffold with a bottom navigation bar and one NavHost over [TopLevelDestination]. */
@Composable
fun AppShell(screens: ScreenProvider = DefaultScreens) {
    val navController = rememberNavController()
    val backStackEntry by navController.currentBackStackEntryAsState()
    val current = backStackEntry?.destination
    val navigator = remember(navController) {
        ShellNavigator(
            openTab = { dest ->
                navController.navigate(dest.route) {
                    popUpTo(navController.graph.findStartDestination().id) { saveState = true }
                    launchSingleTop = true
                    restoreState = true
                }
            },
            openCard = { id -> navController.navigate(CardDetailRoute(id)) },
            back = { navController.popBackStack() },
        )
    }
    Scaffold(
        bottomBar = {
            NavigationBar {
                TopLevelDestination.entries.filter { it.inBottomBar }.forEach { dest ->
                    val selected = current?.hierarchy?.any { it.hasRoute(dest.route::class) } == true
                    NavigationBarItem(
                        selected = selected,
                        onClick = {
                            navController.navigate(dest.route) {
                                popUpTo(navController.graph.findStartDestination().id) { saveState = true }
                                launchSingleTop = true
                                restoreState = true
                            }
                        },
                        icon = { Icon(dest.icon, contentDescription = dest.label) },
                        label = { Text(dest.label) },
                    )
                }
            }
        },
    ) { padding ->
        CompositionLocalProvider(LocalShellNavigator provides navigator) {
        NavHost(navController = navController, startDestination = HomeRoute, modifier = Modifier.padding(padding)) {
            composable<HomeRoute> { screens.Content(TopLevelDestination.HOME, Modifier) }
            composable<BenefitsRoute> { screens.Content(TopLevelDestination.BENEFITS, Modifier) }
            composable<SpendRoute> { screens.Content(TopLevelDestination.SPEND, Modifier) }
            composable<CardsRoute> { screens.Content(TopLevelDestination.CARDS, Modifier) }
            composable<ReviewRoute> { screens.Content(TopLevelDestination.REVIEW, Modifier) }
            composable<SettingsRoute> { screens.Content(TopLevelDestination.SETTINGS, Modifier) }
            composable<CardDetailRoute> { entry -> screens.CardDetail(entry.toRoute<CardDetailRoute>().instrumentId, Modifier) }
        }
        }
    }
}
