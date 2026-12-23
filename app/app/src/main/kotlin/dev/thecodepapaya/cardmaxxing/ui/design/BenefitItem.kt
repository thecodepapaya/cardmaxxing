package dev.thecodepapaya.cardmaxxing.ui.design

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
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
import androidx.compose.ui.text.style.TextOverflow
import dev.thecodepapaya.cardmaxxing.theme.CcTheme
import dev.thecodepapaya.cardmaxxing.theme.LocalReduceMotion
import dev.thecodepapaya.cardmaxxing.theme.Motion
import dev.thecodepapaya.cardmaxxing.theme.Sizes
import dev.thecodepapaya.cardmaxxing.theme.Spacing

// =====================================================================================================================
// The benefit family (ui-design.md "Benefit card"). One anatomy, two arrangements:
//
//   [BenefitCard]  everything visible: for a screen that shows a few benefits (Home "Spend to unlock", Card detail).
//   [BenefitItem]  the same card with its detail (status, explanation) behind a tap: for a screen that lists many
//                  benefits across cards (Benefits).
//
// Both draw, top to bottom: header (glyph tile tinted by the status tone, headline, supporting line, and on the
// item a turning chevron), the one figure (rolling count + caption, else the progress slot, else the status chip),
// the status line (status chip + caption) and the engine's explanation, then at most one action with the caption
// beside it. Glyphs come only from [BenefitType.icon], tones only from [EntitlementStatus.tone].
// =====================================================================================================================

/**
 * The benefit card with everything visible (see the family note above). [headline] is what the screen leads with
 * (the benefit's title where the screen is about one card; [supporting] names the card where several cards share the
 * screen, the presenter keeping "x4401" with the word before it). The status chip sits with the caption under the
 * figure, so the headline gets the full width beside the glyph and never wraps beside a chip.
 */
@Composable
fun BenefitCard(
    headline: String,
    status: String,
    explanation: String,
    modifier: Modifier = Modifier,
    statusTone: Tone = Tone.Neutral,
    icon: ImageVector = CcIcons.Sparkle,
    supporting: String? = null,
    count: Int? = null,
    countCaption: String? = null,
    countTotal: Int? = null,
    caption: String? = null,
    progress: (@Composable () -> Unit)? = null,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
    actionDescription: String? = null,
    onClick: (() -> Unit)? = null,
    onClickLabel: String? = null,
) {
    val hasAction = actionLabel != null && onAction != null
    CcCard(modifier, onClick = onClick, onClickLabel = onClickLabel, spacing = Spacing.md) {
        BenefitHeader(icon, statusTone, headline, supporting, chevronTurn = null)
        BenefitFigure(status, statusTone, count, countCaption, countTotal, progress)
        BenefitDetails(status, statusTone, explanation, caption.takeIf { !hasAction }, showChip = count != null || progress != null)
        if (hasAction) BenefitAction(actionLabel!!, onAction!!, actionDescription, caption, enabled = true)
    }
}

/**
 * The compact member of the family (see the note above) for screens that list many benefits across cards
 * (Benefits): the same header (with a chevron that turns on a spring as it opens), the same figure, and the status
 * line with the explanation shown while [expanded] through [AnimatedReveal]. The action row ("Log a visit" + caption)
 * stays visible and collapses away through [AnimatedReveal] once the action no longer applies (the last visit
 * logged), drawing the last action while it leaves. The whole card toggles [onToggle]; TalkBack hears "Show details"
 * / "Hide details" and the expanded state.
 */
@Composable
fun BenefitItem(
    headline: String,
    status: String,
    explanation: String,
    expanded: Boolean,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
    statusTone: Tone = Tone.Neutral,
    icon: ImageVector = CcIcons.Sparkle,
    supporting: String? = null,
    count: Int? = null,
    countCaption: String? = null,
    countTotal: Int? = null,
    caption: String? = null,
    progress: (@Composable () -> Unit)? = null,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
    actionDescription: String? = null,
) {
    val hasAction = actionLabel != null && onAction != null
    val reduce = LocalReduceMotion.current
    val turn by animateFloatAsState(if (expanded) 180f else 0f, if (reduce) Motion.standard(0) else Motion.gentle(), label = "chevron")
    CcCard(
        modifier.semantics { stateDescription = if (expanded) "Expanded" else "Collapsed" },
        onClick = onToggle,
        onClickLabel = if (expanded) "Hide details" else "Show details",
        spacing = Spacing.md,
    ) {
        BenefitHeader(icon, statusTone, headline, supporting, chevronTurn = { turn })
        BenefitFigure(status, statusTone, count, countCaption, countTotal, progress)
        AnimatedReveal(expanded) {
            Column(verticalArrangement = Arrangement.spacedBy(Spacing.md)) {
                BenefitDetails(status, statusTone, explanation, caption.takeIf { !hasAction }, showChip = count != null || progress != null)
            }
        }
        // Keep drawing the last action while its row collapses, so the button leaves with the row instead of vanishing.
        val held = remember { arrayOfNulls<HeldAction>(1) }
        if (hasAction) held[0] = HeldAction(actionLabel!!, onAction!!, actionDescription)
        AnimatedReveal(hasAction) {
            held[0]?.let { a -> BenefitAction(a.label, a.onClick, a.description, caption, enabled = hasAction) }
        }
    }
}

/** Header: glyph tile, headline (two lines at most) over the supporting line, and the item's chevron. */
@Composable
private fun BenefitHeader(icon: ImageVector, tone: Tone, headline: String, supporting: String?, chevronTurn: (() -> Float)?) {
    Row(verticalAlignment = Alignment.Top) {
        IconTile(icon, tone = tone)
        Spacer(Modifier.width(Spacing.md))
        Column(Modifier.weight(1f).padding(top = Spacing.xxs), verticalArrangement = Arrangement.spacedBy(Spacing.xxs)) {
            Text(headline, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface, maxLines = 2, overflow = TextOverflow.Ellipsis)
            supporting?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
        if (chevronTurn != null) {
            Spacer(Modifier.width(Spacing.sm))
            Icon(
                CcIcons.ChevronDown,
                contentDescription = null,
                modifier = Modifier.padding(top = Spacing.xs).size(Sizes.icon).graphicsLayer { rotationZ = chevronTurn() },
                tint = CcTheme.colors.inkFaint,
            )
        }
    }
}

/**
 * The one figure: a rolling count with its caption (a used-up 0 drawn muted, so "nothing left" does not shout) and,
 * when the quota is known, a [LevelMeter] of it at the end of the line,
 * else the progress slot, else the status chip. TalkBack reads count and caption as one sentence.
 */
@Composable
private fun BenefitFigure(status: String, tone: Tone, count: Int?, countCaption: String?, countTotal: Int?, progress: (@Composable () -> Unit)?) {
    when {
        count != null -> Row(Modifier.clearAndSetSemantics { contentDescription = "$count ${countCaption.orEmpty()}".trim() }) {
            RollingCount(
                count.toString(),
                Modifier.alignByBaseline(),
                style = CcTheme.numbers.large,
                color = if (count > 0) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
            )
            // The quota as a level meter right beside the figure, standing on its baseline: one slanted bar per
            // visit, lit for those left (the brand motif as the figure's picture, D84).
            if (countTotal != null && countTotal in 1..MAX_BARS) {
                Spacer(Modifier.width(Spacing.sm + Spacing.xxs))
                LevelMeter(count, countTotal, Modifier.alignBy { it.measuredHeight })
            }
            countCaption?.let {
                Spacer(Modifier.width(Spacing.md))
                Text(it, Modifier.alignByBaseline().weight(1f), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        progress != null -> progress()
        else -> StatusChip(status, tone = tone)
    }
}

/** The status chip (when a figure took its place) with the caption beside it, then the engine's explanation. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ColumnScope.BenefitDetails(status: String, tone: Tone, explanation: String, caption: String?, showChip: Boolean) {
    if (showChip || caption != null) {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
            verticalArrangement = Arrangement.spacedBy(Spacing.xs),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            if (showChip) StatusChip(status, tone = tone)
            caption?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = CcTheme.colors.inkFaint) }
        }
    }
    Text(explanation, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/**
 * The one action (secondary button) with the caption ("Valid till 31 Dec") at the end of its line; when both do not
 * fit (font scale 1.3) the caption moves under the button whole instead of wrapping into a narrow column.
 */
@Composable
private fun BenefitAction(label: String, onClick: () -> Unit, description: String?, caption: String?, enabled: Boolean) {
    EndOrBelow(endAlign = Alignment.Start) {
        SecondaryButton(
            label,
            { if (enabled) onClick() },
            modifier = if (description != null) Modifier.semantics { contentDescription = description } else Modifier,
            icon = CcIcons.Plus,
        )
        if (caption != null) {
            Text(caption, style = MaterialTheme.typography.bodySmall, color = CcTheme.colors.inkFaint, maxLines = 1, softWrap = false)
        } else {
            Spacer(Modifier)
        }
    }
}

private class HeldAction(val label: String, val onClick: () -> Unit, val description: String?)
