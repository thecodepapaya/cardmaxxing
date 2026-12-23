package dev.thecodepapaya.cardmaxxing.ui.design

import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.spring
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.IntOffset
import dev.thecodepapaya.cardmaxxing.theme.Motion

/** How long a leaving item takes to fade out in [reflowItem]: gone before the survivors slide over its place. */
private const val REFLOW_EXIT_MS = 90

/** When an arriving item starts to fade in, in [reflowItem]: after leavers are gone and survivors are moving. */
private const val REFLOW_ENTER_DELAY_MS = 70

/**
 * `animateItem()` choreographed for lists whose content is re-filtered in place (ui-design.md section 7.2, "List
 * reflow"): leaving items fade out fast ([Motion.exit], 90ms) so nothing overlaps while the items that stay slide
 * to their new places on the [Motion.gentle] spring, and arriving items fade in after a short delay on the
 * emphasized-decelerate curve. Use it instead of a bare `Modifier.animateItem()` on items of a list that a filter or
 * a switch rearranges; inside [ScreenScaffold] it keeps the staggered entrance.
 */
fun LazyItemScope.reflowItem(): Modifier = Modifier.animateItem(
    fadeInSpec = Motion.enter(Motion.MEDIUM, delay = REFLOW_ENTER_DELAY_MS),
    placementSpec = spring(
        dampingRatio = 0.92f,
        stiffness = 320f, // Motion.gentle()
        visibilityThreshold = IntOffset.VisibilityThreshold,
    ),
    fadeOutSpec = Motion.exit(REFLOW_EXIT_MS),
)
