package app.cccompare.android.ui.design

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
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
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.cccompare.android.theme.CcTheme
import app.cccompare.android.theme.LocalReduceMotion
import app.cccompare.android.theme.Radii
import app.cccompare.android.theme.Spacing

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
    Row(
        modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(Radii.md + 4.dp))
            .background(c.container)
            .rowClick(onClick, null)
            .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }
            .padding(start = Spacing.lg, end = if (actionLabel != null) Spacing.xs else Spacing.lg, top = Spacing.md, bottom = Spacing.md),
        verticalAlignment = Alignment.Top,
    ) {
        // The glyph sits on the first line of text (the title, else the body), not in the middle of the block.
        val firstLine = if (title != null) MaterialTheme.typography.titleSmall.lineHeight else MaterialTheme.typography.bodyMedium.lineHeight
        val iconTop = with(LocalDensity.current) { ((firstLine.toDp() - BannerIcon) / 2).coerceAtLeast(0.dp) }
        Icon(icon, contentDescription = null, Modifier.padding(top = iconTop).size(BannerIcon), tint = c.content)
        Spacer(Modifier.width(Spacing.md))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            title?.let { Text(it, style = MaterialTheme.typography.titleSmall, color = fg) }
            Text(body, style = MaterialTheme.typography.bodyMedium, color = fg.copy(alpha = if (title != null) 0.85f else 1f))
        }
        if (actionLabel != null && onAction != null) {
            Spacer(Modifier.width(Spacing.xs))
            TextAction(actionLabel, onAction, Modifier.align(Alignment.CenterVertically), tone = if (tone == Tone.Neutral) Tone.Accent else tone)
        }
    }
}

private val BannerIcon = 20.dp

/**
 * A screen or section with nothing to show yet (ui-design.md "Empty state"): glyph tile, title, one or two sentences
 * on how it fills, and at most one action. Says what will appear, not what is missing.
 */
@Composable
fun EmptyState(
    title: String,
    body: String,
    modifier: Modifier = Modifier,
    icon: ImageVector = CcIcons.Sparkle,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
) {
    Column(
        modifier.fillMaxWidth().padding(horizontal = Spacing.xxl, vertical = Spacing.xxl),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(Spacing.sm),
    ) {
        IconTile(icon, size = 56.dp)
        Spacer(Modifier.height(Spacing.sm))
        Text(title, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onBackground, textAlign = TextAlign.Center)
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
 * Red is reserved for the glyph tile; the text stays ink.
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
        IconTile(CcIcons.Alert, tone = Tone.Negative, size = 56.dp)
        Spacer(Modifier.height(Spacing.sm))
        Text(title, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onBackground, textAlign = TextAlign.Center)
        Text(body, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
        if (onRetry != null) {
            Spacer(Modifier.height(Spacing.sm))
            SecondaryButton(retryLabel, onRetry, icon = CcIcons.Refresh)
        }
    }
}

// ----- Skeletons ----------------------------------------------------------------------------------------------------

/**
 * Skeleton fill with a slow, soft shimmer (1.2s sweep). Static when motion is reduced. Apply to placeholder boxes
 * shaped like the content they stand for.
 */
fun Modifier.skeleton(shape: Shape = RoundedCornerShape(6.dp)): Modifier = composed {
    val base = CcTheme.colors.skeleton
    val highlight = CcTheme.colors.skeletonHighlight
    val reduce = LocalReduceMotion.current
    val progress = if (reduce) null else {
        val t = rememberInfiniteTransition(label = "skeleton")
        t.animateFloat(0f, 1f, infiniteRepeatable(tween(1200, easing = LinearEasing), RepeatMode.Restart), label = "sweep")
    }
    clip(shape).drawWithCache {
        onDrawBehind {
            drawRect(base)
            val p = progress?.value ?: return@onDrawBehind
            val w = size.width
            val x = -w + p * 3 * w
            drawRect(Brush.linearGradient(listOf(base, highlight, base), start = Offset(x, 0f), end = Offset(x + w, 0f)))
        }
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
        Box(Modifier.size(40.dp).skeleton(RoundedCornerShape(12.dp)))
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
    Column(
        modifier.fillMaxWidth().clearAndSetSemantics { contentDescription = "Loading" },
        verticalArrangement = Arrangement.spacedBy(Spacing.lg),
    ) {
        if (hero) {
            Column(Modifier.gutter().padding(top = Spacing.sm), verticalArrangement = Arrangement.spacedBy(Spacing.md)) {
                SkeletonLine(0.3f, height = 12.dp)
                SkeletonLine(0.55f, height = 36.dp)
                SkeletonLine(0.4f, height = 10.dp)
            }
            Row(Modifier.gutter(), horizontalArrangement = Arrangement.spacedBy(Spacing.md)) {
                Box(Modifier.weight(1f).height(96.dp).skeleton(CardShape))
                Box(Modifier.weight(1f).height(96.dp).skeleton(CardShape))
            }
        }
        SkeletonLine(0.35f, Modifier.gutter().padding(top = Spacing.sm), height = 14.dp)
        CcCard(Modifier.gutter(), contentPadding = androidx.compose.foundation.layout.PaddingValues(vertical = Spacing.xs), spacing = 0.dp) {
            repeat(rows) { SkeletonRow(seed = it) }
        }
    }
}
