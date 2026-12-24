package dev.thecodepapaya.cardmaxxing.ui.design

import dev.thecodepapaya.cardmaxxing.theme.TileShape
import dev.thecodepapaya.cardmaxxing.theme.ControlShape
import android.annotation.SuppressLint

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.node.CompositionLocalConsumerModifierNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.GlobalPositionAwareModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.currentValueOf
import androidx.compose.animation.core.withInfiniteAnimationFrameMillis
import dev.thecodepapaya.cardmaxxing.theme.LocalCcColors
import dev.thecodepapaya.cardmaxxing.theme.Motion
import kotlinx.coroutines.launch
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.thecodepapaya.cardmaxxing.theme.CcTheme
import dev.thecodepapaya.cardmaxxing.theme.LocalReduceMotion
import dev.thecodepapaya.cardmaxxing.theme.Radii
import dev.thecodepapaya.cardmaxxing.theme.Spacing

/**
 * Inline notice (ui-design.md "Banner"): tinted container, glyph, optional title, body and one text action.
 * For states the user should know about ("3 messages to review", "Sync failed"). Never for balance re-anchoring.
 */
@Composable
fun Banner(
    body: String,
    modifier: Modifier = Modifier,
    title: String? = null,
    tone: Tone = Tone.Accent,
    icon: ImageVector = when (tone) {
        Tone.Negative, Tone.Warning -> CcIcons.Alert
        Tone.Positive -> CcIcons.CheckCircle
        else -> CcIcons.Info
    },
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
    onClick: (() -> Unit)? = null,
) {
    val c = tone.colors()
    val fg = if (tone == Tone.Neutral) MaterialTheme.colorScheme.onSurface else c.onContainer
    val hasAction = actionLabel != null && onAction != null
    // The glyph sits on the first line of text (the title, else the body), not in the middle of the block.
    val firstLine = if (title != null) MaterialTheme.typography.titleSmall.lineHeight else MaterialTheme.typography.bodyMedium.lineHeight
    val iconTop = with(LocalDensity.current) { ((firstLine.toDp() - BannerIcon) / 2).coerceAtLeast(0.dp) }
    val text: @Composable () -> Unit = {
        Row(verticalAlignment = Alignment.Top) {
            Icon(icon, contentDescription = null, Modifier.padding(top = iconTop).size(BannerIcon), tint = c.content)
            Spacer(Modifier.width(Spacing.md))
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                title?.let { Text(it, style = MaterialTheme.typography.titleSmall, color = fg) }
                Text(body, style = MaterialTheme.typography.bodyMedium, color = fg.copy(alpha = if (title != null) 0.85f else 1f))
            }
        }
    }
    Box(
        modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(Radii.md))
            // The click before the fill, so a pressed banner sinks as one surface.
            .rowClick(onClick, null)
            .background(c.container)
            .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }
            .padding(start = Spacing.lg, end = if (hasAction) Spacing.xs else Spacing.lg, top = Spacing.md, bottom = if (hasAction) Spacing.xs else Spacing.md),
    ) {
        if (!hasAction) {
            text()
        } else {
            // The action sits beside the text while that costs the text no extra line; otherwise it drops under
            // the text, its label lined up with the text's start (font scale 1.3, long copy).
            ActionBesideOrBelow(
                text = { Box(Modifier.padding(end = Spacing.md, bottom = Spacing.md - Spacing.xs)) { text() } },
                action = { TextAction(actionLabel!!, onAction!!, tone = if (tone == Tone.Neutral) Tone.Accent else tone) },
                // The button's 12dp inner padding then puts its label exactly under the text column (glyph + 12dp).
                belowStartOffset = -BannerIcon,
            )
        }
    }
}

private val BannerIcon = 20.dp

/**
 * A screen or section with nothing to show yet (ui-design.md "Empty state"): the brand meter ([MeterGlyph]: dim bars
 * while there is nothing yet, the full mark lit bar by bar for "all caught up"), title, one sentence on how it fills,
 * and at most one action. Says what will appear, not what is missing.
 */
@Composable
fun EmptyState(
    title: String,
    body: String,
    modifier: Modifier = Modifier,
    mood: MeterMood = MeterMood.Empty,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
) {
    Column(
        modifier.fillMaxWidth().padding(horizontal = Spacing.xxl, vertical = Spacing.xxl),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(Spacing.sm),
    ) {
        MeterGlyph(mood, Modifier.popIn())
        Spacer(Modifier.height(Spacing.md))
        Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onBackground, textAlign = TextAlign.Center)
        Text(body, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
        if (actionLabel != null && onAction != null) {
            Spacer(Modifier.height(Spacing.sm))
            SecondaryButton(actionLabel, onAction)
        }
    }
}

/** Empty note inside a section: one muted sentence in a card, where a whole [EmptyState] would be too loud. */
@Composable
fun InlineEmpty(text: String, modifier: Modifier = Modifier) {
    CcCard(modifier) {
        Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/**
 * Something failed to load (ui-design.md "Error state"): calm, says what happened in plain words, offers a retry.
 * Red is reserved for the meter's one lit bar ([MeterGlyph], the meter that stopped short); the text stays ink.
 */
@Composable
fun ErrorState(
    title: String,
    body: String,
    modifier: Modifier = Modifier,
    retryLabel: String = "Try again",
    onRetry: (() -> Unit)? = null,
) {
    Column(
        modifier.fillMaxWidth().padding(horizontal = Spacing.xxl, vertical = Spacing.xxl).semantics { liveRegion = LiveRegionMode.Polite },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(Spacing.sm),
    ) {
        MeterGlyph(MeterMood.Error, Modifier.popIn())
        Spacer(Modifier.height(Spacing.md))
        Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onBackground, textAlign = TextAlign.Center)
        Text(body, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
        if (onRetry != null) {
            Spacer(Modifier.height(Spacing.sm))
            SecondaryButton(retryLabel, onRetry, icon = CcIcons.Refresh)
        }
    }
}

// ----- Skeletons ----------------------------------------------------------------------------------------------------

/**
 * Skeleton fill (ui-design.md "Skeleton"): a shape in the skeleton tone with one soft highlight band that sweeps across the whole
 * screen, so every placeholder shimmers as part of a single wave (the band's position comes from where each shape
 * sits on screen). 1.6s per sweep, eased, low contrast on dark. Draw-phase only; static when motion is reduced.
 * Apply to placeholder boxes shaped like the content they stand for.
 */
fun Modifier.skeleton(shape: Shape = ControlShape): Modifier = clip(shape) then SkeletonElement

private object SkeletonElement : ModifierNodeElement<SkeletonNode>() {
    override fun create() = SkeletonNode()
    override fun update(node: SkeletonNode) = Unit
    override fun hashCode(): Int = 11
    override fun equals(other: Any?): Boolean = other === this
}

private const val SHIMMER_PERIOD_MS = Motion.SHIMMER.toLong()

private class SkeletonNode : Modifier.Node(), DrawModifierNode, GlobalPositionAwareModifierNode, CompositionLocalConsumerModifierNode {
    private var phase by mutableFloatStateOf(-1f)
    private var x = 0f
    private var rootWidth = 0f

    // Read once on purpose: the decision to animate is made when the node attaches and must not change mid-flight.
    @SuppressLint("SuspiciousCompositionLocalModifierRead")
    override fun onAttach() {
        if (currentValueOf(LocalReduceMotion)) return
        coroutineScope.launch {
            while (true) {
                withInfiniteAnimationFrameMillis { t -> phase = (t % SHIMMER_PERIOD_MS) / SHIMMER_PERIOD_MS.toFloat() }
            }
        }
    }

    override fun onGloballyPositioned(coordinates: LayoutCoordinates) {
        x = coordinates.positionInRoot().x
        rootWidth = coordinates.findRootCoordinates().size.width.toFloat()
    }

    override fun ContentDrawScope.draw() {
        val colors = currentValueOf(LocalCcColors)
        drawRect(colors.skeleton)
        val p = phase
        if (p >= 0f && rootWidth > 0f) {
            val band = rootWidth * 0.55f
            val eased = Motion.Standard.transform(p)
            val start = -band + eased * (rootWidth + band * 2) - x - band / 2
            drawRect(
                Brush.linearGradient(
                    0f to Color.Transparent, 0.5f to colors.skeletonHighlight, 1f to Color.Transparent,
                    // The band leans at the brand's 13° (its edges run parallel to the mark's bars).
                    start = Offset(start, 0f), end = Offset(start + band, band * SLANT),
                ),
            )
        }
        drawContent()
    }
}

/** One placeholder text line. [widthFraction] of the available width; [height] matches the text it replaces. */
@Composable
fun SkeletonLine(widthFraction: Float, modifier: Modifier = Modifier, height: Dp = 12.dp) {
    Box(modifier.fillMaxWidth(widthFraction).height(height).skeleton())
}

/** Placeholder for a [ListRow] with a leading tile and trailing amount. */
@Composable
fun SkeletonRow(modifier: Modifier = Modifier, seed: Int = 0) {
    val widths = floatArrayOf(0.62f, 0.48f, 0.7f, 0.55f)
    Row(modifier.fillMaxWidth().padding(horizontal = Spacing.lg, vertical = Spacing.md), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(40.dp).skeleton(TileShape))
        Spacer(Modifier.width(Spacing.md))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            SkeletonLine(widths[seed % widths.size], height = 14.dp)
            SkeletonLine(widths[(seed + 1) % widths.size] * 0.6f, height = 10.dp)
        }
        Spacer(Modifier.width(Spacing.lg))
        Box(Modifier.width(56.dp).height(14.dp).skeleton())
    }
}

/**
 * The loading state of a list screen (ui-design.md "Skeleton"): a hero block, two tiles and a card of rows, laid out
 * like the real content so nothing jumps when data arrives. TalkBack hears "Loading".
 */
@Composable
fun ScreenSkeleton(modifier: Modifier = Modifier, rows: Int = 4, hero: Boolean = true) {
    val group = Modifier.gutter().raisedSurface()
    Column(
        modifier.fillMaxWidth().clearAndSetSemantics { contentDescription = "Loading" },
        verticalArrangement = Arrangement.spacedBy(Spacing.lg),
    ) {
        if (hero) {
            Column(Modifier.gutter().padding(top = Spacing.sm), verticalArrangement = Arrangement.spacedBy(Spacing.md)) {
                SkeletonLine(0.3f, height = 12.dp)
                SkeletonLine(0.6f, height = 44.dp)
                SkeletonLine(0.4f, height = 10.dp)
            }
            Row(Modifier.gutter(), horizontalArrangement = Arrangement.spacedBy(Spacing.md)) {
                Box(Modifier.weight(1f).height(104.dp).skeleton(CardShape))
                Box(Modifier.weight(1f).height(104.dp).skeleton(CardShape))
            }
        }
        SkeletonLine(0.35f, Modifier.gutter().padding(top = Spacing.sm), height = 14.dp)
        Column(group.padding(vertical = Spacing.xs)) {
            repeat(rows) { SkeletonRow(seed = it) }
        }
    }
}
