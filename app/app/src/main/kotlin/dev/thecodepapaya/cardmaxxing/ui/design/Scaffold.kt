package dev.thecodepapaya.cardmaxxing.ui.design

import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.SnackbarDuration
import dev.thecodepapaya.cardmaxxing.shell.LocalTabReselects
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
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.exclude
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.onConsumedWindowInsetsChanged
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarData
import androidx.compose.animation.core.snap
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.graphics.Brush
import dev.thecodepapaya.cardmaxxing.theme.LocalReduceMotion
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.snapshots.Snapshot
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import androidx.compose.runtime.staticCompositionLocalOf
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
 * The back action a [ScreenScaffold] uses when its screen passes none. Null (no back button) on the tabs; navigation
 * provides it around a screen that is opened from another one, so the screen itself need not know how it was reached.
 */
val LocalScreenBack = staticCompositionLocalOf<(() -> Unit)?> { null }

/**
 * The frame of every screen (ui-design.md "Screen scaffold"). Edge to edge on the canvas: the list scrolls under a
 * pinned top bar that covers the status bar and dissolves content into the canvas through a short fade, so nothing is
 * cut by a hard edge. The screen title is the first list item in large display type; once it scrolls away the same
 * title fades into the top bar. Detail screens pass [onBack] and get a back button.
 *
 * Put the screen's content in [content] as LazyColumn items with stable keys. Loading, empty and error states are
 * items too (the loading one keyed `"loading"`), so the title stays put while state changes. While the title is not
 * known yet pass `""` for no title row at all, or `" "` to keep its space; neither is a heading for TalkBack.
 *
 * Motion comes with it: every item whose root modifier has `Modifier.animateItem()` rises and fades in, staggered,
 * once when the screen first draws and once more when the `"loading"` item gives way to content (the skeleton fades
 * out underneath, so it reads as a cross-fade). Items scrolled into view later just appear, and so does the whole
 * screen when the user comes back to it (another tab, Back, a rotation): the entrance is for the first visit only.
 *
 * Insets: the canvas fills the window; content stays clear of the system bars, a display cutout, a side navigation
 * bar and the keyboard. Whatever a parent already consumed (the shell's navigation bar) is not added again.
 */
@Composable
fun ScreenScaffold(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    onBack: (() -> Unit)? = LocalScreenBack.current,
    actions: @Composable RowScope.() -> Unit = {},
    listState: LazyListState = rememberLazyListState(),
    snackbarHostState: SnackbarHostState? = null,
    bottomBar: (@Composable () -> Unit)? = null,
    eyebrow: (@Composable () -> Unit)? = null,
    content: LazyListScope.() -> Unit,
) {
    val density = LocalDensity.current
    // What is left of the safe area after the insets the parents (and the keyboard padding below) already consumed.
    val safe = WindowInsets.safeDrawing
    val remaining = remember(safe) { mutableStateOf(safe) }
    RestoreAfterLoading(listState)
    // The bar's title takes over when the large one has scrolled out from under it, however many lines that one has.
    val hasEyebrow = eyebrow != null
    var eyebrowPx by remember { mutableIntStateOf(0) }
    var titlePx by remember { mutableIntStateOf(with(density) { 36.dp.roundToPx() }) }
    val scrolled by remember(listState) { derivedStateOf { listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 0 } }
    val titleHidden by remember(listState, hasEyebrow) {
        derivedStateOf { listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > titlePx + if (hasEyebrow) eyebrowPx else 0 }
    }
    val bg = MaterialTheme.colorScheme.background
    val reduce = LocalReduceMotion.current
    // Saved with the screen, so coming back does not play the entrance and the count-ups again.
    var visited by rememberSaveable { mutableStateOf(false) }
    val returning = remember { Snapshot.withoutReadObservation { visited } }
    val entrance = remember(reduce) { EntranceState(enabled = !reduce, open = !returning) }
    LaunchedEffect(Unit) { visited = true }
    val fold = remember { ListFold() }
    // Tapping the tab the user is already on goes back to the top.
    val reselects = LocalTabReselects.current
    LaunchedEffect(reselects, listState, reduce) {
        // Each in its own coroutine: a touch that interrupts the scroll cancels only that one, not the listening.
        reselects?.collect { launch { if (reduce) listState.scrollToItem(0) else listState.animateScrollToItem(0) } }
    }
    // Root (tab) screens have no back row: the large title sits just under the status bar, and the bar only takes
    // form (canvas fill, collapsed title) once the title has scrolled away. Detail screens keep the 56dp back row.
    val root = onBack == null
    val listPadding = remember(density, remaining, root, bottomBar == null) {
        ScaffoldPadding(density, remaining, top = if (root) RootTitleTop else Sizes.topBar, bottom = Spacing.xxxl, bottomInset = bottomBar == null)
    }

    CompositionLocalProvider(LocalEntrance provides entrance, LocalListFold provides fold) {
        Box(
            modifier
                .fillMaxSize()
                .background(bg)
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
                .imePadding()
                .onConsumedWindowInsetsChanged { remaining.value = safe.exclude(it) },
        ) {
            Column(Modifier.fillMaxSize()) {
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxSize().semantics { traversalIndex = 1f },
                        contentPadding = listPadding,
                    ) {
                        item(key = "screen-title", contentType = "screen-title") {
                            Column(Modifier.entrance(entrance)) {
                                // An optional line above the title: the brand mark on the first onboarding page.
                                eyebrow?.let {
                                    Box(Modifier.onSizeChanged { size -> eyebrowPx = size.height }.padding(start = Spacing.gutter, end = Spacing.gutter, top = Spacing.sm)) { it() }
                                }
                                if (title.isNotEmpty()) LargeTitle(title, subtitle, onTitleHeight = { titlePx = it })
                            }
                        }
                        val scope = EntranceListScope(this, entrance, fold)
                        scope.content()
                        if (entrance.hadLoading && !scope.sawLoading && !returning) entrance.reopen()
                        entrance.hadLoading = scope.sawLoading
                    }
                    // In the list's box, so it always sits above a bottom bar of any height, and above the keyboard.
                    if (snackbarHostState != null) {
                        SnackbarHost(
                            snackbarHostState,
                            Modifier.align(Alignment.BottomCenter)
                                .then(if (bottomBar == null) Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom)) else Modifier)
                                // A tab runs on under the fade above the shell's bar; the snackbar stays clear of it.
                                .padding(bottom = if (reselects != null) ScrollFade else 0.dp),
                        ) { data -> CcSnackbar(data) }
                    }
                }
                if (bottomBar != null) {
                    Column(Modifier.fillMaxWidth().background(bg).windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom))) {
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
        }
    }
}

/**
 * Puts the list back where it was when a restored screen (after process death) first shows only its skeleton: with so
 * few items the list clamps the saved position, so it is applied again once the `"loading"` item has given way to
 * content. Does nothing if the user scrolls first, or if the content was there from the first frame.
 */
@Composable
private fun RestoreAfterLoading(listState: LazyListState) {
    // Read before the first measure, which is what clamps it.
    val saved = remember(listState) {
        Snapshot.withoutReadObservation { listState.firstVisibleItemIndex to listState.firstVisibleItemScrollOffset }
    }
    LaunchedEffect(listState) {
        val (index, offset) = saved
        if (index == 0 && offset == 0) return@LaunchedEffect
        fun loading() = listState.layoutInfo.visibleItemsInfo.any { it.key == "loading" }
        snapshotFlow { listState.layoutInfo.totalItemsCount }.first { it > 0 }
        if (!loading()) return@LaunchedEffect
        snapshotFlow { listState.isScrollInProgress || !loading() }.first { it }
        if (!listState.isScrollInProgress) {
            listState.scrollToItem(index.coerceAtMost((listState.layoutInfo.totalItemsCount - 1).coerceAtLeast(0)), offset)
        }
    }
}

/**
 * The list's padding: the remaining safe-area insets plus the scaffold's own spacing. Insets are read when the list
 * measures, so a change (a rotation, the shell's bar appearing) moves the content in the same frame.
 */
private class ScaffoldPadding(
    private val density: Density,
    private val insets: State<WindowInsets>,
    private val top: Dp,
    private val bottom: Dp,
    private val bottomInset: Boolean,
) : PaddingValues {
    override fun calculateLeftPadding(layoutDirection: LayoutDirection): Dp = 0.dp
    override fun calculateRightPadding(layoutDirection: LayoutDirection): Dp = 0.dp
    override fun calculateTopPadding(): Dp = with(density) { insets.value.getTop(this).toDp() } + top
    override fun calculateBottomPadding(): Dp = (if (bottomInset) with(density) { insets.value.getBottom(this).toDp() } else 0.dp) + bottom
}

/**
 * The snackbar (ui-design.md "Snackbar"): surface 4 with the light-catching edge, 8dp corners, ink text and an
 * accent action. The host slides and fades it in.
 */
@Composable
fun CcSnackbar(data: SnackbarData, modifier: Modifier = Modifier) {
    val action = data.visuals.actionLabel
    val dismissible = data.visuals.withDismissAction
    // Drawn here rather than with Material's Snackbar, which adds a second margin inside ours and a ripple button.
    Row(
        modifier
            .padding(horizontal = Spacing.gutter, vertical = Spacing.md)
            .widthIn(max = SnackbarMaxWidth)
            .fillMaxWidth()
            .raisedSurface(shape = SnackbarShape, color = MaterialTheme.colorScheme.surfaceContainerHighest)
            .heightIn(min = Sizes.touch)
            .padding(start = Spacing.lg, end = if (action != null || dismissible) Spacing.xs else Spacing.lg),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            data.visuals.message,
            Modifier.weight(1f).padding(vertical = Spacing.md),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
        )
        if (action != null) TextAction(action, onClick = { data.performAction() })
        if (dismissible) IconAction(CcIcons.Close, "Dismiss", onClick = { data.dismiss() })
    }
}

/** Shows [message], with "Undo" when it can be taken back; true when the user asked for that. */
suspend fun SnackbarHostState.showUsed(message: String, canUndo: Boolean): Boolean =
    showSnackbar(message, if (canUndo) "Undo" else null, duration = if (canUndo) SnackbarDuration.Long else SnackbarDuration.Short) == SnackbarResult.ActionPerformed

private val SnackbarMaxWidth = 560.dp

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
        Column(Modifier.fillMaxWidth().background(bg).windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top))) {}
        Row(
            Modifier
                .fillMaxWidth()
                .drawWithCache {
                    val fade = Brush.verticalGradient(listOf(bg, bg.copy(alpha = 0f)), endY = ScrollFade.toPx())
                    onDrawBehind {
                        if (!floating) {
                            drawRect(bg)
                        } else {
                            val solid = titleAlpha
                            if (solid > 0f) drawRect(bg, alpha = solid)
                            // While the large title scrolls up under the status bar, it dissolves instead of being cut.
                            val dissolve = fadeAlpha * (1f - solid)
                            if (dissolve > 0f) drawRect(fade, alpha = dissolve)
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
                // Until it shows, the large title is the one TalkBack reads; the same words must not be read twice.
                Modifier.weight(1f).then(if (titleVisible && title.isNotBlank()) Modifier.semantics { heading() } else Modifier.clearAndSetSemantics {}).graphicsLayer { alpha = titleAlpha; translationY = (1f - titleAlpha) * 10.dp.toPx() }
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
            Modifier.fillMaxWidth().height(ScrollFade).drawWithCache {
                val fade = Brush.verticalGradient(listOf(bg, bg.copy(alpha = 0f)))
                onDrawBehind {
                    val a = if (floating) fadeAlpha * titleAlpha else fadeAlpha
                    if (a > 0f) drawRect(fade, alpha = a)
                }
            },
        )
    }
}

/** Space between the status bar and the large title's box on a root screen (the title adds 8dp above its text). */
internal val RootTitleTop = Spacing.lg

/** Height of the fade under the top bar (and above the navigation bar) where scrolled content dissolves. */
internal val ScrollFade = 16.dp

/**
 * Large screen title at the top of the list: 32sp display bold, tight tracking, optional subtitle. Long titles wrap.
 * [onTitleHeight] hears the height of the title's text in px, which is how far it scrolls before it is gone.
 */
@Composable
fun LargeTitle(title: String, subtitle: String? = null, modifier: Modifier = Modifier, onTitleHeight: ((Int) -> Unit)? = null) {
    Column(modifier.fillMaxWidth().padding(start = Spacing.gutter, end = Spacing.gutter, top = Spacing.sm, bottom = Spacing.lg)) {
        Text(title, (if (title.isBlank()) Modifier.clearAndSetSemantics {} else Modifier.semantics { heading() }).onSizeChanged { onTitleHeight?.invoke(it.height) }, style = MaterialTheme.typography.headlineLarge, color = MaterialTheme.colorScheme.onBackground)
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
