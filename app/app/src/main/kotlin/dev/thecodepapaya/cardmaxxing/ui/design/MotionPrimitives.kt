package dev.thecodepapaya.cardmaxxing.ui.design

import android.annotation.SuppressLint

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.node.CompositionLocalConsumerModifierNode
import androidx.compose.ui.node.LayoutModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.currentValueOf
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import dev.thecodepapaya.cardmaxxing.theme.LocalReduceMotion
import dev.thecodepapaya.cardmaxxing.theme.Motion
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

// =====================================================================================================================
// Motion primitives (ui-design.md section 7). Every screen gets the entrance, press, count and progress motion from
// the design components; the primitives below are for the few places a screen composes its own surface.
// =====================================================================================================================

// ----- Haptics -------------------------------------------------------------------------------------------------------

/**
 * The one haptics helper (ui-design.md section 7, "Haptics"). Light and consistent: [tap] for primary actions and
 * navigation, [toggle] for switches and selections, [tick] for segment and chip changes, [confirm] when something the
 * user asked for succeeded, [reject] when it was refused. The system's touch-feedback setting still applies.
 */
@Stable
class CcHaptics internal constructor(private val feedback: HapticFeedback) {
    fun tap() = feedback.performHapticFeedback(HapticFeedbackType.ContextClick)
    fun toggle(on: Boolean) = feedback.performHapticFeedback(if (on) HapticFeedbackType.ToggleOn else HapticFeedbackType.ToggleOff)
    fun tick() = feedback.performHapticFeedback(HapticFeedbackType.SegmentTick)
    fun confirm() = feedback.performHapticFeedback(HapticFeedbackType.Confirm)
    fun reject() = feedback.performHapticFeedback(HapticFeedbackType.Reject)
}

@Composable
fun rememberHaptics(): CcHaptics {
    val feedback = LocalHapticFeedback.current
    return remember(feedback) { CcHaptics(feedback) }
}

// ----- Staggered entrance ---------------------------------------------------------------------------------------------

/**
 * Coordinates one burst of entrances (a screen's first frame, a sheet opening, loading turning into content). Items
 * that attach within [WINDOW_NS] of the first claim rise and fade in, each [Motion.STAGGER] ms after the previous one;
 * anything attached later (scrolled into view, recomposed) appears in place. So the entrance runs once per burst and
 * never on scroll. [ScreenScaffold] owns one per screen and reopens it when the list's `"loading"` item goes away.
 */
@Stable
class EntranceState(internal val enabled: Boolean = true) {
    private var windowStart = -1L
    private var claims = 0

    /** Whether a burst is running now: count-ups and progress fills start from zero only then. */
    fun isOpen(): Boolean = enabled && (windowStart < 0 || System.nanoTime() - windowStart < WINDOW_NS)

    /** The stagger slot of an attaching item, or -1 when it should appear without animation. */
    internal fun claim(): Int {
        if (!enabled) return -1
        val now = System.nanoTime()
        if (windowStart < 0) {
            windowStart = now
            claims = 0
        }
        if (now - windowStart >= WINDOW_NS) return -1
        return claims++
    }

    /** Starts a new burst: the next attaching items enter again. */
    fun reopen() {
        windowStart = -1L
    }

    internal var hadLoading = false

    private companion object {
        const val WINDOW_NS = 350_000_000L
    }
}

/** The entrance burst of the enclosing screen or sheet; null outside one (nothing animates). */
val LocalEntrance = staticCompositionLocalOf<EntranceState?> { null }

/**
 * Rises [Motion.ENTER_RISE_DP] and fades in when it first attaches during an open [EntranceState] burst, after
 * `slot × Motion.STAGGER` ms (slot = attach order, capped at [Motion.STAGGER_MAX]). Draw-phase only (a layer's alpha
 * and translation); no recomposition per frame. Items of a [ScreenScaffold] list get it through `animateItem()`;
 * use this directly on sections outside a lazy list.
 */
fun Modifier.entrance(state: EntranceState? = null): Modifier = this then EntranceElement(state)

private data class EntranceElement(val state: EntranceState?) : ModifierNodeElement<EntranceNode>() {
    override fun create() = EntranceNode(state)
    override fun update(node: EntranceNode) { node.explicit = state }
}

private class EntranceNode(var explicit: EntranceState?) : Modifier.Node(), LayoutModifierNode, CompositionLocalConsumerModifierNode {
    private val progress = Animatable(1f)

    // Read once on purpose: the decision to animate is made when the node attaches and must not change mid-flight.
    @SuppressLint("SuspiciousCompositionLocalModifierRead")
    override fun onAttach() {
        val state = explicit ?: currentValueOf(LocalEntrance) ?: return
        if (currentValueOf(LocalReduceMotion)) return
        val slot = state.claim()
        if (slot < 0) return
        coroutineScope.launch {
            progress.snapTo(0f)
            progress.animateTo(1f, tween(Motion.ENTER, delayMillis = minOf(slot, Motion.STAGGER_MAX) * Motion.STAGGER, easing = Motion.EmphasizedDecelerate))
        }
    }

    override fun MeasureScope.measure(measurable: Measurable, constraints: Constraints): MeasureResult {
        val placeable = measurable.measure(constraints)
        val rise = Motion.ENTER_RISE_DP.dp.toPx()
        return layout(placeable.width, placeable.height) {
            placeable.placeWithLayer(0, 0) {
                val p = progress.value
                alpha = p.coerceIn(0f, 1f)
                translationY = (1f - p) * rise
            }
        }
    }
}

/**
 * A [LazyListScope] that hands every item a [LazyItemScope] whose `Modifier.animateItem()` also carries the entrance,
 * so screens get the staggered entrance with no code of their own. It also notes whether the list had a `"loading"`
 * item, so the scaffold can reopen the burst when content replaces the skeleton.
 */
internal class EntranceListScope(private val delegate: LazyListScope, private val state: EntranceState) : LazyListScope {
    var sawLoading = false
        private set

    override fun item(key: Any?, contentType: Any?, content: @Composable LazyItemScope.() -> Unit) {
        if (key == "loading") sawLoading = true
        val entrance = state
        delegate.item(key, contentType) {
            val scope = remember(this) { EntranceItemScope(this, entrance) }
            scope.content()
        }
    }

    override fun items(count: Int, key: ((index: Int) -> Any)?, contentType: (index: Int) -> Any?, itemContent: @Composable LazyItemScope.(index: Int) -> Unit) {
        val entrance = state
        delegate.items(count, key, contentType) { i ->
            val scope = remember(this) { EntranceItemScope(this, entrance) }
            scope.itemContent(i)
        }
    }

    @ExperimentalFoundationApi
    override fun stickyHeader(key: Any?, contentType: Any?, content: @Composable LazyItemScope.(Int) -> Unit) {
        delegate.stickyHeader(key, contentType, content)
    }
}

private class EntranceItemScope(private val delegate: LazyItemScope, private val state: EntranceState) : LazyItemScope by delegate {
    override fun Modifier.animateItem(
        fadeInSpec: FiniteAnimationSpec<Float>?,
        placementSpec: FiniteAnimationSpec<IntOffset>?,
        fadeOutSpec: FiniteAnimationSpec<Float>?,
    ): Modifier = with(delegate) { this@animateItem.animateItem(fadeInSpec, placementSpec, fadeOutSpec) }.entrance(state)
}

// ----- Reveal, swap, pop ----------------------------------------------------------------------------------------------

/**
 * Expands or collapses content in place (an "advanced" section, an explanation under a row): height springs open
 * ([Motion.gentle]) while the content fades in after it; collapsing fades first, then closes faster. Size change is
 * the one layout animation the system allows; use it only for disclosure.
 */
@Composable
fun AnimatedReveal(visible: Boolean, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val reduce = LocalReduceMotion.current
    AnimatedVisibility(
        visible = visible,
        modifier = modifier,
        enter = if (reduce) EnterTransition.None else expandVertically(Motion.gentle(), expandFrom = Alignment.Top) + fadeIn(Motion.enter(Motion.MEDIUM, delay = 60)),
        exit = if (reduce) ExitTransition.None else fadeOut(Motion.exit()) + shrinkVertically(Motion.exit(Motion.MEDIUM), shrinkTowards = Alignment.Top),
    ) { content() }
}

/**
 * Swaps one piece of content for another in place (a status turning into a result, a skeleton block turning into a
 * figure outside a lazy list): the old fades out fast, the new fades in with a 2% scale-up after it. Never a pop.
 */
@Composable
fun <S> ContentSwap(targetState: S, modifier: Modifier = Modifier, label: String = "swap", content: @Composable (S) -> Unit) {
    val reduce = LocalReduceMotion.current
    AnimatedContent(
        targetState = targetState,
        modifier = modifier,
        transitionSpec = {
            if (reduce) ContentTransform(EnterTransition.None, ExitTransition.None)
            else (fadeIn(Motion.enter(Motion.MEDIUM, delay = 70)) + scaleIn(Motion.enter(Motion.MEDIUM, delay = 70), initialScale = 0.98f))
                .togetherWith(fadeOut(Motion.exit(90)))
        },
        label = label,
    ) { content(it) }
}

/**
 * Pops in once when it first attaches: scale 0.6 → 1 on a bouncy spring with a quick fade. For a glyph that marks a
 * state change (an empty-state tile, a success check). Draw-phase only.
 */
fun Modifier.popIn(): Modifier = this then PopInElement

private object PopInElement : ModifierNodeElement<PopInNode>() {
    override fun create() = PopInNode()
    override fun update(node: PopInNode) = Unit
    override fun hashCode(): Int = 7
    override fun equals(other: Any?): Boolean = other === this
}

private class PopInNode : Modifier.Node(), LayoutModifierNode, CompositionLocalConsumerModifierNode {
    private val scale = Animatable(1f)
    private val fade = Animatable(1f)

    // Read once on purpose: the decision to animate is made when the node attaches and must not change mid-flight.
    @SuppressLint("SuspiciousCompositionLocalModifierRead")
    override fun onAttach() {
        if (currentValueOf(LocalReduceMotion)) return
        val entrance = currentValueOf(LocalEntrance)
        if (entrance != null && !entrance.isOpen()) return
        coroutineScope.launch {
            scale.snapTo(0.6f)
            fade.snapTo(0f)
            launch { fade.animateTo(1f, tween(Motion.SHORT, delayMillis = 120)) }
            delay(120)
            scale.animateTo(1f, Motion.bouncy())
        }
    }

    override fun MeasureScope.measure(measurable: Measurable, constraints: Constraints): MeasureResult {
        val placeable = measurable.measure(constraints)
        return layout(placeable.width, placeable.height) {
            placeable.placeWithLayer(0, 0) {
                val s = scale.value
                scaleX = s
                scaleY = s
                alpha = fade.value
            }
        }
    }
}
