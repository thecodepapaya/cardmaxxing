package dev.thecodepapaya.cardmaxxing.ui.design

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import dev.thecodepapaya.cardmaxxing.theme.CcTheme
import dev.thecodepapaya.cardmaxxing.theme.LocalReduceMotion
import dev.thecodepapaya.cardmaxxing.theme.Motion
import dev.thecodepapaya.cardmaxxing.theme.Sizes
import dev.thecodepapaya.cardmaxxing.theme.Spacing

/**
 * The compact benefit card (ui-design.md "Compact benefit card") for screens that list many benefits across cards
 * (Benefits). Same content as [BenefitCard], arranged for scanning, with the explanation behind a tap:
 *
 * - Header: [icon] tile tinted by [statusTone], [title] (two lines at most) with [cardName] under it, and a chevron
 *   that turns on a spring when the card opens. The status chip is not in the header, so the title gets the width.
 * - The one figure that matters: a [RollingCount] (counts up on entrance, rolls when a visit is logged) with its [countCaption], else the [progress] slot
 *   ([ThresholdProgress] or [EarnCapProgress]), else the [status] chip itself.
 * - Details, shown while [expanded] through [AnimatedReveal]: the [status] chip (when a figure took its place above)
 *   with the [caption], then the engine's [explanation] (shortened by the presenter where the card is already named).
 * - At most one action (secondary button) with the [caption] beside it; the row collapses away through
 *   [AnimatedReveal] when the action stops applying (the last visit logged).
 *
 * The whole card toggles [onToggle]; TalkBack hears "Show details" / "Hide details" and the expanded state.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun BenefitItem(
    title: String,
    status: String,
    explanation: String,
    expanded: Boolean,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
    statusTone: Tone = Tone.Neutral,
    icon: ImageVector = CcIcons.Sparkle,
    cardName: String? = null,
    count: Int? = null,
    countCaption: String? = null,
    caption: String? = null,
    progress: (@Composable () -> Unit)? = null,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
    actionDescription: String? = null,
) {
    val hasAction = actionLabel != null && onAction != null
    val hasFigure = count != null || progress != null
    val reduce = LocalReduceMotion.current
    val turn by animateFloatAsState(if (expanded) 180f else 0f, if (reduce) Motion.standard(0) else Motion.gentle(), label = "chevron")
    CcCard(
        modifier.semantics { stateDescription = if (expanded) "Expanded" else "Collapsed" },
        onClick = onToggle,
        onClickLabel = if (expanded) "Hide details" else "Show details",
        spacing = Spacing.md,
    ) {
        Row(verticalAlignment = Alignment.Top) {
            IconTile(icon, tone = statusTone)
            Spacer(Modifier.width(Spacing.md))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Spacing.xxs)) {
                Text(title, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface, maxLines = 2, overflow = TextOverflow.Ellipsis)
                cardName?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
            Spacer(Modifier.width(Spacing.sm))
            Icon(
                CcIcons.ChevronDown,
                contentDescription = null,
                modifier = Modifier.padding(top = Spacing.xxs).size(Sizes.icon).graphicsLayer { rotationZ = turn },
                tint = CcTheme.colors.inkFaint,
            )
        }
        when {
            count != null -> Row(Modifier.clearAndSetSemantics { contentDescription = "$count ${countCaption.orEmpty()}".trim() }) {
                RollingCount(count.toString(), Modifier.alignByBaseline(), style = CcTheme.numbers.large, color = MaterialTheme.colorScheme.onSurface)
                countCaption?.let {
                    Spacer(Modifier.width(Spacing.sm))
                    Text(it, Modifier.alignByBaseline().weight(1f), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            progress != null -> progress()
            else -> StatusChip(status, tone = statusTone)
        }
        AnimatedReveal(expanded) {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                val captionHere = caption != null && !hasAction
                if (hasFigure || captionHere) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
                        verticalArrangement = Arrangement.spacedBy(Spacing.xs),
                        itemVerticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (hasFigure) StatusChip(status, tone = statusTone)
                        if (captionHere) Text(caption!!, style = MaterialTheme.typography.bodySmall, color = CcTheme.colors.inkFaint)
                    }
                }
                Text(explanation, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        // Keep drawing the last action while its row collapses, so the button leaves with the row instead of vanishing.
        val held = remember { arrayOfNulls<HeldAction>(1) }
        if (hasAction) held[0] = HeldAction(actionLabel!!, onAction!!, actionDescription)
        AnimatedReveal(hasAction) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                held[0]?.let { a ->
                    SecondaryButton(
                        a.label,
                        { if (hasAction) a.onClick() },
                        modifier = if (a.description != null) Modifier.semantics { contentDescription = a.description } else Modifier,
                        icon = CcIcons.Plus,
                    )
                }
                caption?.let {
                    Spacer(Modifier.width(Spacing.md))
                    Text(it, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = CcTheme.colors.inkFaint, textAlign = TextAlign.End)
                }
            }
        }
    }
}

private class HeldAction(val label: String, val onClick: () -> Unit, val description: String?)
