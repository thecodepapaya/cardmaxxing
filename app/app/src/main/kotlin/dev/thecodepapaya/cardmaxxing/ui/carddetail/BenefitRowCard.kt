package dev.thecodepapaya.cardmaxxing.ui.carddetail

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import dev.thecodepapaya.cardmaxxing.ui.design.BenefitCard
import dev.thecodepapaya.cardmaxxing.ui.design.EarnCapProgress
import dev.thecodepapaya.cardmaxxing.ui.design.ThresholdProgress
import dev.thecodepapaya.cardmaxxing.ui.design.icon
import dev.thecodepapaya.cardmaxxing.ui.design.tone
import dev.thecodepapaya.cardmaxxing.core.model.EntitlementStatus

/**
 * A [BenefitRow] drawn as the design system's one [BenefitCard]. Card detail, Benefits and Home all go through here,
 * so a benefit cannot be drawn two ways: glyph from [dev.thecodepapaya.cardmaxxing.core.model.BenefitType.icon], chip tone from
 * [EntitlementStatus.tone], the gate still to meet as [ThresholdProgress], or else the earn cap as [EarnCapProgress].
 *
 * [cardLabel] is the card drawn under the title on screens that list many cards (null on Card detail); [cardName]
 * names the card in the action's TalkBack description. [onLogUse] shows "Log a visit" when the row allows it.
 */
@Composable
fun BenefitRowCard(
    row: BenefitRow,
    modifier: Modifier = Modifier,
    cardLabel: String? = null,
    cardName: String? = null,
    onLogUse: (() -> Unit)? = null,
    onClick: (() -> Unit)? = null,
    onClickLabel: String? = null,
) {
    val gate = row.gate
    val earnValue = row.earnValue
    val canLog = row.canLogUse && onLogUse != null
    BenefitCard(
        headline = row.title,
        status = row.statusLabel,
        explanation = row.explanation,
        modifier = modifier,
        statusTone = row.status.tone(),
        icon = row.type.icon(),
        supporting = cardLabel,
        count = row.count,
        countCaption = row.countCaption,
        countTotal = row.countTotal,
        caption = row.caption,
        progress = when {
            gate != null -> {
                { ThresholdProgress(gate.spent, gate.threshold, gate.fraction, gate.met, remaining = gate.remaining, window = gate.window.ifBlank { null }) }
            }
            earnValue != null -> {
                { EarnCapProgress(earnValue, row.earnRest, row.earnFraction, capped = row.status == EntitlementStatus.CAPPED) }
            }
            else -> null
        },
        actionLabel = if (canLog) "Log a visit" else null,
        onAction = if (canLog) onLogUse else null,
        actionDescription = if (canLog) "Log a lounge visit" + (cardName?.let { " on $it" } ?: "") else null,
        onClick = onClick,
        onClickLabel = onClickLabel,
    )
}
