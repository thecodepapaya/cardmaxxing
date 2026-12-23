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
        fraction?.let { ProgressBar(it, tone = if (capped) Tone.Warning else Tone.Accent, segmented = true) }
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
