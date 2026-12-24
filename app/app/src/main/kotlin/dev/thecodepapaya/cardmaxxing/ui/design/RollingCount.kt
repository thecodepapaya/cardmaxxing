package dev.thecodepapaya.cardmaxxing.ui.design

import androidx.compose.animation.core.Animatable
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.TextStyle
import dev.thecodepapaya.cardmaxxing.theme.CcTheme
import dev.thecodepapaya.cardmaxxing.theme.LocalReduceMotion
import dev.thecodepapaya.cardmaxxing.theme.Motion

/**
 * A small count that rolls like an odometer when it changes (ui-design.md 7.2, "Rolling count"): for quotas such as
 * "2" lounge visits left, where a change is one step and a numeric count from 2 to 1 would just switch halfway. The
 * old figure slides out and fades while the new one slides in after it, on the [Motion.snappy] spring; going down,
 * the new figure drops in from above (a visit used), going up it rises from below. On first appearance during a
 * screen's entrance it counts up from zero exactly like [AnimatedCount]. Draw-phase only (layer translation and
 * alpha); snaps when motion is reduced. [spoken] overrides what TalkBack reads.
 */
@Composable
fun RollingCount(
    text: String,
    modifier: Modifier = Modifier,
    style: TextStyle = CcTheme.numbers.large,
    color: Color = Color.Unspecified,
    spoken: String = text,
) {
    val c = if (color.isSpecified) color else LocalContentColor.current
    val reduce = LocalReduceMotion.current
    var shown by remember { mutableStateOf(text) }
    var previous by remember { mutableStateOf<String?>(null) }
    var changed by remember { mutableStateOf(false) }
    var down by remember { mutableStateOf(true) }
    val progress = remember { Animatable(1f) }
    LaunchedEffect(text, reduce) {
        if (text == shown) return@LaunchedEffect
        changed = true
        if (reduce) {
            shown = text
            previous = null
            return@LaunchedEffect
        }
        down = (text.replace(",", "").toLongOrNull() ?: 0L) < (shown.replace(",", "").toLongOrNull() ?: 0L)
        progress.snapTo(0f)
        previous = shown
        shown = text
        progress.animateTo(1f, Motion.snappy())
        previous = null
    }
    val semantics = Modifier.clearAndSetSemantics { contentDescription = spoken }
    if (!changed) {
        // Until the first change it is exactly AnimatedCount, which counts up during the entrance.
        AnimatedCount(shown, modifier.then(semantics), style = style, color = c)
        return
    }
    // One text node (so baselines and size stay those of the current figure); while rolling, both figures are drawn
    // from cached layouts in the draw phase, clipped to the line so they slide in and out of view like an odometer.
    val measurer = rememberTextMeasurer(cacheSize = 4)
    val resolved = style.copy(color = c)
    val old = previous
    val oldLayout = remember(old, resolved) { old?.let { measurer.measure(it, resolved, softWrap = false, maxLines = 1) } }
    val newLayout = remember(shown, resolved, old) { if (old != null) measurer.measure(shown, resolved, softWrap = false, maxLines = 1) else null }
    val dir = if (down) 1f else -1f
    Text(
        shown,
        modifier.then(semantics).shrinkToFitWidth().drawWithContent {
            if (oldLayout == null || newLayout == null) {
                drawContent()
                return@drawWithContent
            }
            val t = progress.value
            val travel = size.height * TRAVEL
            clipRect(left = -size.width, top = 0f, right = size.width * 2f, bottom = size.height) {
                translate(top = dir * travel * t) {
                    // The old figure leaves faster than the new one arrives.
                    drawText(oldLayout, alpha = (1f - t * 1.8f).coerceIn(0f, 1f))
                }
                translate(top = -dir * travel * (1f - t)) {
                    drawText(newLayout, alpha = t.coerceIn(0f, 1f))
                }
            }
        },
        style = style,
        color = c,
        maxLines = 1,
        softWrap = false,
        overflow = TextOverflow.Visible,
    )
}

/** How far a figure travels while rolling, as a share of its line height. */
private const val TRAVEL = 0.6f
