package app.cccompare.android.ui.design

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
import app.cccompare.android.theme.Motion
import app.cccompare.android.theme.Sizes
import app.cccompare.android.theme.Spacing

/**
 * The frame of every screen (ui-design.md "Screen scaffold"). Edge to edge: the list scrolls under a pinned top bar
 * that covers the status bar. The screen title is the first list item in large type; once it scrolls away the same
 * title fades into the top bar and a hairline appears. Detail screens pass [onBack] and get a back button.
 *
 * Put the screen's content in [content] as LazyColumn items with stable keys. Loading, empty and error states are
 * items too, so the title stays put while state changes.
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
    content: LazyListScope.() -> Unit,
) {
    val statusTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val navBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val thresholdPx = with(LocalDensity.current) { 28.dp.roundToPx() }
    val scrolled by remember(listState) { derivedStateOf { listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 0 } }
    val titleHidden by remember(listState) {
        derivedStateOf { listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > thresholdPx }
    }
    val bg = MaterialTheme.colorScheme.background

    Box(modifier.fillMaxSize().background(bg)) {
        Column(Modifier.fillMaxSize()) {
            LazyColumn(
                state = listState,
                modifier = Modifier.weight(1f).fillMaxWidth().semantics { traversalIndex = 1f },
                contentPadding = PaddingValues(top = statusTop + Sizes.topBar, bottom = (if (bottomBar == null) navBottom else 0.dp) + Spacing.xxl),
            ) {
                item(key = "screen-title", contentType = "screen-title") { LargeTitle(title, subtitle) }
                content()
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
            actions = actions,
            modifier = Modifier.semantics { traversalIndex = 0f },
        )
        if (snackbarHostState != null) {
            SnackbarHost(
                snackbarHostState,
                Modifier.align(Alignment.BottomCenter).windowInsetsPadding(WindowInsets.navigationBars).padding(bottom = if (bottomBar != null) 80.dp else 0.dp),
            ) { data ->
                Snackbar(
                    data,
                    modifier = Modifier.padding(horizontal = Spacing.gutter, vertical = Spacing.md),
                    shape = androidx.compose.foundation.shape.RoundedCornerShape(14.dp),
                    containerColor = MaterialTheme.colorScheme.inverseSurface,
                    contentColor = MaterialTheme.colorScheme.inverseOnSurface,
                    actionColor = MaterialTheme.colorScheme.inversePrimary,
                )
            }
        }
    }
}

/** The pinned bar: status-bar inset, back button, collapsed title, actions, and a hairline once content scrolls. */
@Composable
fun TopBar(
    title: String,
    modifier: Modifier = Modifier,
    titleVisible: Boolean = true,
    dividerVisible: Boolean = false,
    onBack: (() -> Unit)? = null,
    actions: @Composable RowScope.() -> Unit = {},
) {
    val titleAlpha by animateFloatAsState(if (titleVisible) 1f else 0f, Motion.standard(Motion.MEDIUM), label = "barTitle")
    val dividerAlpha by animateFloatAsState(if (dividerVisible) 1f else 0f, Motion.standard(Motion.MEDIUM), label = "barDivider")
    Column(modifier.fillMaxWidth().background(MaterialTheme.colorScheme.background).windowInsetsPadding(WindowInsets.statusBars)) {
        Row(
            Modifier.fillMaxWidth().height(Sizes.topBar).padding(horizontal = Spacing.xs),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (onBack != null) IconAction(CcIcons.Back, "Back", onBack) else Spacer(Modifier.width(Spacing.gutter - Spacing.xs))
            Text(
                title,
                Modifier.weight(1f).graphicsLayer { alpha = titleAlpha; translationY = (1f - titleAlpha) * 8.dp.toPx() }
                    .padding(horizontal = if (onBack != null) Spacing.xs else 0.dp),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onBackground,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Row(verticalAlignment = Alignment.CenterVertically, content = actions)
        }
        // The animated alpha is read in the draw phase: the bar does not recompose on every frame of the fade.
        Hairline(Modifier.graphicsLayer { alpha = dividerAlpha })
    }
}

/** Large screen title at the top of the list: 28sp semibold, optional one-line subtitle. */
@Composable
fun LargeTitle(title: String, subtitle: String? = null, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxWidth().padding(start = Spacing.gutter, end = Spacing.gutter, top = Spacing.xs, bottom = Spacing.lg)) {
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

/** The loading state of a scaffolded screen. */
fun LazyListScope.loadingItem(rows: Int = 4, hero: Boolean = true) {
    item(key = "loading", contentType = "loading") { ScreenSkeleton(rows = rows, hero = hero) }
}
