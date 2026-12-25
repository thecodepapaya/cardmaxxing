package dev.thecodepapaya.cardmaxxing.ui.design

import dev.thecodepapaya.cardmaxxing.ui.format.Format
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.thecodepapaya.cardmaxxing.theme.CcTheme
import dev.thecodepapaya.cardmaxxing.theme.LocalReduceMotion
import dev.thecodepapaya.cardmaxxing.theme.Motion
import dev.thecodepapaya.cardmaxxing.theme.Spacing

// =====================================================================================================================
// The benefit family (ui-design.md "Benefit card"). One anatomy, two arrangements:
//
//   [BenefitCard]  everything visible: for a screen that shows a single benefit.
//   [BenefitItem]  the same card with its detail behind a tap: for lists of benefits (Benefits, Card detail).
//
// Both draw, top to bottom: header (glyph tile tinted by the status tone, headline, supporting line, and on the
// item a turning chevron), the one figure (rolling count + caption, else the progress slot, else the status chip),
// the caption and a plain sentence on why, how to use it and where the terms come from ([BenefitMore]), then at most
// one action with the caption beside it. The status is written only where no figure already says it. Glyphs come only from [BenefitType.icon], tones only from [EntitlementStatus.tone].
// =====================================================================================================================

/**
 * The benefit card with everything visible (see the family note above). [headline] is what the screen leads with
 * (the benefit's title where the screen is about one card; [supporting] names the card where several cards share the
 * screen, the presenter keeping "ending 4401" with the word before it). The status chip sits with the caption under the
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
        BenefitMore(explanation, caption = caption.takeIf { !hasAction })
        if (hasAction) BenefitAction(actionLabel, onAction, actionDescription, caption, enabled = true)
    }
}

/**
 * The compact member of the family (see the note above) for screens that list many benefits across cards
 * (Benefits): the same header (with a chevron that turns on a spring as it opens), the same figure, and the
 * [BenefitMore] detail shown while [expanded] through [AnimatedReveal]. The action row ("Mark a visit used" + caption)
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
    /** How to use it, where the terms come from, and opening the bank's page: shown with the explanation. */
    howTo: String? = null,
    terms: String? = null,
    onOpenTerms: (() -> Unit)? = null,
    /** The action is being saved: its button shows progress and takes no more taps. */
    actionBusy: Boolean = false,
    /** The bank's own condition, under the reason. */
    note: String? = null,
    /** Uses the user marked in this period, each with "Remove". */
    marks: List<UsedMark> = emptyList(),
    onRemoveMark: (String) -> Unit = {},
) {
    val hasAction = actionLabel != null && onAction != null
    val reduce = LocalReduceMotion.current
    // The same turn as DisclosureRow's chevron.
    val turn by animateFloatAsState(if (expanded) 180f else 0f, if (reduce) Motion.standard(0) else Motion.snappy(), label = "chevron")
    CcCard(
        modifier.semantics {
            role = Role.Button
            stateDescription = if (expanded) "Expanded" else "Collapsed"
        },
        onClick = onToggle,
        onClickLabel = if (expanded) "Hide details" else "Show details",
        spacing = Spacing.md,
    ) {
        BenefitHeader(icon, statusTone, headline, supporting, chevronTurn = { turn })
        BenefitFigure(status, statusTone, count, countCaption, countTotal, progress)
        AnimatedReveal(expanded) {
            BenefitMore(explanation, howTo = howTo, terms = terms, onOpenTerms = onOpenTerms, caption = caption.takeIf { !hasAction }, note = note, marks = marks, onRemoveMark = onRemoveMark)
        }
        // Keep drawing the last action while its row collapses, so the button leaves with the row instead of vanishing.
        val held = remember { arrayOfNulls<HeldAction>(1) }
        if (hasAction) held[0] = HeldAction(actionLabel, onAction, actionDescription)
        AnimatedReveal(hasAction) {
            held[0]?.let { a -> BenefitAction(a.label, a.onClick, a.description, caption, enabled = hasAction, busy = actionBusy) }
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
            Text(headline, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface, maxLines = 3, overflow = TextOverflow.Ellipsis)
            supporting?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 4, overflow = TextOverflow.Ellipsis)
            }
        }
        if (chevronTurn != null) {
            Spacer(Modifier.width(Spacing.sm))
            Icon(
                CcIcons.ChevronDown,
                contentDescription = null,
                modifier = Modifier.padding(top = Spacing.xs).size(18.dp).graphicsLayer { rotationZ = chevronTurn() },
                tint = CcTheme.colors.inkFaint,
            )
        }
    }
}

/**
 * The one figure: a rolling count with its caption (a used-up 0 drawn muted, so "nothing left" does not shout) and,
 * when the quota is known, a [LevelMeter] of it at the end of the line,
 * else the progress slot, else the status chip (nothing when [status] is blank). TalkBack reads count and caption as one sentence.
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
            // One bar per visit, standing on the figure's baseline. A single visit needs no picture.
            if (countTotal != null && Format.showsMeter(countTotal)) {
                Spacer(Modifier.width(Spacing.sm + Spacing.xxs))
                LevelMeter(count, countTotal, Modifier.alignBy { it.measuredHeight })
            }
            countCaption?.let {
                Spacer(Modifier.width(Spacing.md))
                Text(it, Modifier.alignByBaseline().weight(1f), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        progress != null -> progress()
        status.isNotBlank() -> StatusChip(status, tone = tone)
    }
}

/** One use the user marked, "Used 12 Dec". */
@Immutable
data class UsedMark(val id: String, val text: String)

/**
 * The detail behind a benefit, in plain words: why it stands where it does, the bank's condition, how to use it, the uses
 * the user marked, then quietly where the terms come from and when they were checked, with the bank's page one tap away.
 */
@Composable
fun BenefitMore(
    explanation: String,
    modifier: Modifier = Modifier,
    howTo: String? = null,
    terms: String? = null,
    onOpenTerms: (() -> Unit)? = null,
    caption: String? = null,
    note: String? = null,
    marks: List<UsedMark> = emptyList(),
    onRemoveMark: (String) -> Unit = {},
) {
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
        if (explanation.isNotBlank()) Text(explanation, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        note?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        howTo?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        if (marks.isNotEmpty()) Column {
            marks.forEach { m ->
                key(m.id) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(m.text, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface)
                        TextAction("Remove", { onRemoveMark(m.id) }, Modifier.offset(x = Spacing.md).semantics { contentDescription = "Remove: ${m.text}" })
                    }
                }
            }
        }
        caption?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = CcTheme.colors.inkFaint) }
        terms?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = CcTheme.colors.inkFaint) }
        // The button's own 12dp inner padding is pulled back so its label lines up with the text above.
        if (onOpenTerms != null) TextAction("Read the full terms", onOpenTerms, Modifier.offset(x = -Spacing.md))
    }
}

/**
 * The one action (secondary button) with the caption ("Use by 31 Dec") at the end of its line; when both do not
 * fit (font scale 1.3) the caption moves under the button whole instead of wrapping into a narrow column.
 */
@Composable
private fun BenefitAction(label: String, onClick: () -> Unit, description: String?, caption: String?, enabled: Boolean, busy: Boolean = false) {
    EndOrBelow(endAlign = Alignment.Start) {
        Box(Modifier.swallowTaps(busy)) {
            SecondaryButton(
                label,
                { if (enabled) onClick() },
                modifier = if (description != null) Modifier.semantics { contentDescription = description } else Modifier,
                loading = busy,
                icon = CcIcons.Plus,
            )
        }
        if (caption != null) {
            Text(caption, Modifier.padding(vertical = Spacing.xs), style = MaterialTheme.typography.bodySmall, color = CcTheme.colors.inkFaint, maxLines = 1, softWrap = false)
        } else {
            Spacer(Modifier)
        }
    }
}

/**
 * While [busy], a disabled button's second tap stops here instead of falling through to the card or row around it
 * and opening or closing it.
 */
internal fun Modifier.swallowTaps(busy: Boolean): Modifier =
    if (busy) pointerInput(Unit) { detectTapGestures {} } else this

private class HeldAction(val label: String, val onClick: () -> Unit, val description: String?)
