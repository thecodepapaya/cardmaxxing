package dev.thecodepapaya.cardmaxxing.ui.carddetail

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import dev.thecodepapaya.cardmaxxing.core.model.EntitlementStatus
import dev.thecodepapaya.cardmaxxing.ui.design.BenefitItem
import dev.thecodepapaya.cardmaxxing.ui.design.EarnCapProgress
import dev.thecodepapaya.cardmaxxing.ui.design.ThresholdProgress
import dev.thecodepapaya.cardmaxxing.ui.design.Tone
import dev.thecodepapaya.cardmaxxing.ui.design.icon
import dev.thecodepapaya.cardmaxxing.ui.design.tone

/**
 * A [BenefitRow] drawn as the design system's [BenefitItem]: one figure, and the why, the how and the terms behind a
 * tap. Card detail and Benefits both go through here, so a benefit cannot be drawn two ways. What cannot be used or
 * unlocked now ([BenefitStage.REST]) is quieter: no figure, its state in words under the title.
 *
 * [cardLabel] is the card named under the title on screens that list many cards; [cardName] names it for TalkBack.
 */
@Composable
fun BenefitRowItem(
    row: BenefitRow,
    expanded: Boolean,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
    cardLabel: String? = null,
    cardName: String? = null,
    onLogUse: (() -> Unit)? = null,
    /** A used visit is being saved. */
    logging: Boolean = false,
) {
    val quiet = row.stage == BenefitStage.REST
    val gate = row.gate
    val earnValue = row.earnValue
    val canLog = row.canLogUse && onLogUse != null
    BenefitItem(
        headline = row.title,
        status = if (quiet || row.stage == BenefitStage.NOW) "" else row.statusLabel,
        explanation = row.explanation,
        expanded = expanded,
        onToggle = onToggle,
        modifier = modifier,
        statusTone = if (quiet) Tone.Neutral else row.status.tone(),
        icon = row.type.icon(),
        supporting = listOfNotNull(cardLabel, row.statusLabel.takeIf { quiet && it.isNotEmpty() }).joinToString(" · ").ifEmpty { null },
        count = row.count.takeIf { !quiet },
        countCaption = row.countCaption,
        countTotal = row.countTotal,
        caption = row.caption,
        progress = when {
            quiet -> null
            gate != null -> {
                { ThresholdProgress(gate.spent, gate.threshold, gate.fraction, gate.met, remaining = gate.remaining, window = gate.window.ifBlank { null }) }
            }
            earnValue != null -> {
                { EarnCapProgress(earnValue, row.earnRest, row.earnFraction, capped = row.status == EntitlementStatus.CAPPED) }
            }
            else -> null
        },
        actionLabel = if (canLog) USED_ONE else null,
        onAction = if (canLog) onLogUse else null,
        actionBusy = logging,
        actionDescription = if (canLog) USED_ONE_SPOKEN + (cardName?.let { " on $it" } ?: "") else null,
        howTo = row.howTo,
        terms = row.terms,
        onOpenTerms = openTerms(row.termsUrl),
    )
}

/** The one-tap record of a used visit (D24), worded the same on every screen. */
internal const val USED_ONE = "Mark a visit used"

/** [USED_ONE] for TalkBack, followed by " on <card>". */
internal const val USED_ONE_SPOKEN = "Mark one lounge visit used"

/** Opens the bank's page in the browser; null without a page. A phone with no browser does nothing. */
@Composable
internal fun openTerms(url: String?): (() -> Unit)? {
    val handler = LocalUriHandler.current
    return url?.let { page -> { runCatching { handler.openUri(page) }; Unit } }
}
