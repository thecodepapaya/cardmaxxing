package dev.thecodepapaya.cardmaxxing.ui.design

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.thecodepapaya.cardmaxxing.theme.CcTheme
import dev.thecodepapaya.cardmaxxing.theme.Spacing
import dev.thecodepapaya.cardmaxxing.core.model.BenefitType
import dev.thecodepapaya.cardmaxxing.core.model.EntitlementStatus

/**
 * The app's one benefit card (ui-design.md "Benefit card"): one benefit on one card, drawn the same on Home, Benefits
 * and Card detail. Top to bottom:
 *
 * - Header: [icon] tile (tinted by [statusTone]), [title] (up to three lines) with [cardName] under it (up to two lines,
 *   so the last four digits are never cut; the presenter joins them to the word before with a no-break space), and
 *   the [status] chip on the right. Leave [cardName] null where the screen is already about one card.
 * - Count line, when [count] is set: a large rolling [AnimatedCount] and its [countCaption] ("of 2 visits left this
 *   quarter"); TalkBack reads them as one sentence.
 * - The engine's [explanation], verbatim.
 * - An optional [progress] slot: [ThresholdProgress] for a spend gate, [EarnCapProgress] for an earn cap.
 * - [caption] (validity or period), faint.
 * - At most one action, a secondary button; [actionDescription] is what TalkBack announces for it ("Log a lounge
 *   visit on Aurora Credit x4401").
 *
 * Glyphs come only from [BenefitType.icon] and tones only from [EntitlementStatus.tone].
 */
@Composable
fun BenefitCard(
    title: String,
    status: String,
    explanation: String,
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
    onClick: (() -> Unit)? = null,
    onClickLabel: String? = null,
) {
    CcCard(modifier, onClick = onClick, onClickLabel = onClickLabel, spacing = Spacing.md) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconTile(icon, tone = statusTone)
            Spacer(Modifier.width(Spacing.md))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                // Three lines: "Domestic airport lounge access" beside the chip needs them at font scale 1.3 on 360dp.
                Text(title, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface, maxLines = 3, overflow = TextOverflow.Ellipsis)
                cardName?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
            Spacer(Modifier.width(Spacing.sm))
            StatusChip(status, tone = statusTone)
        }
        if (count != null) {
            Row(Modifier.clearAndSetSemantics { contentDescription = "$count ${countCaption.orEmpty()}".trim() }) {
                AnimatedCount(count.toString(), Modifier.alignByBaseline(), style = CcTheme.numbers.large, color = MaterialTheme.colorScheme.onSurface)
                countCaption?.let {
                    Spacer(Modifier.width(Spacing.sm))
                    Text(it, Modifier.alignByBaseline().weight(1f), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        Text(explanation, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        progress?.invoke()
        caption?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = CcTheme.colors.inkFaint) }
        if (actionLabel != null && onAction != null) {
            SecondaryButton(
                actionLabel,
                onAction,
                modifier = if (actionDescription != null) Modifier.semantics { contentDescription = actionDescription } else Modifier,
                icon = CcIcons.Plus,
            )
        }
    }
}

/**
 * Earn toward a cap, for a [BenefitCard]'s progress slot: "₹320 of ₹500 cap" (the amount reads first, the rest
 * muted) over a [ProgressBar], amber once [capped]. The presenter splits the text into [earned] and [rest].
 */
@Composable
fun EarnCapProgress(earned: String, rest: String?, fraction: Float?, capped: Boolean, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
        Row {
            Text(earned, Modifier.alignByBaseline(), style = CcTheme.numbers.row, color = MaterialTheme.colorScheme.onSurface, maxLines = 1, softWrap = false)
            rest?.let {
                Text(" $it", Modifier.alignByBaseline(), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        fraction?.let { ProgressBar(it, tone = if (capped) Tone.Warning else Tone.Accent) }
    }
}

/** Tone of an entitlement status chip, the same on every screen. */
fun EntitlementStatus.tone(): Tone = when (this) {
    EntitlementStatus.UNLOCKED, EntitlementStatus.EARNING -> Tone.Accent
    EntitlementStatus.ACHIEVED -> Tone.Positive
    EntitlementStatus.IN_PROGRESS, EntitlementStatus.LOCKED, EntitlementStatus.INFO, EntitlementStatus.EXHAUSTED -> Tone.Neutral
    EntitlementStatus.NEEDS_SETUP, EntitlementStatus.CAPPED -> Tone.Warning
    EntitlementStatus.MISSED -> Tone.Negative
}

/** Glyph of a benefit type, the same on every screen. */
fun BenefitType.icon(): ImageVector = when (this) {
    BenefitType.DOMESTIC_AIRPORT_LOUNGE, BenefitType.INTERNATIONAL_AIRPORT_LOUNGE -> CcIcons.Plane
    BenefitType.RAILWAY_LOUNGE -> CcIcons.Train
    BenefitType.MILESTONE_REWARD, BenefitType.WELCOME_BENEFIT -> CcIcons.Gift
    BenefitType.FEE_WAIVER, BenefitType.FUEL_SURCHARGE_WAIVER, BenefitType.CASHBACK -> CcIcons.Percent
    BenefitType.REWARD_RATE, BenefitType.OTHER -> CcIcons.Sparkle
}
