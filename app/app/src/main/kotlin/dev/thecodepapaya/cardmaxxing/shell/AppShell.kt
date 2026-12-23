package dev.thecodepapaya.cardmaxxing.shell

import dev.thecodepapaya.cardmaxxing.ui.design.SLANT
import dev.thecodepapaya.cardmaxxing.ui.design.drawSlantBar

import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.snap
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import dev.thecodepapaya.cardmaxxing.theme.CcTheme
import dev.thecodepapaya.cardmaxxing.theme.LocalReduceMotion
import dev.thecodepapaya.cardmaxxing.ui.design.rememberHaptics
import kotlin.math.abs
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavDestination
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavDestination.Companion.hierarchy
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import dev.thecodepapaya.cardmaxxing.theme.Motion
import dev.thecodepapaya.cardmaxxing.theme.Sizes
import dev.thecodepapaya.cardmaxxing.theme.Spacing
import dev.thecodepapaya.cardmaxxing.ui.design.CcIcons
import dev.thecodepapaya.cardmaxxing.ui.design.Hairline
import dev.thecodepapaya.cardmaxxing.ui.design.ScreenScaffold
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
 * (Review: from Home and Settings), keeping the bar within Material 3's three to five destinations. They behave like
 * detail screens: the bar hides and they slide in on the shared X axis.
 */
enum class TopLevelDestination(
    val route: Any,
    val label: String,
    val icon: ImageVector,
    val summary: String,
    val inBottomBar: Boolean = true,
    val selectedIcon: ImageVector = icon,
) {
    HOME(HomeRoute, "Home", CcIcons.Home, "Benefits available, upcoming dues and balances.", selectedIcon = CcIcons.HomeSelected),
    BENEFITS(BenefitsRoute, "Benefits", CcIcons.Benefits, "Lounge visits, milestones and rewards available across your cards.", selectedIcon = CcIcons.BenefitsSelected),
    SPEND(SpendRoute, "Spend", CcIcons.Spend, "Spend by card, rail and category, built from your bank SMS.", selectedIcon = CcIcons.SpendSelected),
    CARDS(CardsRoute, "Cards", CcIcons.Cards, "Cards and accounts found in SMS, and the catalog products they map to.", selectedIcon = CcIcons.CardsSelected),
    REVIEW(ReviewRoute, "Review", CcIcons.Review, "Messages the app could not read on its own.", inBottomBar = false),
    SETTINGS(SettingsRoute, "Settings", CcIcons.Settings, "Sync, privacy and billing-cycle overrides.", selectedIcon = CcIcons.SettingsSelected),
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
        val nav = LocalShellNavigator.current
        ScreenScaffold(
            title = destination.label,
            subtitle = destination.summary,
            onBack = if (destination.inBottomBar) null else nav.back,
            modifier = modifier,
        ) {}
    }
}

private val barDestinations = TopLevelDestination.entries.filter { it.inBottomBar }

private fun NavDestination?.isBarDestination(): Boolean =
    this != null && barDestinations.any { d -> hierarchy.any { it.hasRoute(d.route::class) } }

private fun NavBackStackEntry.isBarDestination(): Boolean = destination.isBarDestination()

private fun NavHostController.openTab(dest: TopLevelDestination) {
    navigate(dest.route) {
        popUpTo(graph.findStartDestination().id) { saveState = true }
        launchSingleTop = true
        restoreState = true
    }
}

// ----- Transitions (ui-design.md section 7) --------------------------------------------------------------------------
// Between bar destinations: fade-through (the old screen fades out fast; the new one fades in and settles from 97%
// scale after it, while its sections rise in through the scaffold's staggered entrance).
// Into and out of detail screens: shared X axis (a short slide plus fade, the leaving screen recedes slightly).
// Navigation Compose drives the pop transitions from the predictive back gesture, so the same specs serve predictive
// back: dragging back shrinks the detail screen towards 94% while the screen below slides in from the left.

private fun fadeThroughIn(): EnterTransition =
    fadeIn(Motion.enter(Motion.MEDIUM, delay = 80)) + scaleIn(Motion.enter(Motion.LONG, delay = 80), initialScale = 0.97f)

private fun fadeThroughOut(): ExitTransition = fadeOut(Motion.exit(100))

private fun axisIn(forward: Boolean): EnterTransition =
    slideInHorizontally(Motion.enter(Motion.LONG)) { w -> (if (forward) 1 else -1) * w / 8 } + fadeIn(Motion.enter(Motion.MEDIUM, delay = 50))

private fun axisOut(forward: Boolean): ExitTransition =
    slideOutHorizontally(Motion.exit(Motion.LONG)) { w -> (if (forward) -1 else 1) * w / 8 } + fadeOut(Motion.exit(120))

/** Leaving a detail screen (back button or predictive back): recede and slide right while fading. */
private fun detailPopOut(): ExitTransition =
    scaleOut(Motion.exit(Motion.MEDIUM), targetScale = 0.94f) + slideOutHorizontally(Motion.exit(Motion.MEDIUM)) { w -> w / 8 } + fadeOut(Motion.exit(Motion.MEDIUM))

private fun AnimatedContentTransitionScope<NavBackStackEntry>.betweenTabs(): Boolean =
    initialState.isBarDestination() && targetState.isBarDestination()

/**
 * Single-activity shell: edge-to-edge Scaffold with the app's navigation bar and one NavHost over
 * [TopLevelDestination] and card detail. Screens draw their own top bar through ScreenScaffold, which handles the
 * status bar; the bar's height and the gesture inset are consumed here so screens never pad for them twice.
 */
@Composable
fun AppShell(screens: ScreenProvider = DefaultScreens) {
    val navController = rememberNavController()
    val backStackEntry by navController.currentBackStackEntryAsState()
    val current = backStackEntry?.destination
    val navigator = remember(navController) {
        ShellNavigator(
            openTab = { dest -> if (dest.inBottomBar) navController.openTab(dest) else navController.navigate(dest.route) { launchSingleTop = true } },
            openCard = { id -> navController.navigate(CardDetailRoute(id)) },
            back = { navController.popBackStack() },
        )
    }
    // NavDestination is not stable; the bar only needs the selected tab, worked out once per destination change.
    val showBar = remember(current) { current == null || current.isBarDestination() }
    val selectedTab = remember(current) { current?.let { c -> barDestinations.firstOrNull { d -> c.hierarchy.any { it.hasRoute(d.route::class) } } } }
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        bottomBar = {
            AnimatedVisibility(
                visible = showBar,
                enter = slideInVertically(Motion.gentle()) { it } + fadeIn(Motion.enter()),
                exit = slideOutVertically(Motion.exit(Motion.MEDIUM)) { it } + fadeOut(Motion.exit()),
            ) {
                AppNavigationBar(selectedTab, onSelect = navController::openTab)
            }
        },
    ) { padding ->
        CompositionLocalProvider(LocalShellNavigator provides navigator) {
            NavHost(
                navController = navController,
                startDestination = HomeRoute,
                modifier = Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding),
                enterTransition = { if (betweenTabs()) fadeThroughIn() else axisIn(forward = true) },
                exitTransition = { if (betweenTabs()) fadeThroughOut() else axisOut(forward = true) },
                popEnterTransition = { if (betweenTabs()) fadeThroughIn() else axisIn(forward = false) },
                popExitTransition = { if (betweenTabs()) fadeThroughOut() else detailPopOut() },
            ) {
                composable<HomeRoute> { Screen { screens.Content(TopLevelDestination.HOME, Modifier) } }
                composable<BenefitsRoute> { Screen { screens.Content(TopLevelDestination.BENEFITS, Modifier) } }
                composable<SpendRoute> { Screen { screens.Content(TopLevelDestination.SPEND, Modifier) } }
                composable<CardsRoute> { Screen { screens.Content(TopLevelDestination.CARDS, Modifier) } }
                composable<ReviewRoute> { Screen { screens.Content(TopLevelDestination.REVIEW, Modifier) } }
                composable<SettingsRoute> { Screen { screens.Content(TopLevelDestination.SETTINGS, Modifier) } }
                composable<CardDetailRoute> { entry -> Screen { screens.CardDetail(entry.toRoute<CardDetailRoute>().instrumentId, Modifier) } }
            }
        }
    }
}

/** Opaque background per destination so cross-fading screens never show each other through. */
@Composable
private fun Screen(content: @Composable () -> Unit) {
    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) { content() }
}

/**
 * The app's navigation bar (ui-design.md "Navigation bar"): the canvas colour, 68dp plus the gesture inset, with a
 * 16dp fade above it where scrolled content dissolves (no hard line). The selected tab sits on a surface-3 pill that
 * slides to the new tab on a [Motion.snappy] spring and stretches a little with its speed; icon and label turn ink.
 * Changing tab gives a haptic tick. All of the movement is drawn: the bar never recomposes per frame.
 */
@Composable
fun AppNavigationBar(selected: TopLevelDestination?, onSelect: (TopLevelDestination) -> Unit, modifier: Modifier = Modifier) {
    val s = MaterialTheme.colorScheme
    val bg = s.background
    val pill = if (CcTheme.colors.isDark) s.surfaceContainerHigh else s.surfaceContainerHigh
    val reduce = LocalReduceMotion.current
    val haptics = rememberHaptics()
    val index = barDestinations.indexOf(selected)
    val position = remember { Animatable(index.coerceAtLeast(0).toFloat()) }
    val indicatorPath = remember { androidx.compose.ui.graphics.Path() }
    LaunchedEffect(index, reduce) {
        if (index < 0) return@LaunchedEffect
        if (reduce) position.snapTo(index.toFloat()) else position.animateTo(index.toFloat(), Motion.snappy())
    }
    Column(modifier.fillMaxWidth()) {
        Box(Modifier.fillMaxWidth().height(NavFade).background(Brush.verticalGradient(listOf(bg.copy(alpha = 0f), bg))))
        Row(
            Modifier
                .fillMaxWidth()
                .background(bg)
                .windowInsetsPadding(WindowInsets.navigationBars)
                .height(Sizes.navBar)
                .padding(horizontal = Spacing.sm)
                .drawBehind {
                    if (index < 0) return@drawBehind
                    val itemW = size.width / barDestinations.size
                    val stretch = 1f + (abs(position.velocity) * 0.06f).coerceAtMost(0.4f)
                    val w = IndicatorWidth.toPx() * stretch
                    val h = IndicatorHeight.toPx()
                    val cx = itemW * (position.value + 0.5f)
                    val top = IndicatorTop.toPx()
                    // The indicator leans like the brand bars (D80): a slanted block, not a pill.
                    val lean = h * SLANT
                    drawSlantBar(indicatorPath, pill, cx - w / 2 - lean / 2, cx + w / 2 - lean / 2, top, top + h, lean)
                }
                .selectableGroup(),
            verticalAlignment = Alignment.Top,
        ) {
            barDestinations.forEach { dest ->
                key(dest) {
                    NavItem(dest, dest == selected, onClick = { if (dest != selected) haptics.tick(); onSelect(dest) }, modifier = Modifier.weight(1f))
                }
            }
        }
    }
}

private val NavFade = 16.dp
private val IndicatorWidth = 60.dp
private val IndicatorHeight = 34.dp
private val IndicatorTop = 8.dp

@Composable
private fun NavItem(dest: TopLevelDestination, selected: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val s = MaterialTheme.colorScheme
    val reduce = LocalReduceMotion.current
    val spec: androidx.compose.animation.core.AnimationSpec<Color> = if (reduce) snap() else Motion.standard(Motion.SHORT)
    val tint = animateColorAsState(if (selected) s.onSurface else CcTheme.colors.inkFaint, spec, label = "navTint")
    Column(
        modifier
            .fillMaxHeight()
            .selectable(selected = selected, onClick = onClick, role = Role.Tab),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(Modifier.padding(top = IndicatorTop).height(IndicatorHeight), contentAlignment = Alignment.Center) {
            val painter = rememberVectorPainter(if (selected) dest.selectedIcon else dest.icon)
            // Tinted in the draw phase, so the colour fade does not recompose the item.
            Box(Modifier.size(Sizes.icon).drawBehind { with(painter) { draw(size, colorFilter = ColorFilter.tint(tint.value)) } })
        }
        Spacer(Modifier.height(Spacing.xs))
        BasicText(
            dest.label,
            style = MaterialTheme.typography.labelMedium.copy(fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium),
            color = { tint.value },
            maxLines = 1,
        )
    }
}
