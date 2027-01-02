package dev.thecodepapaya.cardmaxxing.shell

import dev.thecodepapaya.cardmaxxing.ui.design.SLANT
import dev.thecodepapaya.cardmaxxing.ui.design.drawSlantBar
import dev.thecodepapaya.cardmaxxing.ui.design.sharedAxisIn
import dev.thecodepapaya.cardmaxxing.ui.design.sharedAxisOut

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
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import dev.thecodepapaya.cardmaxxing.theme.CcTheme
import dev.thecodepapaya.cardmaxxing.theme.LocalReduceMotion
import kotlin.math.abs
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.GenericShape
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.indication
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
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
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
import dev.thecodepapaya.cardmaxxing.theme.ccPressIndication
import dev.thecodepapaya.cardmaxxing.theme.Sizes
import dev.thecodepapaya.cardmaxxing.theme.Spacing
import dev.thecodepapaya.cardmaxxing.ui.design.CcIcons
import dev.thecodepapaya.cardmaxxing.ui.design.ScreenScaffold
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.filter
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

/** Everything that happened on one card or account, opened from its detail. */
@Serializable data class CardActivityRoute(val instrumentId: String)

/**
 * The top-level destinations, the tabs first in display order: Home, Spend, Benefits, Cards. Those with [inBottomBar]
 * false are opened from other screens (Settings from the icon in Home's top bar, Review from Settings). They behave
 * like detail screens: the bar hides and they slide in on the shared X axis.
 */
enum class TopLevelDestination(
    val route: Any,
    val label: String,
    val icon: ImageVector,
    val summary: String,
    val inBottomBar: Boolean = true,
    val selectedIcon: ImageVector = icon,
) {
    HOME(HomeRoute, "Home", CcIcons.Home, "What you've spent, what's due and what your cards give you.", selectedIcon = CcIcons.HomeSelected),
    SPEND(SpendRoute, "Spend", CcIcons.Spend, "How much you spent and where it went.", selectedIcon = CcIcons.SpendSelected),
    BENEFITS(BenefitsRoute, "Benefits", CcIcons.Benefits, "What your cards give you.", selectedIcon = CcIcons.BenefitsSelected),
    CARDS(CardsRoute, "Cards", CcIcons.Cards, "Your cards and bank accounts.", selectedIcon = CcIcons.CardsSelected),
    REVIEW(ReviewRoute, "Messages we couldn't read", CcIcons.Review, "Have a look and decide what to do with each one.", inBottomBar = false),
    SETTINGS(SettingsRoute, "Settings", CcIcons.Settings, "Your choices for this app.", inBottomBar = false, selectedIcon = CcIcons.SettingsSelected),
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

    /** All activity of one card or account; no-op until the screens package provides it. */
    @Composable
    fun CardActivity(instrumentId: String, modifier: Modifier) {}
}

/**
 * Navigation actions the screens may trigger, provided by [AppShell] through [LocalShellNavigator]. [openTab] returns to
 * a tab as the user left it; [openTabRoot] always shows the tab's own screen (a tapped notification). [cardMoved]
 * tells the shell that the card with the first id became one with the card with the second: every card page opened for the
 * first, on this tab or saved with another, comes back on the card that was kept, also after the app was closed in the
 * background.
 */
class ShellNavigator(
    val openTab: (TopLevelDestination) -> Unit,
    val openCard: (String) -> Unit,
    val back: () -> Unit,
    val openTabRoot: (TopLevelDestination) -> Unit = openTab,
    val cardMoved: (from: String, to: String) -> Unit = { _, _ -> },
    /** All activity of a card, over its page. */
    val openActivity: (String) -> Unit = {},
)

/**
 * Cards that became one with another ([ShellNavigator.cardMoved]): the id that is gone to the id that was kept. A card
 * can move more than once, so [shown] follows it to the end. Saved with the shell, for the back stacks of all tabs.
 */
internal class CardMoves(moves: Map<String, String> = emptyMap()) {
    private val to = LinkedHashMap(moves)

    fun moved(from: String, kept: String) {
        if (from.isBlank() || kept.isBlank() || from == kept) return
        // The card that was kept is there: an older move away from it no longer holds, and would make a circle.
        to.remove(kept)
        to[from] = kept
    }

    /** [id] was opened from a list of the cards there are now, so it has not moved. */
    fun opened(id: String) {
        to.remove(id)
    }

    /** The card a page opened for [id] shows. */
    fun shown(id: String): String {
        var at = id
        // Bounded, so not even a circle could hang the screen.
        repeat(to.size) { at = to[at] ?: return at }
        return at
    }

    companion object {
        val Saver: Saver<CardMoves, Any> = listSaver(
            save = { m -> m.to.flatMap { listOf(it.key, it.value) } },
            restore = { saved -> CardMoves(saved.chunked(2).associate { it[0] to it[1] }) },
        )
    }
}

val LocalShellNavigator = staticCompositionLocalOf { ShellNavigator({}, {}, {}) }

/**
 * Emits each time the user taps the bottom-bar tab they are already on; null outside a tab. `ScreenScaffold` collects it
 * to scroll its list back to the top:
 * `LaunchedEffect(reselects, listState) { reselects?.collect { listState.animateScrollToItem(0) } }`.
 */
val LocalTabReselects = staticCompositionLocalOf<Flow<TopLevelDestination>?> { null }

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

/** Goes to a tab as the user left it, or, with [atRoot], to the tab's own screen without what was open on top of it. */
private fun NavHostController.openTab(dest: TopLevelDestination, atRoot: Boolean = false) {
    navigate(dest.route) {
        popUpTo(graph.findStartDestination().id) { saveState = true }
        launchSingleTop = true
        restoreState = !atRoot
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

/** Leaving a detail screen (back button or predictive back): recede and slide right while fading. */
private fun detailPopOut(): ExitTransition =
    scaleOut(Motion.exit(Motion.MEDIUM), targetScale = 0.94f) + slideOutHorizontally(Motion.exit(Motion.MEDIUM)) { w -> w / 8 } + fadeOut(Motion.exit(Motion.MEDIUM))

private fun AnimatedContentTransitionScope<NavBackStackEntry>.betweenTabs(): Boolean =
    initialState.isBarDestination() && targetState.isBarDestination()

/**
 * Single-activity shell: edge-to-edge Scaffold with the app's navigation bar and one NavHost over
 * [TopLevelDestination] and card detail. Screens draw their own top bar through ScreenScaffold, which handles the
 * status bar; the bar's height and the gesture inset are consumed here so screens never pad for them twice. Only the
 * tabs make room for the bar, always the same amount: it slides over a detail screen without resizing any page.
 */
@Composable
fun AppShell(screens: ScreenProvider = DefaultScreens, movedCards: Flow<Map<String, String>> = emptyFlow()) {
    val navController = rememberNavController()
    val backStackEntry by navController.currentBackStackEntryAsState()
    val current = backStackEntry?.destination
    val moves = rememberSaveable(saver = CardMoves.Saver) { CardMoves() }
    // Merges no screen asked for, such as a message that showed two cards to be one.
    LaunchedEffect(moves, movedCards) { movedCards.collect { all -> all.forEach(moves::moved) } }
    val navigator = remember(navController, moves) {
        ShellNavigator(
            openTab = { dest -> if (dest.inBottomBar) navController.openTab(dest) else navController.navigate(dest.route) { launchSingleTop = true } },
            // Single top: a double tap on a card opens it once.
            openCard = { id ->
                moves.opened(id)
                navController.navigate(CardDetailRoute(id)) { launchSingleTop = true }
            },
            // Never past the first screen, or a double tap on Back would leave an empty app.
            back = { if (navController.previousBackStackEntry != null) navController.popBackStack() },
            openTabRoot = { dest -> if (dest.inBottomBar) navController.openTab(dest, atRoot = true) else navController.navigate(dest.route) { launchSingleTop = true } },
            // Read when a page is built, so the one on screen (which follows by itself) is not rebuilt now.
            cardMoved = moves::moved,
            openActivity = { id -> navController.navigate(CardActivityRoute(id)) { launchSingleTop = true } },
        )
    }
    // NavDestination is not stable; the bar only needs the selected tab, worked out once per destination change.
    val showBar = remember(current) { current == null || current.isBarDestination() }
    val selectedTab = remember(current) { current?.let { c -> barDestinations.firstOrNull { d -> c.hierarchy.any { it.hasRoute(d.route::class) } } } }
    val reselects = remember { MutableSharedFlow<TopLevelDestination>(extraBufferCapacity = 1) }
    val tabInset = remember { mutableStateOf(0.dp) }
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        bottomBar = {
            AnimatedVisibility(
                visible = showBar,
                enter = slideInVertically(Motion.gentle()) { it } + fadeIn(Motion.enter()),
                exit = slideOutVertically(Motion.exit(Motion.MEDIUM)) { it } + fadeOut(Motion.exit()),
            ) {
                AppNavigationBar(selectedTab, onSelect = { d -> if (d == selectedTab) reselects.tryEmit(d) else navController.openTab(d) })
            }
        },
    ) { padding ->
        // The bar's height without its fade, so content runs on under the fade and dissolves. It keeps its last value
        // while the bar is away: a tab sliding back in under a returning bar is laid out as it will stay.
        val barHeight = padding.calculateBottomPadding() - NavFade
        if (barHeight > 0.dp) tabInset.value = barHeight
        CompositionLocalProvider(LocalShellNavigator provides navigator) {
            NavHost(
                navController = navController,
                startDestination = HomeRoute,
                modifier = Modifier.fillMaxSize(),
                enterTransition = { if (betweenTabs()) fadeThroughIn() else sharedAxisIn(forward = true) },
                exitTransition = { if (betweenTabs()) fadeThroughOut() else sharedAxisOut(forward = true) },
                popEnterTransition = { if (betweenTabs()) fadeThroughIn() else sharedAxisIn(forward = false) },
                popExitTransition = { if (betweenTabs()) fadeThroughOut() else detailPopOut() },
            ) {
                composable<HomeRoute> { Tab(TopLevelDestination.HOME, tabInset, reselects, screens) }
                composable<BenefitsRoute> { Tab(TopLevelDestination.BENEFITS, tabInset, reselects, screens) }
                composable<SpendRoute> { Tab(TopLevelDestination.SPEND, tabInset, reselects, screens) }
                composable<CardsRoute> { Tab(TopLevelDestination.CARDS, tabInset, reselects, screens) }
                composable<ReviewRoute> { Screen { screens.Content(TopLevelDestination.REVIEW, Modifier) } }
                composable<SettingsRoute> { Screen { screens.Content(TopLevelDestination.SETTINGS, Modifier) } }
                composable<CardDetailRoute> { entry ->
                    // Read once each time the page is built: while it is open the screen follows a merged card by itself.
                    val id = remember(entry) { moves.shown(entry.toRoute<CardDetailRoute>().instrumentId) }
                    Screen { screens.CardDetail(id, Modifier) }
                }
                composable<CardActivityRoute> { entry ->
                    val id = remember(entry) { moves.shown(entry.toRoute<CardActivityRoute>().instrumentId) }
                    Screen { screens.CardActivity(id, Modifier) }
                }
            }
            // A tapped notification lands on its tab. After the NavHost, so the graph is set.
            LaunchTargetEffect(navigator)
        }
    }
}

/** A screen of the bottom bar: ends above the bar ([inset], read here so a change does not rebuild the graph). */
@Composable
private fun Tab(dest: TopLevelDestination, inset: State<Dp>, reselects: Flow<TopLevelDestination>, screens: ScreenProvider) {
    val padding = PaddingValues(bottom = inset.value)
    val own = remember(dest, reselects) { reselects.filter { it == dest } }
    Screen {
        Box(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding)) {
            CompositionLocalProvider(LocalTabReselects provides own) { screens.Content(dest, Modifier) }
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
 * 16dp fade above it where scrolled content dissolves (no hard line). The selected tab sits on a surface-3 slanted block that
 * slides to the new tab on a [Motion.snappy] spring and stretches a little with its speed; icon and label turn ink.
 * A press shows once: a tint in exactly that block's outline, never the whole cell. Nothing shrinks, because the
 * selected block under it stays put. No haptic: changing tab is navigation. [onSelect] also gets taps on the selected
 * tab. All of the movement is drawn: the bar never recomposes per frame.
 */
@Composable
fun AppNavigationBar(selected: TopLevelDestination?, onSelect: (TopLevelDestination) -> Unit, modifier: Modifier = Modifier) {
    val s = MaterialTheme.colorScheme
    val bg = s.background
    val pill = s.surfaceContainerHigh
    val reduce = LocalReduceMotion.current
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
                    NavItem(dest, dest == selected, onClick = { onSelect(dest) }, modifier = Modifier.weight(1f))
                }
            }
        }
    }
}

private val NavFade = 16.dp
private val IndicatorWidth = 60.dp
private val IndicatorHeight = 34.dp
private val IndicatorTop = 8.dp

/** The outline of the resting indicator block (its width plus its lean), so a press tints exactly where the block sits. */
private val IndicatorShape = GenericShape { size, _ ->
    val lean = size.height * SLANT
    moveTo(lean, 0f)
    lineTo(size.width, 0f)
    lineTo(size.width - lean, size.height)
    lineTo(0f, size.height)
    close()
}

private val IndicatorPress = ccPressIndication(IndicatorShape, sink = false)

/** The bar has a fixed height, so its labels grow with the system font size only up to this scale. */
private const val MAX_LABEL_SCALE = 1.3f

@Composable
private fun NavItem(dest: TopLevelDestination, selected: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val s = MaterialTheme.colorScheme
    val reduce = LocalReduceMotion.current
    val spec: androidx.compose.animation.core.AnimationSpec<Color> = if (reduce) snap() else Motion.standard(Motion.SHORT)
    val tint = animateColorAsState(if (selected) s.onSurface else CcTheme.colors.inkFaint, spec, label = "navTint")
    val source = remember { MutableInteractionSource() }
    Column(
        // The whole cell is the touch target, but it draws no press feedback of its own: only the block below does.
        modifier
            .fillMaxHeight()
            .selectable(selected = selected, interactionSource = source, indication = null, role = Role.Tab, onClick = onClick),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            Modifier
                .padding(top = IndicatorTop)
                .size(IndicatorWidth + IndicatorHeight * SLANT, IndicatorHeight)
                .clip(IndicatorShape)
                .indication(source, IndicatorPress),
            contentAlignment = Alignment.Center,
        ) {
            val painter = rememberVectorPainter(if (selected) dest.selectedIcon else dest.icon)
            // Tinted in the draw phase, so the colour fade does not recompose the item.
            Box(Modifier.size(Sizes.icon).drawBehind { with(painter) { draw(size, colorFilter = ColorFilter.tint(tint.value)) } })
        }
        Spacer(Modifier.height(Spacing.xs))
        val density = LocalDensity.current
        val labelDensity = if (density.fontScale > MAX_LABEL_SCALE) Density(density.density, MAX_LABEL_SCALE) else density
        CompositionLocalProvider(LocalDensity provides labelDensity) {
            BasicText(
                dest.label,
                style = MaterialTheme.typography.labelMedium.copy(fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium),
                color = { tint.value },
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
