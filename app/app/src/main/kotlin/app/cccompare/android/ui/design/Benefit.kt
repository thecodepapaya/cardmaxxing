package app.cccompare.android.ui.design

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.cccompare.android.theme.CcTheme
import app.cccompare.android.theme.Spacing
import app.cccompare.core.model.BenefitType
import app.cccompare.core.model.EntitlementStatus

/**
 * One benefit on one card (ui-design.md "Benefit card"). Header: glyph tile, title, period, status chip. Then an
 * optional big [headline] ("2 visits left"), the engine's explanation verbatim, an optional [progress] slot
 * ([ThresholdProgress] or [ProgressBar]) and at most one action.
 */
@Composable
fun BenefitCard(
    title: String,
    status: String,
    explanation: String,
    modifier: Modifier = Modifier,
    statusTone: Tone = Tone.Neutral,
    icon: ImageVector = CcIcons.Sparkle,
    subtitle: String? = null,
    headline: String? = null,
    usage: String? = null,
    period: String? = null,
    progress: (@Composable () -> Unit)? = null,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
    onClick: (() -> Unit)? = null,
) {
    CcCard(modifier, onClick = onClick, spacing = Spacing.md) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconTile(icon, tone = if (statusTone == Tone.Neutral) Tone.Neutral else statusTone)
            Spacer(Modifier.width(Spacing.md))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(title, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface, maxLines = 2, overflow = TextOverflow.Ellipsis)
                subtitle?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis) }
            }
            Spacer(Modifier.width(Spacing.sm))
            StatusChip(status, tone = statusTone)
        }
        if (headline != null || usage != null) {
            Row {
                headline?.let { Text(it, Modifier.alignByBaseline(), style = CcTheme.numbers.large, color = MaterialTheme.colorScheme.onSurface) }
                if (headline != null && usage != null) Spacer(Modifier.width(Spacing.sm))
                usage?.let { Text(it, Modifier.alignByBaseline(), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
        }
        Text(explanation, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        progress?.invoke()
        period?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = CcTheme.colors.inkFaint) }
        if (actionLabel != null && onAction != null) {
            SecondaryButton(actionLabel, onAction, icon = CcIcons.Plus)
        }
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
