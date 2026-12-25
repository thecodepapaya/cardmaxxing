package dev.thecodepapaya.cardmaxxing.ui.design

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.thecodepapaya.cardmaxxing.theme.CcTheme
import dev.thecodepapaya.cardmaxxing.theme.Spacing
import dev.thecodepapaya.cardmaxxing.core.model.BenefitType
import dev.thecodepapaya.cardmaxxing.core.model.EntitlementStatus

/**
 * Earn toward a limit, for a [BenefitCard]'s progress slot: "₹320 of ₹500 this month" (the amount reads first, the
 * rest muted) over a [ProgressBar], amber once [capped]. The presenter splits the text into [earned] and [rest].
 * One piece of text, so at large font sizes it wraps instead of clipping.
 */
@Composable
fun EarnCapProgress(earned: String, rest: String?, fraction: Float?, capped: Boolean, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
        val figure = CcTheme.numbers.row.toSpanStyle().copy(color = MaterialTheme.colorScheme.onSurface)
        Text(
            buildAnnotatedString {
                // Non-breaking spaces keep "About ₹320" on one line.
                withStyle(figure) { append(earned.replace(' ', '\u00A0')) }
                rest?.let { append(" $it") }
            },
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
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
    BenefitType.DOMESTIC_AIRPORT_LOUNGE, BenefitType.INTERNATIONAL_AIRPORT_LOUNGE, BenefitType.AIRPORT_LOUNGE -> CcIcons.Plane
    BenefitType.RAILWAY_LOUNGE -> CcIcons.Train
    BenefitType.MILESTONE_REWARD, BenefitType.WELCOME_BENEFIT -> CcIcons.Gift
    BenefitType.FEE_WAIVER, BenefitType.FUEL_SURCHARGE_WAIVER, BenefitType.CASHBACK -> CcIcons.Percent
    BenefitType.LOUNGE_GUEST_VISIT, BenefitType.MEET_AND_GREET -> CcIcons.Person
    BenefitType.AIRPORT_TRANSFER -> CcIcons.Car
    BenefitType.GOLF_ROUND, BenefitType.GOLF_LESSON -> CcIcons.Golf
    BenefitType.SPA_VISIT -> CcIcons.Spa
    BenefitType.MOVIE_OFFER -> CcIcons.Ticket
    BenefitType.DINING_OFFER -> CcIcons.Dining
    BenefitType.CONCIERGE -> CcIcons.Bell
    BenefitType.MEMBERSHIP -> CcIcons.Cards
    BenefitType.INSURANCE_COVER -> CcIcons.Shield
    BenefitType.REWARD_RATE, BenefitType.OTHER -> CcIcons.Sparkle
}
