package dev.thecodepapaya.cardmaxxing.ui.design

import androidx.compose.animation.core.tween
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.IntOffset
import dev.thecodepapaya.cardmaxxing.theme.Motion

/** How long a leaving item takes to fade out in [reflowItem]. */
private const val REFLOW_EXIT_MS = 90

/** How long the items that stay take to slide to their new places; they start once the leavers are gone. */
private const val REFLOW_MOVE_MS = 320

/** When an arriving item starts to fade in: once the survivors have mostly arrived, so it never fades in under one. */
private const val REFLOW_ENTER_DELAY_MS = REFLOW_EXIT_MS + 70

/**
 * `animateItem()` choreographed for lists whose content is re-filtered in place (ui-design.md section 7.2, "List
 * reflow"), strictly in turn so nothing ever overlaps: leaving items fade out fast ([Motion.exit], 90ms); then the
 * items that stay slide to their new places (320ms on the standard curve, from 90ms), passing only empty space; then
 * arriving items fade in on the emphasized-decelerate curve (from 160ms). Use it instead of a bare
 * `Modifier.animateItem()` on items of a list that a filter, a search or a switch rearranges (Spend, every picker
 * sheet); inside [ScreenScaffold] it keeps the staggered entrance.
 */
fun LazyItemScope.reflowItem(): Modifier = Modifier.animateItem(
    fadeInSpec = Motion.enter(Motion.MEDIUM, delay = REFLOW_ENTER_DELAY_MS),
    placementSpec = tween<IntOffset>(REFLOW_MOVE_MS, delayMillis = REFLOW_EXIT_MS, easing = Motion.Standard),
    fadeOutSpec = Motion.exit(REFLOW_EXIT_MS),
)
