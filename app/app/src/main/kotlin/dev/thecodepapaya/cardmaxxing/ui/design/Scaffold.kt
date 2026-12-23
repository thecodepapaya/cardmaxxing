package dev.thecodepapaya.cardmaxxing.ui.design

import dev.thecodepapaya.cardmaxxing.theme.Radii
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarData
import androidx.compose.animation.core.snap
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import dev.thecodepapaya.cardmaxxing.theme.LocalReduceMotion
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.traversalIndex
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.thecodepapaya.cardmaxxing.theme.Motion
import dev.thecodepapaya.cardmaxxing.theme.Sizes
import dev.thecodepapaya.cardmaxxing.theme.Spacing

/**
 * The frame of every screen (ui-design.md "Screen scaffold"). Edge to edge on the canvas: the list scrolls under a
 * pinned top bar that covers the status bar and dissolves content into the canvas through a short fade, so nothing is
 * cut by a hard edge. The screen title is the first list item in large display type; once it scrolls away the same
 * title fades into the top bar. Detail screens pass [onBack] and get a back button.
 *
 * Put the screen's content in [content] as LazyColumn items with stable keys. Loading, empty and error states are
 * items too (the loading one keyed `"loading"`), so the title stays put while state changes.
 *
 * Motion comes with it: every item whose root modifier has `Modifier.animateItem()` rises and fades in, staggered,
 * once when the screen first draws and once more when the `"loading"` item gives way to content (the skeleton fades
 * out underneath, so it reads as a cross-fade). Items scrolled into view later just appear.
 */
@Composable
fun ScreenScaffold(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    onBack: (() -> Unit)? = null,
    actions: @Composable RowScope.() -> Unit = {},
    listState: LazyListState = rememberLazyListState(),
    snackbarHostState: SnackbarHostState? = null,
    bottomBar: (@Composable () -> Unit)? = null,
    eyebrow: (@Composable () -> Unit)? = null,
    content: LazyListScope.() -> Unit,
) {
    val statusTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val navBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val thresholdPx = with(LocalDensity.current) { 36.dp.roundToPx() }
    val scrolled by remember(listState) { derivedStateOf { listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 0 } }
    val titleHidden by remember(listState) {
        derivedStateOf { listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > thresholdPx }
    }
    val bg = MaterialTheme.colorScheme.background
    val reduce = LocalReduceMotion.current
    val entrance = remember(reduce) { EntranceState(enabled = !reduce) }
    val fold = remember { ListFold() }
    // Root (tab) screens have no back row: the large title sits just under the status bar, and the bar only takes
    // form (canvas fill, collapsed title) once the title has scrolled away. Detail screens keep the 56dp back row.
    val root = onBack == null

    CompositionLocalProvider(LocalEntrance provides entrance, LocalListFold provides fold) {
        Box(modifier.fillMaxSize().background(bg)) {
            Column(Modifier.fillMaxSize()) {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.weight(1f).fillMaxWidth().semantics { traversalIndex = 1f },
                    contentPadding = PaddingValues(top = statusTop + if (root) RootTitleTop else Sizes.topBar, bottom = (if (bottomBar == null) navBottom else 0.dp) + Spacing.xxxl),
                ) {
                    item(key = "screen-title", contentType = "screen-title") {
                        Column(Modifier.entrance(entrance)) {
                            // An optional line above the title: the brand mark on the first onboarding page.
                            eyebrow?.let { Box(Modifier.padding(start = Spacing.gutter, end = Spacing.gutter, top = Spacing.sm)) { it() } }
                            LargeTitle(title, subtitle)
                        }
                    }
                    val scope = EntranceListScope(this, entrance, fold)
                    scope.content()
                    if (entrance.hadLoading && !scope.sawLoading) entrance.reopen()
                    entrance.hadLoading = scope.sawLoading
                }
                if (bottomBar != null) {
                    Column(Modifier.fillMaxWidth().background(bg).windowInsetsPadding(WindowInsets.navigationBars)) {
                        // Read in the draw phase, so reaching the end of the list does not recompose the scaffold.
                        Hairline(Modifier.graphicsLayer { alpha = if (listState.canScrollForward) 1f else 0f })
                        Box(Modifier.fillMaxWidth().padding(horizontal = Spacing.gutter, vertical = Spacing.md)) { bottomBar() }
                    }
                }
            }
            TopBar(
                title = title,
                titleVisible = titleHidden,
                dividerVisible = scrolled,
                onBack = onBack,
                floating = root,
                actions = actions,
                modifier = Modifier.semantics { traversalIndex = 0f },
            )
            if (snackbarHostState != null) {
                SnackbarHost(
                    snackbarHostState,
                    Modifier.align(Alignment.BottomCenter).windowInsetsPadding(WindowInsets.navigationBars).padding(bottom = if (bottomBar != null) 80.dp else 0.dp),
                ) { data -> CcSnackbar(data) }
            }
        }
    }
}

/**
 * The snackbar (ui-design.md "Snackbar"): surface 4 with the light-catching edge, 16dp corners, ink text and an
 * accent action. The host slides and fades it in.
 */
@Composable
fun CcSnackbar(data: SnackbarData, modifier: Modifier = Modifier) {
    Snackbar(
        data,
        modifier = modifier.padding(horizontal = Spacing.gutter, vertical = Spacing.md)
            .raisedSurface(shape = SnackbarShape, color = MaterialTheme.colorScheme.surfaceContainerHighest),
        shape = SnackbarShape,
        containerColor = Color.Transparent,
        contentColor = MaterialTheme.colorScheme.onSurface,
        actionColor = MaterialTheme.colorScheme.primary,
    )
}

private val SnackbarShape = RoundedCornerShape(Radii.md)

/**
 * The pinned bar: status-bar inset, back button, collapsed title, actions. Content scrolls under it: the bar is the
 * canvas colour and ends in a 16dp fade to transparent once something has scrolled under, so rows dissolve instead of
 * being cut. The collapsed title rises and fades in when the large title leaves.
 *
 * [floating] (root screens, no back button): the status-bar strip stays canvas, but the 56dp row is transparent until
 * the collapsed title shows, because the large title sits under it at rest; until then content dissolves through a
 * fade right under the status bar. All of it is drawn in the draw phase from the two animated alphas.
 */
@Composable
fun TopBar(
    title: String,
    modifier: Modifier = Modifier,
    titleVisible: Boolean = true,
    dividerVisible: Boolean = false,
    onBack: (() -> Unit)? = null,
    floating: Boolean = false,
    actions: @Composable RowScope.() -> Unit = {},
) {
    val reduce = LocalReduceMotion.current
    val titleAlpha by animateFloatAsState(if (titleVisible) 1f else 0f, if (reduce) snap() else Motion.standard(Motion.MEDIUM), label = "barTitle")
    val fadeAlpha by animateFloatAsState(if (dividerVisible) 1f else 0f, if (reduce) snap() else Motion.standard(Motion.MEDIUM), label = "barFade")
    val bg = MaterialTheme.colorScheme.background
    Column(modifier.fillMaxWidth()) {
        Column(Modifier.fillMaxWidth().background(bg).windowInsetsPadding(WindowInsets.statusBars)) {}
        Row(
            Modifier
                .fillMaxWidth()
                .drawBehind {
                    if (!floating) {
                        drawRect(bg)
                    } else {
                        val solid = titleAlpha
                        if (solid > 0f) drawRect(bg.copy(alpha = solid))
                        // While the large title scrolls up under the status bar, it dissolves instead of being cut.
                        val dissolve = fadeAlpha * (1f - solid)
                        if (dissolve > 0f) {
                            drawRect(Brush.verticalGradient(listOf(bg.copy(alpha = dissolve), bg.copy(alpha = 0f)), endY = ScrollFade.toPx()))
                        }
                    }
                }
                .height(Sizes.topBar)
                .padding(horizontal = Spacing.xs),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (onBack != null) IconAction(CcIcons.Back, "Back", onBack) else Spacer(Modifier.width(Spacing.gutter - Spacing.xs))
            Text(
                title,
                Modifier.weight(1f).graphicsLayer { alpha = titleAlpha; translationY = (1f - titleAlpha) * 10.dp.toPx() }
                    .padding(horizontal = if (onBack != null) Spacing.xs else 0.dp),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onBackground,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Row(verticalAlignment = Alignment.CenterVertically, content = actions)
        }
        // The animated alphas are read in the draw phase: the bar does not recompose on every frame of the fade.
        Box(
            Modifier.fillMaxWidth().height(ScrollFade).drawBehind {
                val a = if (floating) fadeAlpha * titleAlpha else fadeAlpha
                if (a > 0f) drawRect(Brush.verticalGradient(listOf(bg.copy(alpha = a), bg.copy(alpha = 0f))))
            },
        )
    }
}

/** Space between the status bar and the large title's box on a root screen (the title adds 8dp above its text). */
internal val RootTitleTop = Spacing.lg

/** Height of the fade under the top bar (and above the navigation bar) where scrolled content dissolves. */
internal val ScrollFade = 16.dp

/** Large screen title at the top of the list: 32sp display bold, tight tracking, optional one-line subtitle. */
@Composable
fun LargeTitle(title: String, subtitle: String? = null, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxWidth().padding(start = Spacing.gutter, end = Spacing.gutter, top = Spacing.sm, bottom = Spacing.lg)) {
        Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineLarge, color = MaterialTheme.colorScheme.onBackground)
        subtitle?.let {
            Spacer(Modifier.height(Spacing.xs))
            Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

// ----- LazyListScope helpers: the shapes every screen repeats -------------------------------------------------------

/** Section header as a list item. Key it by the section so animations and scroll position stay stable. */
fun LazyListScope.sectionHeader(key: String, title: String, actionLabel: String? = null, onAction: (() -> Unit)? = null) {
    item(key = "header-$key", contentType = "section-header") {
        SectionTitle(title, Modifier.animateItem(), actionLabel, onAction)
    }
}

/** Vertical gap between items (default: between cards of one section). */
fun LazyListScope.gap(key: String, height: androidx.compose.ui.unit.Dp = Spacing.md) {
    item(key = "gap-$key", contentType = "gap") { Spacer(Modifier.height(height)) }
}

/** The loading state of a scaffolded screen. Fades out when content replaces it. */
fun LazyListScope.loadingItem(rows: Int = 4, hero: Boolean = true) {
    item(key = "loading", contentType = "loading") { ScreenSkeleton(Modifier.animateItem(), rows = rows, hero = hero) }
}
