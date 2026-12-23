package app.cccompare.android.ui.design

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.cccompare.android.theme.CcTheme
import app.cccompare.android.theme.Spacing

/**
 * A benefit on one card, laid out for lists of many (the Benefits screen): a variant of [BenefitCard] that gives the
 * title the full width so card names do not wrap beside a chip, and puts the figure the user came for on its own
 * line.
 *
 * - Header: glyph tile, [title] (up to two lines), [subtitle] (up to two lines).
 * - Count line, when [count] is set: a large rolling count ("2", accent while [countAvailable]), its [countCaption]
 *   ("of 2 left this quarter"), and the status chip on the right.
 * - The engine's [explanation] verbatim, then an optional [progress] slot ([ThresholdProgress] or [ProgressBar]).
 * - Footer: [caption] (validity or period) on the left; on the right the one action, or the status chip when there
 *   is no count line.
 *
 * Pass [showStatus] false when the progress slot already says the same thing (a "Met" gate on an achieved
 * milestone), so the card does not repeat itself.
 *
 * [actionDescription] is what TalkBack announces for the action ("Log a visit on Aurora Credit x4401").
 */
@Composable
fun EntitlementCard(
    title: String,
    status: String,
    explanation: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    icon: ImageVector = CcIcons.Sparkle,
    statusTone: Tone = Tone.Neutral,
    count: Int? = null,
    countCaption: String? = null,
    countAvailable: Boolean = false,
    caption: String? = null,
    progress: (@Composable () -> Unit)? = null,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
    actionDescription: String? = null,
    showStatus: Boolean = true,
) {
    val hasAction = actionLabel != null && onAction != null
    CcCard(modifier, spacing = Spacing.md) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconTile(icon, tone = if (statusTone == Tone.Accent || statusTone == Tone.Positive) statusTone else Tone.Neutral)
            Spacer(Modifier.width(Spacing.md))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(title, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface, maxLines = 2, overflow = TextOverflow.Ellipsis)
                subtitle?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        if (count != null) {
            Row(Modifier.padding(top = Spacing.xs), verticalAlignment = Alignment.CenterVertically) {
                Row(Modifier.weight(1f).semantics(mergeDescendants = true) { contentDescription = "$count ${countCaption.orEmpty()}".trim() }) {
                    AnimatedCount(
                        count,
                        Modifier.alignByBaseline(),
                        style = CcTheme.numbers.large,
                        color = if (countAvailable) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                    )
                    countCaption?.let {
                        Spacer(Modifier.width(Spacing.sm))
                        Text(it, Modifier.alignByBaseline(), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
                Spacer(Modifier.width(Spacing.sm))
                if (showStatus) StatusChip(status, tone = statusTone)
            }
        }
        Text(explanation, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        progress?.invoke()
        val chipInFooter = count == null && showStatus
        if (caption != null || hasAction || chipInFooter) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    caption.orEmpty(),
                    Modifier.weight(1f).padding(end = Spacing.md),
                    style = MaterialTheme.typography.bodySmall,
                    color = CcTheme.colors.inkFaint,
                )
                if (chipInFooter) StatusChip(status, tone = statusTone)
                if (hasAction) {
                    if (chipInFooter) Spacer(Modifier.width(Spacing.sm))
                    SecondaryButton(
                        actionLabel!!,
                        onAction!!,
                        modifier = if (actionDescription != null) Modifier.semantics { contentDescription = actionDescription } else Modifier,
                        icon = CcIcons.Plus,
                    )
                }
            }
        }
    }
}
